"""Inspect completed diagnostic windows locally. No world name or NBT is needed."""
import argparse
from pathlib import Path
import re
from collections import defaultdict


def need(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def parse(text):
    windows = {}
    for line in text.splitlines():
        if "[NutProfile] window=" not in line:
            continue
        need("[Nut-Profile/" in line, "profile published on unexpected thread")
        row = dict(re.findall(r"(\w+)=([^\s]+)", line))
        identifier = int(row["window"])
        if "ticks" in row:
            need(identifier not in windows, "duplicate window")
            windows[identifier] = (row, [], [], [])
        else:
            need(identifier in windows, "detail without header")
            windows[identifier][3 if "at" in row else 2 if "type" in row else 1].append(row)
    return list(windows.values())


PHASES = ("forgeNs", "tickNs", "entityNs", "trackerNs")


DECISIONS = ("teNull", "teInvalid", "teNoWorld", "tePolicy", "teMissing", "teAdmitted")
CHECKS = (*DECISIONS, "teVisited", "teLimited", "teCheckSamples", "teCheckNs")


def verify_decisions(head, dims):
    for row in (head, *dims):
        values = {k: int(row[k]) for k in CHECKS}
        need(min(values.values()) >= 0, "negative tile counter")
        need(sum(values[k] for k in DECISIONS) == values["teVisited"], "unaccounted tile entry")
        need(values["teAdmitted"] == int(row["updates"]), "admitted tile did not update")
        need(values["teCheckNs"] <= int(row["tileNs"]) and values["teCheckSamples"] <= values["teVisited"],
             "tile samples exceeded scheduler")
    for key in CHECKS:
        need(sum(int(d[key]) for d in dims) <= int(head[key]), ("invalid tile total", key))


CHUNK_CALLS = ("qFirst", "qRecent", "qTable", "qEmpty", "qAbsent")
READS = ("qBlock", "qData", "qTile")
QUERIES = CHUNK_CALLS + READS
BY_TYPE = QUERIES + ("qCross",)


def verify_queries(head, types):
    need("qCross" not in head and all(k in head and int(head[k]) >= 0 for k in QUERIES),
         "incomplete query counts")
    slots = ("qLocal",) if "qLocal" in head else ()
    need(not slots or int(head["qLocal"]) >= 0, "invalid slot hits")
    for row in types:
        need(("qLocal" in row) == bool(slots), "mixed query modes")
        need(all(k in row and int(row[k]) >= 0 for k in BY_TYPE + slots) and int(row["samples"]) > 0,
             "invalid per-type query counts")
        need(int(row["qCross"]) <= sum(int(row[k]) for k in CHUNK_CALLS + slots), "impossible cross-chunk count")
    for key in QUERIES + slots:
        need(sum(int(row[key]) for row in types) <= int(head[key]), ("invalid query total", key))


def query_report(windows):
    slots = ("qLocal",) if "qLocal" in windows[0][0] else ()
    need(all(("qLocal" in w[0]) == bool(slots) for w in windows), "mixed slot reports")
    totals = {k: sum(int(w[0][k]) for w in windows) for k in QUERIES + slots}
    types = defaultdict(lambda: {k: 0 for k in ("samples", *BY_TYPE, *slots)})
    for head, _, machines, _ in windows:
        verify_queries(head, machines)
        for row in machines:
            values = types[row["type"], row["meta"]]
            for k in values:
                values[k] += int(row[k])
    print("Inside world ticks. Chunk index and World reads overlap.", totals)
    print("Ranked samples only. Type / meta / samples / chunk calls / other chunk coordinates / block / metadata / tile")
    def chunks(values):
        return sum(values[key] for key in CHUNK_CALLS + slots)
    for (name, meta), row in sorted(types.items(), key=lambda t: -chunks(t[1]))[:16]:
        print(name, meta, row["samples"], chunks(row), row["qCross"], *(row[k] for k in READS))


def verify(text, period, stride, dimensions, machines, rounds, phases=False, checks=False, queries=False):
    windows = parse(text)
    need(len(windows) >= rounds - 1, "too few completed windows")
    found, positions, timed = False, set(), 0
    cumulative = checked = 0
    for i, (head, dims, types, coords) in enumerate(windows):
        need(("qFirst" in head) == queries, "unexpected lookup mode")
        if queries:
            verify_queries(head, types)
        need(("teVisited" in head) == checks, "unexpected tile check mode")
        if checks:
            verify_decisions(head, dims)
            checked += int(head["teCheckSamples"]) * stride - int(head["teVisited"])
            need(abs(checked) < stride, ("wrong tile check sample count", head))
        updates, samples = int(head["updates"]), int(head["samples"])
        need(int(head["ticks"]) == period and int(head["stride"]) == stride, head)
        need(int(head["window"]) == i + 1 and int(head["worlds"]) > 0, head)
        for key in ("incomplete", "droppedWindows", "overflowWorlds", "overflowTypes", "overflowPositions"):
            need(int(head[key]) == 0, head)
        cumulative += samples * stride - updates
        need(abs(cumulative) < stride, ("wrong cumulative sample count", head))
        for group, key in ((dims, "worldNs"), (types, "sampledNs"), (coords, "sampledNs")):
            values = [int(item[key]) for item in group]
            need(values == sorted(values, reverse=True), "rank order")
            if key == "sampledNs":
                need(sum(values) <= int(head["sampledNs"]), "sample sum")
        for row in [head, *dims]:
            need(("forgeNs" in row) == phases, "unexpected phase mode")
            if phases:
                need(0 <= int(row["tileNs"]) <= int(row["entityNs"]), row)
                need(0 <= sum(int(row[k]) for k in PHASES) <= int(row["worldNs"]), row)
        if phases:
            for key in ("worldNs", "tileNs", "updates", *PHASES):
                need(sum(int(d[key]) for d in dims) <= int(head[key]), ("invalid phase total", key))
        for dim in dims:
            need(0 <= int(dim["tileNs"]) <= int(dim["worldNs"]), dim)
            need(0 < int(dim["calls"]) <= period, dim)
            if int(dim["updates"]):
                timed += 1
        for item in types + coords:
            if item["type"] == "gregtech.api.metatileentity.BaseMetaTileEntity" and item["meta"] == "261":
                found = True
                if machines and "at" in item:
                    d, x, y, z = map(int, item["at"].split(","))
                    index = (x - 1) // 2 + 8 * ((z - 1) // 2) + 64 * ((y - 110) // 2)
                    need(1100 <= d < 1100 + dimensions and 0 < x < 16 and x % 2 == 1
                         and 0 < z < 16 and z % 2 == 1 and y % 2 == 0 and 0 <= index < machines, item)
                    positions.add(item["at"])
    if machines:
        need(found and positions and timed, "GT machine, coordinate or dimension missing")
    print("verified background profile windows", len(windows),
          ("GT furnace positions ranked " + str(len(positions))) if machines else "",
          "updates", sum(int(w[0]["updates"]) for w in windows),
          "samples", sum(int(w[0]["samples"]) for w in windows))


def listeners(text):
    rows = defaultdict(list)
    for line in text.splitlines():
        if "[NutListener] window=" not in line:
            continue
        need("[Nut-Profile/" in line, "listener details must be reported off-thread")
        row = dict(re.findall(r"(\w+)=([^\s]+)", line))
        rows[int(row["window"])].append(row)
    return rows


def verify_listeners(text, stride, expected):
    windows = parse(text)[:expected]
    need(len(windows) == expected, "missing event windows")
    ranked = listeners(text)
    seen = set()
    calls = sampled = 0
    for head, *_ in windows:
        need(int(head["listenerStride"]) == stride and int(head["listenerOverflow"]) == 0, head)
        need(int(head["listenerCalls"]) >= 2 * int(head["worlds"]), "world callbacks not observed")
        calls += int(head["listenerCalls"])
        sampled += int(head["listenerSamples"])
        need(abs(sampled * stride - calls) < stride, ("listener sampling drift", head))
        rows = ranked[int(head["window"])]
        times = [int(item["sampledNs"]) for item in rows]
        need(times == sorted(times, reverse=True) and sum(times) <= int(head["listenerNs"]), "listener rank")
        need(sum(int(item["samples"]) for item in rows) <= int(head["listenerSamples"]), "listener count")
        for item in rows:
            need(item["phase"] in ("START", "END") and "." in item["method"]
                 and 0 <= int(item["peakNs"]) <= int(item["sampledNs"]) and int(item["samples"]) > 0, item)
            seen.add(item["method"])
    need(seen and sampled > 0, "no listener samples")
    print("verified ASM world handlers", calls, "calls", sampled, "samples", len(seen), "ranked methods")


SERVER = ("preCalls", "postCalls", "preNs", "postNs", "serverHandlers", "serverHandlerNs", "serverOverflow")


def server_rows(text):
    groups = defaultdict(list)
    for line in text.splitlines():
        if "[NutServerEvent] window=" not in line:
            continue
        need("[Nut-Profile/" in line, "server events must be reported off-thread")
        row = dict(re.findall(r"(\w+)=([^\s]+)", line))
        groups[int(row["window"])].append(row)
    return groups


def verify_server(text, expected):
    windows = parse(text)[:expected]
    need(expected > 0 and len(windows) == expected, "missing server event windows")
    ranked = server_rows(text)
    seen = set()
    for head, *_ in windows:
        need(all(k in head for k in SERVER) and int(head["serverOverflow"]) == 0, "server events incomplete")
        ticks = int(head["ticks"])
        need(ticks > 0 and int(head["preCalls"]) == int(head["postCalls"]) == ticks, "server tick count")
        total = int(head["serverHandlerNs"])
        need(0 <= total <= int(head["preNs"]) + int(head["postNs"]), "server handlers outside dispatch")
        rows = ranked[int(head["window"])]
        times = [int(item["totalNs"]) for item in rows]
        need(rows and times == sorted(times, reverse=True) and sum(times) <= total, "server event ranks")
        need(sum(int(item["calls"]) for item in rows) <= int(head["serverHandlers"]), "server handler calls")
        keys = set()
        for row in rows:
            key = row["phase"], row["method"]
            count, peak, duration = (int(row[k]) for k in ("calls", "peakNs", "totalNs"))
            need(key not in keys and key[0] in ("START", "END") and "." in key[1]
                 and count > 0 and 0 <= peak <= duration <= peak * count, row)
            keys.add(key)
            seen.add(key)
        for phase, name in (("START", "preNs"), ("END", "postNs")):
            need(sum(int(r["totalNs"]) for r in rows if r["phase"] == phase) <= int(head[name]),
                 "overlapping server listeners")
    print("verified server event dispatches", sum(int(w[0]["ticks"]) for w in windows) * 2,
          "ranked method/phase pairs", len(seen))


def server_report(text, windows):
    events = server_rows(text)
    ranked = defaultdict(lambda: [0, 0, 0])
    ticks = sum(int(head["ticks"]) for head, *_ in windows)
    print("ServerTickEvent dispatch ms/tick", {k: round(sum(int(w[0][k]) for w in windows)/ticks/1e6, 6)
                                              for k in ("preNs", "postNs", "serverHandlerNs")})
    for head, *_ in windows:
        for row in events[int(head["window"])]:
            data = ranked[row["phase"], row["method"]]
            data[0] += int(row["totalNs"])
            data[1] += int(row["calls"])
            data[2] = max(data[2], int(row["peakNs"]))
    print("Outer ASM server handlers, ranked windows only. Total ms / calls / peak ms")
    for (phase, method), (total, count, peak) in sorted(ranked.items(), key=lambda p: -p[1][0])[:16]:
        print(phase, method, round(total / 1e6, 3), count, round(peak / 1e6, 3))


def report(folder, skip=0):
    need((folder / ".isolated").is_file(), "not a lab")
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    windows = parse(text)[skip:]
    need(windows, "no complete profile header")
    print("windows", len(windows), "ticks", sum(int(w[0]["ticks"]) for w in windows))
    for key in ("updates", "samples", "sampledNs", "incomplete", "overflowWorlds", "overflowTypes", "overflowPositions"):
        print(key, sum(int(w[0][key]) for w in windows))
    print("dropped windows through last report", windows[-1][0]["droppedWindows"])
    if any("qFirst" in w[0] for w in windows):
        query_report(windows)
    if all("teVisited" in w[0] for w in windows):
        for head, dims, *_ in windows:
            verify_decisions(head, dims)
        totals = {k: sum(int(w[0][k]) for w in windows) for k in CHECKS}
        print("Tile decisions", totals)
        if totals["teCheckSamples"]:
            print("Eligibility ns per sampled visit including instrumentation",
                  round(totals["teCheckNs"] / totals["teCheckSamples"], 2))
    if all("forgeNs" in row[0] for row in windows):
        ticks = sum(int(w[0]["ticks"]) for w in windows)
        summary = {k: sum(int(w[0][k]) for w in windows) / ticks / 1e6 for k in ("worldNs", *PHASES, "tileNs")}
        print("All dimensions in ms per tick. Entity time includes the tile scheduler.")
        for k, value in summary.items():
            print(k[:-2], round(value, 6))
        print("other", round(summary["worldNs"] - sum(summary[k] for k in PHASES), 6))
    if "serverHandlers" in windows[0][0]:
        verify_server(text, len(windows) + skip)
        server_report(text, windows)
    if "listenerCalls" in windows[0][0]:
        details = listeners(text)
        ranked = defaultdict(lambda: [0, 0, 0])
        print("WorldTickEvent ASM calls", sum(int(w[0]["listenerCalls"]) for w in windows),
              "samples", sum(int(w[0]["listenerSamples"]) for w in windows))
        for head, *_ in windows:
            for row in details[int(head["window"])]:
                values = ranked[(row["phase"], row["method"])]
                values[0] += int(row["sampledNs"])
                values[1] += int(row["samples"])
                values[2] = max(values[2], int(row["peakNs"]))
        print("Listener rows that ranked in a window only. Sampled ms / count / peak ms")
        for (phase, method), (total, count, peak) in sorted(ranked.items(), key=lambda pair: -pair[1][0])[:12]:
            print(phase, method, round(total / 1e6, 3), count, round(peak / 1e6, 3))
    for column in (1, 2, 3):
        data = defaultdict(lambda: [0, 0, 0, 0])
        for _, *groups in windows:
            for item in groups[column - 1]:
                key = item.get("dim") or (item.get("at", "") + " " + item["type"] + "/" + item["meta"])
                values = data[key]
                values[0] += int(item["worldNs" if column == 1 else "sampledNs"])
                values[1] += int(item["calls" if column == 1 else "samples"])
                values[2] = max(values[2], int(item["peakNs"]))
                values[3] += int(item.get("tileNs", "0"))
        print("Ranked rows only, not extrapolated. Total ms / count / peak ms / scheduler ms (dimensions only)")
        for key, (total, count, peak, tile) in sorted(data.items(), key=lambda e: -e[1][0])[:10]:
            print(key, round(total / 1e6, 3), count, round(peak / 1e6, 3), round(tile / 1e6, 3))


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("folder", type=Path)
    cli.add_argument("--skip", default=0, type=int)
    args = cli.parse_args()
    report(args.folder, args.skip)
