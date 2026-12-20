"""Correlate a bounded set of tick peaks with local GC summaries. Coordinates are opt-in."""
import argparse
from collections import defaultdict
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re

from report_cadence import windows
from report_profile import need, parse

LIMIT = 4
TOTALS = "updates worldNs tileNs forgeNs tickNs entityNs trackerNs preNs postNs".split()
METRICS = TOTALS + "worldPeakNs samplePeakNs handlerPeakNs startLagNs endLagNs ns".split()
PARTS = "schedulerNs queueNs chunkIoNs networkNs".split()
MAIN = PARTS + ["syncTasks", "syncTaskNs"]
LABELS = {"kind", "handler", "scope", "phase", "tileType", "taskType"}
REQUIRED = set(METRICS) | {"kind", "window", "rank", "tick", "startMs", "endMs", "dim"}
TILE = {"tileType", "meta", "tileDim", "x", "y", "z"}
CALL = {"handler", "scope", "phase"}


def entry(line):
    need("[Nut-Profile/" in line, "peak on unexpected thread")
    tokens = line.split("[NutPeak] ", 1)[1].split()
    raw = dict(token.split("=", 1) for token in tokens)
    need(len(raw) == len(tokens) and REQUIRED <= raw.keys(), "duplicate or missing peak fields")
    row = {k: v if k in LABELS else int(v) for k, v in raw.items()}
    keys = REQUIRED.copy()
    extra = 0
    if "schedulerNs" in row:
        keys.update(MAIN)
        keys.add("taskPeakNs")
        need(keys <= row.keys() and all(row[k] >= 0 for k in MAIN)
             and 0 <= row["taskPeakNs"] <= row["syncTaskNs"] <= row["schedulerNs"]
             and row["syncTaskNs"] <= row["taskPeakNs"] * row["syncTasks"], "bad scheduler breakdown")
        if row["taskPeakNs"]:
            keys.add("taskType")
        extra = sum(row[k] for k in PARTS)
    if row["samplePeakNs"]:
        keys |= TILE
    if row["handlerPeakNs"]:
        keys |= CALL
        need(row.get("phase") in ("START", "END") and row.get("scope") in ("world", "server"),
             "invalid handler")
        if row["scope"] == "world":
            keys.add("handlerDim")
            parent = "worldNs"
        else:
            parent = "preNs" if row["phase"] == "START" else "postNs"
        need(row["handlerPeakNs"] <= row[parent], "handler longer than enclosing phase")
    need(row.keys() == keys and all(row[k] >= 0 for k in METRICS)
         and all(row[k] for k in keys & LABELS), "unexpected peak fields")
    need(row["kind"] in ("save", "ordinary") and row["startMs"] > 0 and row["endMs"] > 0
         and row["worldPeakNs"] <= row["worldNs"]
         and row["samplePeakNs"] <= row["tileNs"] <= row["entityNs"]
         and sum(row[k] for k in ("forgeNs", "tickNs", "entityNs", "trackerNs")) <= row["worldNs"]
         and row["worldNs"] + row["preNs"] + row["postNs"] + extra <= row["ns"], "peak times do not nest")
    return row


def verify(text, period, rounds):
    cadence, detailed = windows(text)
    profiles = parse(text)
    need(detailed and len(cadence) == len(profiles) == rounds and period >= 100, "missing tick profiles")
    peaks = defaultdict(list)
    for line in text.splitlines():
        if "[NutPeak] " in line:
            row = entry(line)
            peaks[row["window"]].append(row)
    need(set(peaks) == set(range(1, rounds + 1)), "unexpected peak window")
    detailed_main = "schedulerNs" in profiles[0][0]
    for (number, tick, _), (head, *_) in zip(cadence, profiles):
        rows = peaks[number]
        end = number * period
        need(int(head["window"]) == number and int(head["lastTick"]) == end
             and int(tick["ticks"]) == int(head["ticks"]) == period and int(head["droppedWindows"]) == 0,
             "wrong peak interval")
        need([(r["kind"], r["rank"]) for r in rows] ==
             [("ordinary", i + 1) for i in range(LIMIT)] + [("save", 1)], "missing or repeated peak ranks")
        need(len({r["tick"] for r in rows}) == len(rows) and rows[-1]["tick"] == end
             and all(end - period < r["tick"] < end for r in rows[:-1]), "peak outside tick range")
        need(rows[:-1] == sorted(rows[:-1], key=lambda r: (-r["ns"], r["tick"])), "peak order")
        need(abs(rows[0]["ns"] / 1e6 - float(tick["ordinaryPeakMs"])) <= .000051
             and abs(rows[-1]["ns"] / 1e6 - float(tick["saveTickMs"])) <= .000051, "peak mismatch")
        for bound in (50, 100, 1000):
            count = sum(r["ns"] > bound * 1000000 for r in rows[:-1])
            need(count == min(LIMIT, int(tick["over" + str(bound)])), "wrong tail counts")
        need(all(("schedulerNs" in r) == detailed_main for r in rows)
             and all((k in head) == detailed_main for k in MAIN), "mixed scheduler reporting")
        if detailed_main:
            need(int(head["syncTaskNs"]) <= int(head["schedulerNs"]), "task totals exceed scheduler")
            timed = sum(int(head[k]) for k in PARTS + ["preNs", "postNs", "worldNs"])
            need(timed <= (float(tick["meanMs"]) * 1e6 + 51) * period, "server totals exceed tick window")
        for key in TOTALS + (MAIN if detailed_main else []):
            need(sum(r[key] for r in rows) <= int(head[key]), "peak sum exceeds " + key)
    return peaks


def pauses(text):
    """Use end-of-pause timestamps only. Concurrent cycles are not pauses."""
    result = []
    for line in text.splitlines():
        if not re.search(r"\bGC\(\d+\) Pause ", line):
            continue
        match = re.fullmatch(r"\[([^\]]+)\]\[\d+(?:\.\d+)?s\]\[info\s*\]\[gc\s*\] GC\((\d+)\) Pause "
                             r".+ (\d+(?:\.\d+)?)ms", line)
        need(match, "unexpected G1 pause format")
        wall = datetime.strptime(match[1], "%Y-%m-%dT%H:%M:%S.%f%z")
        end = round(wall.timestamp() * 1000)
        duration = float(match[3])
        need(0 <= duration < 3600000, "invalid GC pause")
        result.append((end - duration, end))
    return result


def estimate(row, events):
    """Approximate overlap in ms. Reject inconsistent clocks or wide observation brackets."""
    start, end = row["startMs"], row["endMs"]
    elapsed = row["ns"] / 1e6
    if (max(row["startLagNs"], row["endLagNs"]) > 1000000
            or end < start or abs(elapsed - (end - start)) > 2):
        return None
    # Anchor to the millisecond clock at the end of the tick. Merge overlapping
    # spans to avoid double counting even when log timestamps are rounded.
    total, cursor = 0.0, end - elapsed
    for a, b in sorted(events):
        if a >= end:
            break
        if b > cursor:
            total += max(0.0, min(b, end) - max(a, cursor))
            cursor = b
    return min(elapsed, total)


def report(folder, skip, coordinates=False):
    build = Path(__file__).resolve().parents[2] / "build"
    need(folder.resolve().parent == build and folder.name.startswith("nut-pack-") and folder.resolve() == folder.absolute()
         and (folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes(), "expected completed lab")
    log = folder / "gc-lab.log"
    console = folder / "console.txt"
    jar, = folder.glob("Crucible-*-server.jar")
    need(all(p.resolve() == folder.resolve() / p.name for p in (log, console, jar)), "wrong local source")
    run = json.loads((folder / "writer-run.json").read_text("utf8"))
    for path, key in ((log, "gcDigest"), (console, "peakConsoleDigest"), (jar, "jar")):
        need(hashlib.sha256(path.read_bytes()).hexdigest() == run.get(key), "source mismatch: " + key)
    events = pauses(log.read_text("utf8"))
    text = console.read_text("utf8", errors="replace")
    cadence, _ = windows(text)
    need(0 <= skip < len(cadence), "no windows to report")
    peaks = verify(text, int(cadence[0][1]["ticks"]), len(cadence))
    print("Ordinary peaks and scheduled saves, ms. GC overlap is approximate. Times include children.")
    with_main = "schedulerNs" in peaks[1][0]
    suffix = " scheduler queue chunkIO network sync_ms/count task_ms/type" if with_main else ""
    print("window tick kind ms gc_est world tile pre post busiest_world sample_ms/type callback_ms/method" + suffix)
    for window in range(skip + 1, len(cadence) + 1):
        for row in peaks[window]:
            overlap = estimate(row, events)
            values = [f"{row[k] / 1e6:.3f}" for k in ("worldNs", "tileNs", "preNs", "postNs")]
            tile = row.get("tileType", "-").split(".")[-1]
            if "meta" in row:
                tile += "#" + str(row["meta"])
                if coordinates:
                    tile += "@" + ",".join(str(row[k]) for k in ("tileDim", "x", "y", "z"))
            callback = (".".join(row[k] for k in ("scope", "phase", "handler")) if "handler" in row else "-")
            tasks = []
            if with_main:
                tasks = [f"{row[k] / 1e6:.3f}" for k in PARTS]
                tasks += [f"{row['syncTaskNs'] / 1e6:.3f}/{row['syncTasks']}",
                          f"{row['taskPeakNs'] / 1e6:.3f}/{row.get('taskType', '-')}"]
            print(window, row["tick"], row["kind"], f"{row['ns'] / 1e6:.3f}",
                  "?" if overlap is None else f"{overlap:.1f}", *values,
                  f"{row['worldPeakNs'] / 1e6:.3f}/{row['dim']}",
                  f"{row['samplePeakNs'] / 1e6:.3f}/{tile}", f"{row['handlerPeakNs'] / 1e6:.3f}/{callback}", *tasks)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("lab", type=Path)
    cli.add_argument("--skip", type=int, default=2)
    cli.add_argument("--include-coordinates", action="store_true")
    args = cli.parse_args()
    report(args.lab, args.skip, args.include_coordinates)
