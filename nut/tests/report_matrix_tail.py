"""Measure the interval following a save and the explicit release work in the synthetic matrix.

Read completed test artifacts only. Never infer that a file is durable at a tick boundary.
"""
import argparse
from bisect import bisect_right
from collections import defaultdict
import csv
from pathlib import Path
import statistics

from report_cadence import check
from report_matrix import PERIOD, analyze, clean_run, fields, stages, summary, trace, write
from report_pacing import analyze as gc_overlap, estimate_clock, merged, overlap
from report_peaks import pauses
from report_series import quantile


def cycles_by_interval(pace, index, stop, samples):
    """Only interpolate within a clock bracket. Count partial ticks using actual start gaps."""
    window = index // PERIOD
    absent = dict(cycleSamples=0, cycleTicks=None, processMCycles=None)
    check(window and stop // PERIOD == window and index < stop, "bad cycle interval")
    a, b = pace.offsets[window - 1:window + 1]
    if a is None or b is None or abs(a - b) > 2_000_000:
        return absent
    first, last = pace.starts[window * PERIOD - 1], pace.starts[(window + 1) * PERIOD - 1]
    edges = [t + a + (b - a) * (t - first) // (last - first) for t in pace.starts[index:stop + 1]]
    if any(x >= y for x, y in zip(edges, edges[1:])):
        return absent
    data = [(t, c) for t, c in samples if edges[0] <= t < edges[-1]]
    if len(data) < 3 or data[-1][0] - data[0][0] < (edges[-1] - edges[0]) // 2:
        return absent
    check(all(x[0] < y[0] and 0 <= x[1] <= y[1] for x, y in zip(data, data[1:])),
          "non-monotone process counter")

    def fraction(t):
        i = bisect_right(edges, t) - 1
        return i + (t - edges[i]) / (edges[i + 1] - edges[i])

    elapsed = fraction(data[-1][0]) - fraction(data[0][0])
    return dict(cycleSamples=len(data), cycleTicks=elapsed,
                processMCycles=(data[-1][1] - data[0][1]) / elapsed / 1e6)


def after_save(label, pace, windows, samples, gc):
    # Analyze the SECOND interval only. The first follows setup, feeding and inventory checks.
    check(len(windows) * PERIOD == len(pace.work) == len(pace.starts), "incomplete work trace")
    output = []
    done = set()
    for j, w in enumerate(windows):
        if j == 0 or w["stage"] == "setup" or w["stage"] != windows[j - 1]["stage"]:
            continue
        check(w["stage"] not in done, "expected two successive windows")
        done.add(w["stage"])
        first = j * PERIOD
        for left, right in ((0, 100), (100, 200), (200, 300), (300, PERIOD - 1)):
            i, stop = first + left, first + right
            row = dict(label=label, stage=w["stage"], afterTick=first, first=left + 1, last=right,
                       previousSaveMs=pace.work[first - 1] / 1e6)
            row.update(summary(pace.work[i:stop]))
            row["meanGapMs"] = (pace.starts[stop] - pace.starts[i]) / (stop - i) / 1e6
            row.update(cycles_by_interval(pace, i, stop, samples))
            inside, outside, unknown, _ = gc_overlap(pace, range(i, stop), gc)
            row.update(gcInMs=inside if not unknown else None, gcOutsideMs=outside if not unknown else None,
                       gcUnknown=unknown)
            output.append(row)
    return output


def save_latency(label, pace, windows):
    """Offsets from a 20 TPS reference, never a claim about exact scheduler debt."""
    check(len(windows) * PERIOD == len(pace.starts) == len(pace.work), "bad tick coverage")
    out, seen = [], set()
    for k in range(1, len(windows)):
        stage = windows[k]["stage"]
        if stage == "setup" or windows[k - 1]["stage"] != stage:
            continue
        check(stage not in seen, "more than two measurement windows")
        seen.add(stage)
        i = k * PERIOD - 1
        elapsed = [pace.starts[j] - pace.starts[i] for j in range(i, i + PERIOD + 1)]
        intervals = [b - a for a, b in zip(elapsed, elapsed[1:])]
        check(all(x > 0 for x in intervals), "nonmonotone starts")
        delta = [n - k * 50_000_000 for k, n in enumerate(elapsed)]
        out.append(dict(label=label, stage=stage, tick=i + 1, saveTickMs=pace.work[i] / 1e6,
                        nextStartMs=elapsed[1] / 1e6, firstOffsetMs=delta[1] / 1e6,
                        offset20Ms=delta[20] / 1e6, offset400Ms=delta[400] / 1e6,
                        shortFirst19=sum(d < 25_000_000 for d in intervals[1:20]),
                        firstWithinTick=next((j for j in range(1, 21) if delta[j] <= 50_000_000), None)))
    return out


def gc_effects(label, pace, windows, gc):
    """Wall-aligned overlap, including both sides of the tick boundary. Keep unknowns separate."""
    ranges = merged(gc)
    ends = [b for a, b in ranges]
    result = {}
    check(len(windows) * PERIOD == len(pace.work), "bad GC trace")
    for t, ns in enumerate(pace.work):
        stage = windows[t // PERIOD]["stage"]
        role = "setup" if stage == "setup" else "steady"
        kind = "save" if (t + 1) % PERIOD == 0 else "ordinary"
        r = result.setdefault((role, kind), dict(label=label, scope=role, kind=kind, count=0, over50=0,
                                                 missing=0, over50Missing=0, inTick=0, inTickMs=0.0,
                                                 betweenMs=0.0, over50WithGc=0, over50InTickMs=0.0))
        r["count"] += 1
        r["over50"] += ns > 50_000_000
        times = estimate_clock(pace, t) if t + 1 < len(pace.work) else None
        if times is None:
            r["missing"] += 1
            r["over50Missing"] += ns > 50_000_000
            continue
        start, end, stop = times
        inside = overlap(ranges, ends, start, end)
        r["inTick"] += inside > 0
        r["inTickMs"] += inside
        r["betweenMs"] += overlap(ranges, ends, end, stop)
        if ns > 50_000_000 and inside > 0:
            r["over50WithGc"] += 1
            r["over50InTickMs"] += inside
    return list(result.values())


def slow_sample(line):
    attrs = fields(line)
    check(attrs["interrupted"] in ("true", "false"), "invalid interrupted flag")
    sample = {k: int(attrs[k]) for k in ("waitNs", "clearNs", "anvilNs", "otherNs", "anvilCalls", "otherCalls")}
    check(min(sample.values()) >= 0 and sample["waitNs"] >= sample["anvilNs"] + sample["otherNs"],
          "impossible overlap")
    check(sample["waitNs"] + sample["clearNs"] >= 50_000_000, "below flush reporting threshold")
    sample["interrupted"] = int(attrs["interrupted"] == "true")
    return sample


def expected_ids(stage, profile):
    # Replay DimensionMatrixProbe.setup only for the new synthetic targets, never other worlds.
    if stage.startswith("empty.") and stage != "empty.256":
        low = int(stage.split(".")[1])
        high = 2 * low if low else 256 if profile else 32
    elif stage in ("fixedIdle.32", "scaledIdle.64"):
        low, high = 32, 256
    else:
        return []
    return sorted(range(low, high), key=lambda i: i % 128)


def decoded_releases(lines, positions, detailed):
    queue = None
    used = 0
    for line in lines:
        if "[NutFlush] waitNs=" in line:
            check(detailed and queue is None, "ambiguous slow barrier")
            queue = slow_sample(line)
        if "[NutUnload] dim=" not in line or " saveMs=" not in line:
            continue
        d = fields(line)
        target = int(d["dim"]) - 1100
        if not 0 <= target < 256:
            check(queue is None, "foreign barrier in transition")
            continue
        check(used < len(positions) and target == positions[used], "unexpected unload order")
        used += 1
        save, flush = float(d["saveMs"]), float(d["flushMs"])
        check(save >= 0 and flush >= 0, "invalid release timing")
        if queue is not None:
            check((queue["waitNs"] + queue["clearNs"]) / 1e6 <= flush + .001, "flush exceeds enclosing timer")
        yield target % 128, save, flush, queue
        queue = None
    check(used == len(positions) and queue is None, "incomplete barriers")


def releases(label, text, pace, profile):
    groups = text.split("NutMatrix preparing stage=")[1:]
    check([g.split()[0] for g in groups] == stages(profile), "incomplete setup sequence")
    output = []
    for group in groups:
        stage = group.split()[0]
        ids = expected_ids(stage, profile)
        if not ids:
            continue
        header = fields(group.splitlines()[0])
        first = int(header["tick"]) - 1
        check(first > 0 and first % PERIOD == 0, "setup not after save")
        lines = group.split("NutMatrix verify stage=")[0].splitlines()
        data = list(decoded_releases(lines, ids, profile))
        batches = defaultdict(float)
        summary_ns = defaultdict(int)
        slow = []
        for delay, save, flush, sample in data:
            batches[delay] += save + flush
            if sample is not None:
                slow.append(sample)
                for key, v in sample.items():
                    summary_ns[key] += v
        for delay, elapsed in batches.items():
            check(elapsed <= pace.work[first + delay] / 1e6 + .004, "barriers exceed enclosing tick")
        by_flush = sorted(x[2] for x in data)
        prior = pace.work[first - 1] / 1e6
        r = dict(label=label, stage=stage, previousTick=first, previousSaveMs=prior,
                 releases=len(data), releaseTicks=len(batches), firstSaveMs=data[0][1], firstFlushMs=data[0][2],
                 firstReleaseTick=first + data[0][0] + 1, firstReleaseTickMs=pace.work[first + data[0][0]] / 1e6,
                 peakReleaseTickMs=max(pace.work[first + i] for i in batches) / 1e6,
                 flushP50Ms=statistics.median(by_flush), flushP95Ms=quantile(by_flush, 950),
                 flushMaxMs=max(by_flush), flushTotalMs=sum(by_flush),
                 saveTotalMs=sum(x[1] for x in data), flushOver50=sum(v > 50 for v in by_flush),
                 slowTraced=len(slow) if profile else None)
        for key in ("waitNs", "clearNs", "anvilNs", "otherNs", "anvilCalls", "otherCalls", "interrupted"):
            r["first" + key[0].upper() + key[1:]] = data[0][3][key] if data[0][3] else None
            r["slowSum" + key[0].upper() + key[1:]] = summary_ns[key] if slow else None
        output.append(r)
    return output

def inspect(folder, output, label, gc_text, *, quarantine_end=False):
    check(label.isalnum(), "invalid label")
    text = (folder / (label + ".log")).read_text("utf8", errors="replace")
    clean_run(text)
    text = text.split("NutMatrix COMPLETE")[0]
    args = (folder / (label + ".args")).read_text("utf8").splitlines()
    profile = "-Dnut.profileTicks=400" in args
    check("-Dnut.unloadTimings=true" in args and ("-Dnut.flushTimings=true" in args) == profile,
          "unexpected flush instrumentation")
    _, frames = analyze(folder, label, quarantine_end=quarantine_end)
    _, _, pace = trace(text)
    gc = pauses(gc_text) if gc_text else []
    check(gc, "missing G1 pause log")
    known = [off for off in pace.offsets if off is not None]
    check(known and any(0 <= start - known[0] / 1e6 <= pace.starts[-1] / 1e6 for start, _ in gc),
          "G1 clock outside test")
    effects = gc_effects(label, pace, frames, gc)
    barriers = releases(label, text, pace, profile)
    tails = []
    if not profile:
        with (folder / (label + ".cycles.csv")).open() as src:
            cycles = [tuple(map(int, row)) for row in csv.reader(src)]
        tails = after_save(label, pace, frames, cycles, gc)
        check(len(tails) == 4 * (len(stages()) - int(quarantine_end)), "missing follow-up windows")
    output.mkdir(exist_ok=True, parents=True)
    write(output / (label + "-barriers.csv"), barriers)
    write(output / (label + "-gc.csv"), effects)
    if tails:
        write(output / (label + "-tails.csv"), tails)
        write(output / (label + "-latency.csv"), save_latency(label, pace, frames))
    print("PASS", label, sum(x["releases"] for x in barriers), "release records,", len(tails), "post-save bands")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("label")
    parser.add_argument("--gc", type=Path, required=True, help="G1 log of this stopped matrix arm")
    parser.add_argument("--quarantine-end", action="store_true",
                        help="separate a verified startup End unload from a supplemental run")
    args = parser.parse_args()
    inspect(args.folder, args.output, args.label, args.gc.read_text("utf8"), quarantine_end=args.quarantine_end)
