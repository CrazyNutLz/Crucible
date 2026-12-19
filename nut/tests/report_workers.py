"""Report nonblocking queue observations from matched --watch-io --cpu-report pack labs."""
import argparse
import json
from pathlib import Path
import re
import statistics

from compare_lab import read as tick_windows


def sample(folder, skip):
    identity, timing = tick_windows(folder, skip)
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    settings = record["flags"]
    workers, = [int(s.split("=")[1]) for s in settings if s.startswith("-Dnut.gzipWorkers=")]
    parallel = "-Dnut.parallelChunks=true" in settings
    record["flags"] = [s for s in settings if not s.startswith(("-Dnut.gzipWorkers=", "-Dnut.parallelChunks="))]
    if not record["base"] or "-Dnut.lab.cpuReport=true" not in settings:
        raise ValueError(f"{folder} needs a common seed and CPU report")
    text = (folder / "console.txt").read_text("utf8", errors="replace").split("CONSOLE: Forcing save")[0]
    rounds = list(re.finditer(r"NutProbe round=\d+ events=\d+ unique=\d+", text))
    text = text[:rounds[-1].end()]
    waits = re.findall(r"NutProbe writer round=(\d+) status=(idle|nextSave) checks=\d+ ms=([\d.]+)", text)
    if [int(a) for a, _, _ in waits] != list(range(1, len(rounds))) or skip >= len(waits):
        raise ValueError(f"{folder} has no comparable queue observations")
    observed = [float(ms) for _, status, ms in waits[skip:] if status == "idle"]
    total = len(waits) - skip
    # The next save can begin before an idle tick. Do not equate the
    # observation cutoff with a completed drain, or silently drop long runs.
    median = f"{statistics.median(observed):.1f}" if len(observed) == total else "incomplete"
    drain, = re.findall(r"NutProbe drainMs=([\d.]+)", text)
    start, end = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in text.splitlines()
                  if "NutProbe compression point=" in line]
    def delta(key):
        return int(end[key]) - int(start[key])

    name = f"{workers} {'parallel' if parallel else 'serial'}"
    row = (f"{folder.name} {name:10} {timing['worldPassMs']:8.2f} {timing['medianMs']:8.3f} "
           f"{timing['p95Ms']:8.3f} {timing['p99Ms']:8.3f} {timing['maximumTickMs']:8.1f} "
           f"{len(observed)}/{total} {median:>11} {float(drain):9.1f} "
           f"{delta('gzipBlocksTotal'):6} {delta('zlibBlocksTotal'):6} "
           f"{delta('gzipFallbacksTotal') + delta('zlibFallbacksTotal'):4}")
    return (identity, record), row


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("labs", nargs="+", type=Path)
    parser.add_argument("--skip", type=int, default=2, help="windows to exclude from timing, including the unload")
    args = parser.parse_args()
    if args.skip < 0:
        parser.error("--skip must be non-negative")
    samples = [sample(p, args.skip) for p in args.labs]
    if any(key != samples[0][0] for key, row in samples):
        parser.error("Mismatched build, base, recipe, settings, tick windows or active worlds")
    print("Medians in ms except peak tick, idle count and final explicit drain. Worker counters include all rounds.")
    print("lab                n chunks       save   median      p95      p99     peak idle observed_ms   drainMs   gzip   zlib fallbacks")
    for _, row in samples:
        print(row)
