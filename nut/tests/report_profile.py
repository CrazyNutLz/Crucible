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


def verify(text, period, stride, dimensions, machines, rounds, phases=False):
    windows = parse(text)
    need(len(windows) >= rounds - 1, "too few completed windows")
    found, positions, timed = False, set(), 0
    cumulative = 0
    for i, (head, dims, types, coords) in enumerate(windows):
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


def report(folder, skip=0):
    need((folder / ".isolated").is_file(), "not a lab")
    windows = parse((folder / "console.txt").read_text("utf8", errors="replace"))[skip:]
    need(windows, "no complete profile header")
    print("windows", len(windows), "ticks", sum(int(w[0]["ticks"]) for w in windows))
    for key in ("updates", "samples", "sampledNs", "incomplete", "overflowWorlds", "overflowTypes", "overflowPositions"):
        print(key, sum(int(w[0][key]) for w in windows))
    print("dropped windows through last report", windows[-1][0]["droppedWindows"])
    if all("forgeNs" in row[0] for row in windows):
        ticks = sum(int(w[0]["ticks"]) for w in windows)
        summary = {k: sum(int(w[0][k]) for w in windows) / ticks / 1e6 for k in ("worldNs", *PHASES, "tileNs")}
        print("All dimensions in ms per tick. Entity time includes the tile scheduler.")
        for k, value in summary.items():
            print(k[:-2], round(value, 6))
        print("other", round(summary["worldNs"] - sum(summary[k] for k in PHASES), 6))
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
