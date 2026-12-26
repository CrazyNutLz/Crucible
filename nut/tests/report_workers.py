"""Report nonblocking queue observations from matched --watch-io --cpu-report pack labs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import statistics

from compare_lab import read as tick_windows


SWITCHES = ("bulkRegionHeaders", "reuseChunkBytes", "carryRegistry", "directRegistryCheck", "packSaveLists",
            "reuseDeflaters", "compactChunkIndex", "singleTicketLookup", "fastIntervals", "reserveTileTags",
            "directTagWrite", "sharedListBlocks", "packUnloadLists", "sharedChecksums", "compactGzipBuffers",
            "streamSaveLists", "stageRegionWrites", "compareEmptyTickets", "coalesceGzipWrites",
            "guardRegionCache", "tileCursor", "tileLookahead", "worldListeners", "saveEnergyCells", "chunkSlots",
            "smallEntityQueries", "hopperOwners", "sparseChunks")


def switch(settings, key):
    values = [s.split("=", 1)[1] for s in settings if s.startswith("-Dnut." + key + "=")]
    if not values:
        return False
    if len(values) != 1 or values[0] not in ("true", "false"):
        raise ValueError(f"Ambiguous or non-boolean {key}")
    return values[0] == "true"


def activity(start, end, workers):
    """Intersected raw DEFLATE intervals, measured from ready until final drain."""
    keys = ("compressionJobs", "compressionBytes", "queuedNs", "workerNs", "producerNs",
            "busyNs", "jointNs", "multiNs", "overlapNs", "compressionWaits", "waitNs")
    if (start["point"], end["point"]) != ("ready", "drained") or any(
            int(c["gzipWorkers"]) != workers for c in (start, end)):
        raise ValueError("Unmatched compression snapshots")
    elapsed = {key: int(end[key]) - int(start[key]) for key in keys}
    peak = int(end["compressionPeak"])  # High-water mark since JVM startup.
    busy, joint, multi, overlap = (elapsed[k] for k in ("busyNs", "jointNs", "multiNs", "overlapNs"))
    # busy counts one worker. During multi, at least one and at most
    # (peak - 1) additional workers contribute to the sum of worker intervals.
    if not (min(elapsed.values()) >= 0 and elapsed["compressionJobs"] > 0 and busy > 0
            and 1 <= peak <= workers <= 4 and 0 <= int(start["compressionPeak"]) <= peak
            and joint <= elapsed["producerNs"]
            and max(multi, joint) <= overlap <= min(busy, joint + multi)
            and busy + multi <= elapsed["workerNs"] <= busy + (peak - 1) * multi):
        raise ValueError(f"Inconsistent compression intervals at peak {peak}: {elapsed}")
    return peak, elapsed


def activity_row(start, end, workers):
    peak, a = activity(start, end, workers)
    jobs = a["compressionJobs"]
    busy = a["busyNs"]
    concurrent = a["workerNs"] / busy
    # An interval with two workers and a producer belongs to both counters.
    # Use their union once for the fraction of busy time with parallel work.
    both = a["jointNs"] + a["multiNs"] - a["overlapNs"]
    return (f"  tasks={jobs} peakEver={peak} avgWhileBusy={concurrent:.3f}"
            f" busyMs={busy / 1e6:.2f} multiMs={a['multiNs'] / 1e6:.2f}"
            f" jointMs={a['jointNs'] / 1e6:.2f} overlapMs={a['overlapNs'] / 1e6:.2f}"
            f" bothMs={both / 1e6:.2f} overlapPctOfBusy={100 * a['overlapNs'] / busy:.2f}"
            f" meanQueueUs={a['queuedNs'] / (1000 * jobs):.2f}"
            f" waits={a['compressionWaits']} waitMs={a['waitNs'] / 1e6:.2f}")


def fallback_details(start, end):
    """Preserve unknown causes in older samples instead of guessing a queue rejection."""
    labels = ("Rejected", "Interrupted", "Timeout", "WorkerFailure")

    def counts(row, prefix):
        total = int(row[prefix + "FallbacksTotal"])
        keys = [prefix + part + "Total" for part in labels]
        if total < 0:
            raise ValueError("negative fallback count")
        if not any(k in row for k in keys):
            return [0] * len(keys) + [total]
        if not all(k in row for k in keys):
            raise ValueError("incomplete fallback reasons")
        values = [int(row[k]) for k in keys]
        if min(values) < 0 or sum(values) != total:
            raise ValueError("invalid fallback accounting")
        return values + [0]

    result = ""
    for prefix in ("gzip", "zlib"):
        a, b = counts(start, prefix), counts(end, prefix)
        for label, old, new in zip(labels + ("Unclassified",), a, b):
            if new < old:
                raise ValueError("fallback counters reset within run")
            if new > old:
                result += f"  {prefix}{label}={new - old}"
    return result


def sample(folder, skip, compression=False, toggle=None):
    identity, timing = tick_windows(folder, skip)
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    jars = list(folder.glob("Crucible-*-server.jar"))
    if (len(jars) != 1 or jars[0].resolve() != folder.resolve() / jars[0].name
            or hashlib.sha256(jars[0].read_bytes()).hexdigest() != record["jar"]):
        raise ValueError(f"{folder} has an ambiguous or changed core")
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
    start, end = [dict(re.findall(r"(\w+)=([\w-]+)", line)) for line in text.splitlines()
                  if "NutProbe compression point=" in line]
    def delta(key):
        return int(end[key]) - int(start[key])

    name = f"{workers} {'parallel' if parallel else 'serial'}"
    row = (f"{folder.name} {name:10} {timing['worldPassMs']:8.2f} {timing['saveTickMs']:8.2f} "
           f"{timing['medianMs']:8.3f} "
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
    if "-Dnut.workerTimings=true" in settings:
        row += activity_row(start, end, workers)
    return (identity, record), row + fallback_details(start, end)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("labs", nargs="+", type=Path)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--toggle", choices=SWITCHES, help="vary exactly one boolean experimental option")
    modes.add_argument("--compression", action="store_true", help="vary only shared metadata blocks and codec reuse")
    parser.add_argument("--skip", type=int, default=2, help="windows to exclude from timing, including the unload")
    args = parser.parse_args()
    if len({p.resolve() for p in args.labs}) != len(args.labs):
        parser.error("Use each independent run only once")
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
    print("Percentiles exclude saves. worldPass is just the world phase. saveTick includes the entire saving tick.")
    if any("avgWhileBusy=" in row for _, row in samples):
        print("Raw DEFLATE wall time only. overlap = multi + joint - both. Its denominator is worker busy time, not total runtime.")
    print("lab               n chunks    worldPass saveTick   median      p95      p99     peak idle observed_ms   drainMs   gzip   zlib fallbacks")
    if args.compression or args.toggle:
        print("Extra columns include shared/pool, shared jobs, writes, main MiB/CPU ms, writer MiB/CPU ms and GC count/time ms")
    for _, row in samples:
        print(row)
