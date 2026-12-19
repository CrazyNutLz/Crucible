"""Report nonblocking queue observations from matched --watch-io --cpu-report pack labs."""
import argparse
import json
from pathlib import Path
import re
import statistics

from compare_lab import read as tick_windows


SWITCHES = ("bulkRegionHeaders", "reuseChunkBytes", "carryRegistry", "directRegistryCheck", "packSaveLists",
            "reuseDeflaters", "compactChunkIndex", "singleTicketLookup", "fastIntervals", "reserveTileTags",
            "directTagWrite", "sharedListBlocks", "packUnloadLists", "sharedChecksums", "compactGzipBuffers",
            "streamSaveLists", "stageRegionWrites", "compareEmptyTickets", "coalesceGzipWrites",
            "guardRegionCache")


def switch(settings, key):
    values = [s.split("=", 1)[1] for s in settings if s.startswith("-Dnut." + key + "=")]
    if not values:
        return False
    if len(values) != 1 or values[0] not in ("true", "false"):
        raise ValueError(f"Ambiguous or non-boolean {key}")
    return values[0] == "true"


def sample(folder, skip, compression=False, toggle=None):
    identity, timing = tick_windows(folder, skip)
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    settings = record["flags"]
    workers, = [int(s.split("=")[1]) for s in settings if s.startswith("-Dnut.gzipWorkers=")]
    parallel = "-Dnut.parallelChunks=true" in settings
    if toggle:
        if toggle not in SWITCHES:
            raise ValueError("Invalid switch")
        record["flags"] = [s for s in settings if not s.startswith("-Dnut." + toggle + "=")]
    elif compression:
        record["flags"] = [s for s in settings if not s.startswith(("-Dnut.sharedListBlocks=", "-Dnut.reuseDeflaters="))]
    else:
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
    if compression or toggle:
        if toggle:
            row += f"  {toggle}={int(switch(settings, toggle))}"
        shared = "-Dnut.sharedListBlocks=true" in settings
        pool = "-Dnut.reuseDeflaters=true" in settings
        row += f"  {int(shared)}/{int(pool)} {delta('gzipSharedJobsTotal'):5} {delta('gzipSharedWritesTotal'):6}"
        usage = [dict(re.findall(r"(\w+)=([\w-]+)", line)) for line in text.splitlines()
                 if "NutProbe resources point=" in line]
        for thread in ("Server_thread", "File_IO_Thread"):
            a, b = [m for m in usage if m["thread"] == thread]
            mb = (int(b["bytes"]) - int(a["bytes"])) / 1048576
            cpu = (int(b["cpuNs"]) - int(a["cpuNs"])) / 1e6
            row += f" {mb:8.1f} {cpu:8.1f}"
        gc = re.findall(r"NutProbe gc point=\w+ collections=(\d+) millis=(\d+)", text)
        row += f" {int(gc[1][0]) - int(gc[0][0]):3} {int(gc[1][1]) - int(gc[0][1]):5}"
        if "-Dnut.regionTimings=true" in settings:
            a, b = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in text.splitlines()
                    if "NutProbe regions point=" in line]
            row += (f"  region opens/ms at ready={a['opens']}/{int(a['openNs']) / 1e6:.1f}"
                    f" interval={int(b['opens']) - int(a['opens'])}/{(int(b['openNs']) - int(a['openNs'])) / 1e6:.1f}")
            for key in ("stageAppends", "stageReuses", "stageFailed", "guardedWrites", "reboundWrites", "guardFailures"):
                if key in b:
                    row += f"  {key}={int(b[key]) - int(a[key])}"
        if "gzipGatherFilesTotal" in end:
            row += (f"  gathered={delta('gzipGatherFilesTotal')} busy={delta('gzipGatherBusyTotal')}"
                    f" avoidedWrites={delta('gzipAvoidedWritesTotal')}")
        if "-Dnut.compareEmptyTickets=true" in settings:
            saves = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in text.splitlines()
                     if "[NutSave] merged=true" in line]
            if len(saves) != len(rounds):
                raise ValueError(f"{folder} has incomplete ticket comparison metrics")
            for key in ("emptyTicketHits", "emptyTicketChecks", "occupiedTicketWrites"):
                row += f"  {key}={sum(int(s[key]) for s in saves)}"
        if "gzipCrcBytesTotal" in end:
            row += f"  combinedMiB={delta('gzipCrcBytesTotal') / 1048576:.1f}"
        if "zlibReuseTotal" in end:
            row += f"  reused={delta('zlibReuseTotal')} unjoined={delta('zlibUnjoinedTotal')}"
    return (identity, record), row


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("labs", nargs="+", type=Path)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--toggle", choices=SWITCHES, help="vary exactly one boolean experimental option")
    modes.add_argument("--compression", action="store_true", help="vary only shared metadata blocks and codec reuse")
    parser.add_argument("--skip", type=int, default=2, help="windows to exclude from timing, including the unload")
    args = parser.parse_args()
    if args.skip < 0:
        parser.error("--skip must be non-negative")
    if args.toggle:
        variants = {switch(json.loads((p / "writer-run.json").read_text("utf8"))["flags"], args.toggle)
                    for p in args.labs}
        if variants != {True, False}:
            parser.error("Provide both a disabled and enabled run")
    samples = [sample(p, args.skip, args.compression, args.toggle) for p in args.labs]
    if any(key != samples[0][0] for key, row in samples):
        parser.error("Mismatched build, base, recipe, settings, tick windows or active worlds")
    print("Medians in ms except peak tick, idle count and final explicit drain. Worker counters include all rounds.")
    print("lab                n chunks       save   median      p95      p99     peak idle observed_ms   drainMs   gzip   zlib fallbacks")
    if args.compression or args.toggle:
        print("Extra columns include shared/pool, shared jobs, writes, main MiB/CPU ms, writer MiB/CPU ms and GC count/time ms")
    for _, row in samples:
        print(row)
