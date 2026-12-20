"""Compare paired, stopped lab replays. Only the core and specified core options may differ."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from statistics import median

import compare_lab
from report_workers import SWITCHES


PERFORMANCE_FLAGS = set(SWITCHES) | {"paceExpiredUnloads"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def measure(folder, skip):
    identity, timing = compare_lab.read(folder, skip, quiet=True)
    metadata = json.loads((folder / "writer-run.json").read_text("utf8"))
    require(metadata.get("base") and metadata.get("metrics") == 2, "need a common stopped seed and current counters")
    require("recording" not in metadata and not (folder / ".recorded").exists() and not any(folder.glob("*.jfr")),
            "exclude JFR diagnostics from performance comparisons")
    jars = list(folder.glob("Crucible-*-server.jar"))
    require(len(jars) == 1 and jars[0].resolve() == folder.resolve() / jars[0].name, "ambiguous core in lab")
    require(hashlib.sha256(jars[0].read_bytes()).hexdigest() == metadata["jar"], "tested core changed")
    settings = {}
    keep = []
    for line in metadata.pop("flags"):
        key, _, value = line.partition("=")
        if key.startswith("-Dnut.") and key[6:] in PERFORMANCE_FLAGS:
            require(value in ("true", "false") and key[6:] not in settings, "ambiguous setting")
            settings[key[6:]] = value
        else:
            keep.append(line)
    require(not any(s.startswith("-Dnut.lab.trial=") for s in keep), "exclude interleaved diagnostics")
    require("-Dnut.lab.watchMoves=true" not in keep, "exclude inventory event observers")
    require("-Dnut.lab.cpuReport=true" in keep and "-Dnut.lab.watchIO=true" in keep, "missing counters")
    variant = metadata.pop("jar"), settings
    text = (folder / "console.txt").read_text("utf8", errors="replace").split("CONSOLE: Forcing save")[0]
    rounds = list(re.finditer(r"NutProbe round=\d+ events=\d+ unique=\d+", text))
    text = text[:rounds[-1].end()]
    waits = re.findall(r"NutProbe writer round=(\d+) status=(idle|nextSave) checks=\d+ ms=([\d.]+)", text)
    require([int(i) for i, _, _ in waits] == list(range(1, len(rounds))), "incomplete writer observations")
    require(0 <= skip < len(waits), "no writer measurements after warmup")
    for idx, (_, state, ms) in enumerate(waits):
        # A later save may interrupt a pending observation. Do not select only fast completions.
        if idx >= skip:
            require(state == "idle", "censored writer observation, use report_workers instead")
    timing["idleObservedMs"] = median(float(ms) for _, _, ms in waits[skip:])
    drain, = re.findall(r"NutProbe drainMs=([\d.]+)", text)
    timing["drainMs"] = float(drain)
    for thread, key in (("Server_thread", "mainMiB"), ("File_IO_Thread", "fileMiB")):
        points = re.findall(rf"NutProbe resources point=(ready|drained) thread={thread} tid=(\d+) bytes=(\d+)", text)
        require(len(points) == 2 and [p[0] for p in points] == ["ready", "drained"]
                and points[0][1] == points[1][1], "thread changed during sampling")
        timing[key] = (int(points[1][2]) - int(points[0][2])) / 1048576
        require(timing[key] >= 0, "allocation counter reversed")
    gc = re.findall(r"NutProbe gc point=(\w+) collections=(\d+) millis=(\d+)", text)
    require([row[0] for row in gc] == ["ready", "drained"], "incomplete GC sampling")
    for i, key in enumerate(("gcCount", "gcMs"), 1):
        timing[key] = int(gc[1][i]) - int(gc[0][i])
        require(timing[key] >= 0, "GC counter reversed")
    return (identity, metadata, sorted(keep)), variant, timing


def compare(left, right, skip=2):
    require(left and len(left) == len(right), "use equally sized groups")
    require(len({p.resolve() for p in left + right}) == len(left + right), "repeated sample directory")
    groups = [[measure(p, skip) for p in group] for group in (left, right)]
    key = groups[0][0][0]
    for group in groups:
        require(all(item[0] == key for item in group), "workload, pack, base, JVM or diagnostics differ")
        require(all(item[1] == group[0][1] for item in group), "mixed builds or settings within a group")
    print("Paired runs per group", len(left), "warmup windows excluded", skip)
    for label, group in zip(("control", "candidate"), groups):
        jar, settings = group[0][1]
        print(label, jar[:12], sorted(k for k, v in settings.items() if v == "true"))
    print("Medians across runs except maximumTickMs (worst). Memory and GC include warmup.")
    print("metric                 control    candidate      change     individual runs")
    for name in ("worldPassMs", "levelMs", "fmlMs", "chunkProviderMs", "otherWorldMs", "configMs",
                 "saveTickMs", "ordinaryMs", "medianMs", "p95Ms", "p99Ms",
                 "maximumTickMs", "allTicksMeanMs", "idleObservedMs", "drainMs", "mainMiB", "fileMiB",
                 "gcCount", "gcMs"):
        raw = [[sample[2][name] for sample in group] for group in groups]
        agg = max if name == "maximumTickMs" else median
        old, new = map(agg, raw)
        change = f"{(new / old - 1) * 100:+.1f}%" if old else "n/a"
        data = " / ".join(",".join(f"{n:.3f}" for n in values) for values in raw)
        print(f"{name:20} {old:10.4f} {new:12.4f} {change:>10}     {data}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--control", nargs="+", required=True, type=Path)
    cli.add_argument("--candidate", nargs="+", required=True, type=Path)
    cli.add_argument("--skip", default=2, type=int)
    args = cli.parse_args()
    compare(args.control, args.candidate, args.skip)
