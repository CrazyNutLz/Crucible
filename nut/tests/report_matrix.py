"""Validate a stopped synthetic matrix and produce anonymous aggregate/per-save CSVs.

The input directory belongs to the local harness, never to a running server.
Raw console text, JFR and player/world data must stay outside the repository.
"""
import argparse
from collections import Counter
import csv
import json
import math
import re
import statistics
from pathlib import Path

import report_cadence
import report_pacing
import report_series
from report_cadence import check

PERIOD = 400
SIZES = (32, 64, 128, 256)


def fields(line):
    return dict(re.findall(r"(\w+)=([^\s]+)", line))


def rows(text, marker):
    return [fields(line) for line in text.splitlines() if marker in line]


def summary(ns):
    check(ns and min(ns) >= 0, "negative or empty trace")
    times = sorted(ns)
    return dict(count=len(ns), meanMs=statistics.fmean(ns) / 1e6,
                p50Ms=report_series.quantile(times, 500) / 1e6,
                p95Ms=report_series.quantile(times, 950) / 1e6,
                p99Ms=report_series.quantile(times, 990) / 1e6,
                maxMs=max(ns) / 1e6, over50=sum(x > 50_000_000 for x in ns),
                over100=sum(x > 100_000_000 for x in ns))


def trace(text):
    chunks = rows(text, "[NutTick] ticks=")
    saves = rows(text, "[NutSave] merged=")
    players = rows(text, "[NutSave] playersMs=")
    count = len(chunks)
    check(count > 0 and count == len(saves) == len(players), "incomplete save trace")
    frames = report_series.frames(text, PERIOD, count, "NutSeries")
    result = []
    for tick, save, player, data in zip(chunks, saves, players, frames):
        check(report_cadence.validate(tick), "missing slow-tail counters")
        check(save["merged"] == save["complete"] == "true", "unexpected or incomplete world pass")
        check(int(save["itemDataInvalidations"]) == 0, "invalidated ItemData")
        check(int(save["requests"]) == 3 * int(save["worlds"]) and int(save["attempts"]) == 3,
              "incomplete config pass")
        save["playersMs"] = player["playersMs"]
        result.append(report_series.validate_tick(data, tick))
    pace = report_pacing.verify(text, result)
    return result, saves, pace


def stages(profile=False):
    sizes = (32, 256) if profile else SIZES
    result = [("early", 256)]
    result += [("empty", n) for n in ((256, 0) if profile else (256, 128, 64, 32, 0))]
    result += [("anchor", n) for n in sizes]
    result += [("fixed" + k, n) for n in sizes for k in ("Idle", "Run")]
    result += [("scaled" + k, n) for n in ((64, 256) if profile else SIZES[1:]) for k in ("Idle", "Run")]
    result += [(k, 256) for k in ("settled", "dense", "cold")]
    return [f"{kind}.{n}" for kind, n in result]


def zone(stage):
    kind, s = stage.split(".")
    n = int(s)
    anchors = 0 if kind in ("empty", "early") else 32 if kind.startswith("fixed") else n
    plants = 0 if kind == "anchor" else anchors
    extra = 35 if kind == "dense" else 0
    return n, anchors + extra, plants * 8


def environment(rows, start_ns, end_ns):
    samples = [r for r in rows if start_ns <= r[0] < end_ns]
    check(len(samples) >= 3, "missing process samples")
    check(all(len(r) == 6 and min(r) >= 0 for r in samples), "bad process counters")
    return dict(rssMiB=statistics.fmean(r[1] for r in samples) / 2**20,
                rssPeakMiB=max(r[1] for r in samples) / 2**20,
                privateMiB=statistics.fmean(r[2] for r in samples) / 2**20,
                handles=max(r[3] for r in samples), samples=len(samples))


def ordinary_cycles(samples, pace, first, end):
    # Process-wide cycles, excluding both edges and every autosave. The OS samples
    # are independent of the tick callback. Scale by actual elapsed tick periods.
    total, ticks = 0, 0.0
    for index in range(first, end):
        offset = pace.offsets[index]
        if offset is None:
            continue
        left = offset + pace.starts[index * PERIOD]
        right = offset + pace.starts[(index + 1) * PERIOD - 1]
        points = [r for r in samples if left <= r[0] < right]
        if len(points) < 5:
            continue
        length = points[-1][0] - points[0][0]
        if length < 0.75 * (right - left):
            continue
        check(all(x[0] < y[0] and x[1] <= y[1] for x, y in zip(points, points[1:])), "backward cycle clock")
        total += points[-1][1] - points[0][1]
        ticks += (PERIOD - 1) * length / (right - left)
    return {"estimatedProcessMCycles": total / ticks / 1e6 if ticks else None, "cycleTicks": ticks}


def per_meter(m):
    ticks = int(m["ticks"])
    check(ticks in (PERIOD, PERIOD * 2), "unexpected sample length")
    a = {k: int(v) for k, v in m.items() if k != "stage"}
    saves = ticks // PERIOD
    wall = a["wallNs"]
    check(a["first"] + ticks == a["tick"] and (a["first"] - 1) % PERIOD == 0, "misaligned stage")
    check(wall > 0 and a["processNs"] > 0 and a["bytes"] >= a["saveBytes"] > 0,
          "missing allocation or time data")
    check(0 <= a["saveCpuNs"] <= a["cpuNs"] and a["worldNs"] >= a["first32Ns"] >= 0, "bad CPU or world data")
    return dict(kibPerTick=a["bytes"] / ticks / 1024,
                normalKiB=(a["bytes"] - a["saveBytes"]) / (ticks - saves) / 1024,
                saveMiB=a["saveBytes"] / saves / 2**20,
                mainCpuMs=a["cpuNs"] / ticks / 1e6, normalCpuMs=(a["cpuNs"] - a["saveCpuNs"]) / (ticks - saves) / 1e6,
                saveCpuMs=a["saveCpuNs"] / saves / 1e6, processCpuMs=a["processNs"] / ticks / 1e6,
                processCores=a["processNs"] / wall, tps=ticks * 1e9 / wall,
                gcCount=a["gcCount"], gcMs=a["gcMs"], heapStartMiB=a["heapStart"] / 2**20,
                heapEndMiB=a["heapEnd"] / 2**20, heapPeakMiB=a["heapPeak"] / 2**20,
                heapCommittedMiB=a["committed"] / 2**20, privateWorldMs=a["worldNs"] / ticks / 1e6,
                first32Ms=a["first32Ns"] / ticks / 1e6, topWorldMs=a["topNs"] / ticks / 1e6)


def audit(census, before, after, m, table, issued):
    stage = m["stage"]
    n, tickets, lines = zone(stage)
    active = stage.split(".")[0].endswith("Run")
    issued += 8 * lines if active else 0
    check(int(m["n"]) == n and len(census) == 2, "world count " + stage)
    for e, c, tag in zip([before, after], census, ["before", "after"]):
        check(e["stage"] == stage and e["edge"] == tag and e["tick"] == c["tick"], "census order " + stage)
        check(int(c["first"]) == 1100 and int(c["n"]) == n, "unexpected census")
        check(int(c["tickets"]) == tickets and int(c["dense"]) == int(stage.startswith("dense.")), "ticket count " + stage)
        check(int(c["active"]) == int(c["forced"]) == int(c["pairs"]) == int(e["forced"]) == tickets * 9,
              "forced footprint " + stage)
        check(int(c["loaded"]) >= int(c["forced"]) and int(c["tiles"]) >= 7 * lines + tickets, "tile admission " + stage)
        check(int(e["lines"]) == lines and int(e["issued"]) == issued, "different load " + stage)
        check(int(e["allWorlds"]) == int(c["worlds"]), "Bukkit and Forge world count " + stage)
        check(c["table"] == (table if n else "none"), "wrong table " + stage)
        if not active:
            check(int(e["output"]) == issued, "incomplete idle production " + stage)
    if active:
        check(int(after["output"]) - int(before["output"]) >= 5 * lines, "inactive production " + stage)
    check(before["background"] == after["background"], "background worlds changed " + stage)
    check(int(before["tick"]) + 5 == int(m["first"]) and after["tick"] == m["tick"], "edge timing")
    check(int(m["saveEvents"]) == (int(m["ticks"]) // PERIOD) * int(after["allWorlds"]), "save event count " + stage)
    return issued


def end_transition(text, before, after, pair, meter, table, saves):
    """Quarantine a startup measurement spanning one natural End unload. Fail on anything else."""
    check(meter["stage"] == "early.256" and int(meter["first"]) == PERIOD + 1
          and int(meter["ticks"]) == 2 * PERIOD and int(meter["tick"]) == 3 * PERIOD + 1, "bad startup range")
    check(len(pair) == 2 and len(saves) >= 3, "incomplete startup records")
    a, b = json.loads(before["background"]), json.loads(after["background"])
    check(len(set(b)) == len(b) and 1 not in b and a == sorted(b + [1]), "unexpected background change")
    for c, v, edge, count, tick in zip(pair, (before, after), ("before", "after"),
                                       (len(a), len(b)), (PERIOD - 4, 3 * PERIOD + 1)):
        check(v["stage"] == meter["stage"] and v["edge"] == edge and int(v["tick"]) == int(c["tick"]) == tick,
              "unexpected probe edges")
        check(int(c["worlds"]) == int(v["allWorlds"]) == 256 + count and c["table"] == table
              and int(c["first"]) == 1100 and int(c["n"]) == int(meter["n"]) == 256, "startup footprint")
        check(all(int(c[k]) == 0 for k in ("tickets", "dense", "active", "forced", "pairs", "loaded", "tiles",
                                          "entities", "scheduled")) and all(int(v[k]) == 0 for k in
                                          ("lines", "issued", "forced", "output")), "nonempty startup fixture")
    worlds = [int(s["worlds"]) for s in saves[:3]]
    check(worlds == [256 + len(a), 256 + len(b), 256 + len(b)]
          and int(meter["saveEvents"]) == sum(worlds[1:]) + 1, "unaccounted startup saves")
    parts = text.split("[NutClock] window=")
    check(len(parts) >= 4 and parts[1].startswith("1 "), "missing startup clock")
    window = parts[1].split("[NutSave] merged=")[0]
    releases = rows(window, "[NutUnload] dim=")
    check(len([r for r in releases if "flushMs" in r and r["dim"] == "1"]) == 1
          and len([r for r in releases if r.get("action") == "unload" and r["dim"] == "1"]) == 1
          and all(r.get("dim") == "1" for r in releases), "ambiguous End unload")
    per_meter(meter)


def analyze(folder, label, partial=False, *, quarantine_end=False):
    check(label.isalnum(), "invalid run label")
    raw = (folder / (label + ".log")).read_text("utf8", errors="replace")
    args = (folder / (label + ".args")).read_text("utf8").splitlines()
    check("-Dnut.lab.tickSeries=true" in args and not any(x.startswith("-Dnut.lab.trial") for x in args),
          "not a fixed run")
    profile = "-Dnut.profileTicks=400" in args
    table = "ActiveChunkMap" if "-Dnut.sparseChunks=true" in args else "TLongShortHashMap"
    mode = "profile" if profile else "matrix"
    text = raw.split("NutMatrix COMPLETE")[0]
    check("NutMatrix FAILED" not in raw and "Encountered an unexpected exception" not in raw, "failed lab")
    if not partial:
        check(raw.count("NutMatrix COMPLETE mode=" + mode) == 1 and "Save complete." in raw
              and "Stopping server" in raw and "Unloading dimension" in raw, "incomplete lifecycle")
    meter = rows(text, "NutMatrix measured stage=")
    sequence = [m["stage"] for m in meter]
    check(sequence == stages(profile)[:len(sequence)] and (partial or sequence == stages(profile)), "stage order")
    census = rows(text, "NutMatrix census ")
    verify = rows(text, "NutMatrix verify ")
    check(len(verify) == len(census) and len(meter) * 2 <= len(census) <= len(meter) * 2 + int(partial),
          "unmatched inventory")
    frames, saves, pace = trace(text)
    with (folder / (label + ".resources.csv")).open() as inp:
        resources = [list(map(int, r)) for r in csv.reader(inp)]
    cycle_file = folder / (label + ".cycles.csv")
    cycles = []
    if cycle_file.exists():
        with cycle_file.open() as inp:
            cycles = [list(map(int, r)) for r in csv.reader(inp)]
    result, windows = [], []
    timing = {}
    issued, prev = 0, 0
    for i, m in enumerate(meter):
        stage = m["stage"]
        pair = census[2*i:2*i+2]
        before, after = verify[2*i:2*i+2]
        if i == 0 and quarantine_end:
            check(not profile, "cannot quarantine a profile window")
            end_transition(text, before, after, pair, m, table, saves)
            # Keep the affected 800 ticks in the full trace as setup. They may
            # never contribute to a measured arm or matched-stage comparison.
            prev = 3
            continue
        issued = audit(pair, before, after, m, table, issued)
        first = (int(m["first"]) - 1) // PERIOD
        end = (int(m["tick"]) - 1) // PERIOD
        check(prev < first < end <= len(frames), "overlap or missing windows")
        prev = end
        all_ns = [v for f in frames[first:end] for v in f]
        normal = [v for f in frames[first:end] for v in f[:-1]]
        check(len(all_ns) == int(m["ticks"]), "mismatched sample count")
        offset = [o for o in pace.offsets[first:end] if o is not None]
        check(offset, "missing clock calibration")
        start_ns = pace.starts[first * PERIOD] + offset[0]
        end_ns = pace.starts[end * PERIOD - 1] + pace.work[end * PERIOD - 1] + offset[-1]
        p, q = pair
        r = dict(label=label, stage=stage, first=int(m["first"]), n=int(m["n"]),
                 worlds=int(before["allWorlds"]), lines=int(before["lines"]), issued=issued,
                 outputStart=int(before["output"]), outputEnd=int(after["output"]))
        for name in ["loaded", "active", "entities", "tiles", "scheduled", "idle1200", "forced", "tickets", "dense"]:
            r[name] = int(p[name])
            r[name + "End"] = int(q[name])
        r.update(summary(all_ns))
        r.update({"ordinary" + k[0].upper() + k[1:]: v for k, v in summary(normal).items()})
        r.update(per_meter(m))
        # Start-to-start intervals expose scheduler changes that can otherwise
        # masquerade as TPS improvements. The final save has no known next start.
        gaps = report_pacing.groups(pace, report_pacing.span(pace, first, end))
        usual = summary(gaps["after_ordinary"])
        r.update(gapP50Ms=usual["p50Ms"], gapP95Ms=usual["p95Ms"],
                 gapMeanMs=usual["meanMs"], outsideP50Ms=summary(gaps["outside_body"])["p50Ms"])
        r.update(ordinary_cycles(cycles, pace, first, end))
        r.update(environment(resources, start_ns, end_ns))
        r["saveMeanMs"] = statistics.fmean(f[-1] for f in frames[first:end]) / 1e6
        r["saveMaxMs"] = max(f[-1] for f in frames[first:end]) / 1e6
        for j in range(first, end):
            check(int(saves[j]["worlds"]) == r["worlds"], "unexpected save footprint")
            timing[j] = stage
        r["background"] = before["background"]
        result.append(r)
    if not partial:
        final, = rows(text, "NutMatrix verified output=")
        check(prev == len(frames) and int(final["lines"]) == 2048 and int(final["output"]) == issued,
              "wrong final inventory")
    for j, f in enumerate(frames):
        r = dict(label=label, window=j + 1, stage=timing.get(j, "setup"), **summary(f[:-1]), saveTickMs=f[-1]/1e6)
        s = saves[j]
        for k in ("worlds", "playersMs", "worldPassMs", "chunksMs", "levelMs", "fmlMs", "chunkProviderMs",
                  "otherWorldMs", "eventsMs", "configMs", "slowestDim", "slowestMs", "itemDataHits",
                  "itemDataInvalidations", "directRegistryChecks", "aeExtraAttempts"):
            r[k] = s[k]
        windows.append(r)
    return result, windows


def deltas(a, b):
    check(a["stage"] == b["stage"], "wrong pair")
    diff = {"baseline": a["label"], "candidate": b["label"], "stage": a["stage"]}
    invariant = ("count", "first", "n", "worlds", "background", "lines", "issued", "outputStart", "outputEnd",
                 "tickets", "ticketsEnd", "forced", "forcedEnd", "active", "activeEnd", "dense", "denseEnd")
    check(all(a[k] == b[k] for k in invariant), "mismatched driver inputs or output in " + a["stage"])
    diff["mismatch"] = ",".join(k for k in ("loaded", "loadedEnd", "tiles", "tilesEnd", "entities", "entitiesEnd",
                                           "idle1200", "idle1200End", "scheduled", "scheduledEnd") if a[k] != b[k])
    for key in ("meanMs", "ordinaryMeanMs", "p95Ms", "p99Ms", "maxMs", "privateWorldMs", "normalKiB",
                "saveMeanMs", "saveMiB", "normalCpuMs", "processCpuMs", "rssMiB",
                "ordinaryP95Ms", "ordinaryP99Ms", "ordinaryMaxMs", "ordinaryOver50", "over50", "gcMs",
                "heapPeakMiB", "estimatedProcessMCycles"):
        if a[key] is None or b[key] is None:
            diff[key + "Saved"] = diff[key + "SavedPct"] = None
            continue
        diff[key + "Saved"] = a[key] - b[key]
        diff[key + "SavedPct"] = (a[key] - b[key]) * 100 / a[key] if a[key] else None
    return diff


def write(path, data):
    with path.open("w", newline="", encoding="utf8") as out:
        writer = csv.DictWriter(out, fieldnames=list(data[0]))
        writer.writeheader()
        for row in data:
            writer.writerow({k: (round(v, 6) if isinstance(v, float) else v) for k, v in row.items()})


def startup_signature(text):
    startup = text.split("NutMatrix ready mode=")[0]
    return Counter(re.findall(r"/((?:ERROR|FATAL)\] [^\r\n]+)", startup))


def clean_run(text):
    # A later successful explicit save can hide a rejected asynchronous write.
    check(text.count("NutMatrix ready mode=") == 1, "missing or duplicate startup")
    tail = text.split("NutMatrix ready mode=")[1]
    for marker in ("ERROR]", "FATAL]", "Exception", "Failed to write data", "NutMatrix FAILED"):
        check(marker not in tail, "post-start anomaly " + marker)


def compare(folder, labels, variable="sparseChunks"):
    check(variable in ("sparseChunks", "rangeChecks"), "unknown matrix variable")
    check(len(set(labels)) == len(labels), "duplicate arm")
    parameter = "-Dnut." + variable + "="
    builds = set()
    modes = []
    reference = config = startup = None
    group = []
    out = []
    details = []
    for label in labels:
        check(label.isalnum(), "invalid label")
        inputs = json.loads((folder / (label + ".inputs.json")).read_text())
        args = (folder / (label + ".args")).read_text().splitlines()
        selected = [x[len(parameter):] for x in args if x.startswith(parameter)]
        check(selected in (["true"], ["false"]), "missing or repeated matrix variable")
        modes.extend(selected)
        fixed = [x for x in args if not x.startswith((parameter, "-Dnut.lab.root=", "Crucible-"))]
        if reference is None:
            reference, config = inputs, fixed
        check(inputs == reference and config == fixed, "unmatched input hashes or JVM flags")
        status = json.loads((folder / (label + ".results.json")).read_text())
        check(status["probe"] == inputs["plugins"]["DimensionMatrixProbe.jar"], "changed probe")
        builds.add(status["jar"])
        text = (folder / (label + ".log")).read_text("utf8", errors="replace")
        clean_run(text)
        signature = startup_signature(text)
        if startup is None:
            startup = signature
        check(startup == signature, "startup errors or fatal warnings changed")
        result, windows = analyze(folder, label)
        group.append(result)
        out.extend(result)
        details.extend(windows)
    if variable == "rangeChecks":
        check(len(builds) == 1 and sorted(modes) == ["false", "true"], "unmatched range toggle")
    differences = [deltas(a, b) for i, base in enumerate(group) for new in group[i+1:] for a, b in zip(base, new)]
    return out, details, differences


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("labels", nargs="+")
    args = parser.parse_args()
    data, windows, differences = compare(args.folder, args.labels)
    args.output.mkdir(parents=True, exist_ok=True)
    write(args.output / "stages.csv", data)
    write(args.output / "windows.csv", windows)
    if differences:
        write(args.output / "comparisons.csv", differences)
    print("PASS matrix", len(data), "stages", len(windows), "windows", len(differences), "comparisons")


if __name__ == "__main__":
    main()
