"""Offline cross-check for 1.4 batch-2 metrics. All times here are durations.

For a stopped synthetic lab we retain two integer clocks and an ordinal. No wall
clock, world, player, event text, method stacks or machine paths are included.
Run python -B -X utf8 nut/tests/matrix_ticks.py metrics.zip in a source checkout.
"""
import argparse
import csv
import io
from collections import defaultdict
from itertools import chain
from statistics import fmean, median
from zipfile import ZipFile

import matrix_compare as mc
from report_cadence import check
from report_matrix import PERIOD, stages

PROFILE = ("profD2", "profBulk2")
HEADER = "tick,bodyNs,previousStartIntervalNs"
MS = 1_000_000


def encode(pace):
    check(len(pace.starts) == len(pace.work) and pace.starts[0] == 0, "unexpected clock")
    return HEADER + "\n" + "".join(f"{i+1},{t},{pace.starts[i]-pace.starts[i-1] if i else 0}\n"
                                 for i, t in enumerate(pace.work))


def decode(text, count):
    lines = text.splitlines()
    check(len(lines) == count + 1 and lines[0] == HEADER, "wrong trace length or format")
    work, gaps = [], []
    for i, line in enumerate(lines[1:], 1):
        parts = line.split(",")
        check(len(parts) == 3 and all(p.isascii() and p.isdecimal() and len(p) <= 19 for p in parts),
              "non-numeric or missing duration")
        number, t, gap = map(int, parts)
        check(i == number and t > 0, "unordered or missing tick")
        check(gap >= work[-1] if work else gap == 0, "overlap or absolute time")
        work.append(t)
        gaps.append(gap)
    return work, gaps


def match(row, name, value):
    # report_matrix.write rounds all derived measurements to six decimals (one ns).
    check(abs(float(row[name]) - value) <= 0.50001e-6, "inconsistent " + name)


def percentile(sorted_ns, p):
    # Equivalent nearest rank, specified in percent, with no interpolation.
    return sorted_ns[(len(sorted_ns) * p + 99) // 100 - 1] / MS


def check_times(row, series, prefix=""):
    def key(name):
        return prefix + name[0].upper() + name[1:] if prefix else name
    ordered = sorted(series)
    match(row, key("count"), len(series))
    match(row, key("meanMs"), sum(series) / len(series) / MS)
    match(row, key("maxMs"), ordered[-1] / MS)
    for p in (50, 95, 99):
        match(row, key(f"p{p}Ms"), percentile(ordered, p))
    for threshold in (50, 100):
        match(row, key("over" + str(threshold)), sum(t > threshold * MS for t in series))


def band(gap):
    if gap < 48*MS:
        return "under48"
    if gap < 52*MS:
        return "48to52"
    return "59to64" if 59*MS <= gap < 64*MS else "other"


def frames_for_arm(label, raw, windows, detail, profile=False):
    body, gaps = raw
    count = 40 if profile else 90
    check(len(body) == len(gaps) == count * PERIOD and len(windows) == count, "missing windows")
    batches = defaultdict(list)
    intervals = defaultdict(list)
    for i, row in enumerate(windows):
        start = i * PERIOD
        name = row["stage"]
        check(row["label"] == label and int(row["window"]) == i+1, "misaligned label or window")
        times = body[start:start + PERIOD]
        check_times(row, times[:-1])
        match(row, "saveTickMs", times[-1] / MS)
        batches[name].append((start, times))
        if name != "setup":
            for j in range(1, PERIOD - 1):
                intervals[name, band(gaps[start+j])].append(times[j])
    names = [s for s in stages(profile) if not (label == "matA3" and s == "early.256")]
    check([s for s in batches if s != "setup"] == names, "stage order changed")
    check(set(detail) == set(names), "missing or extra stage")
    for name in names:
        row, frames = detail[name], batches[name]
        check(row["label"] == label and row["stage"] == name, "unmatched row")
        start = int(row["first"]) - 1
        check([i for i, values in frames] == list(range(start, start + int(row["count"]), PERIOD)),
              "interrupted stage")
        stream = list(chain.from_iterable(values for _, values in frames))
        check_times(row, stream)
        ordinary = [t for _, values in frames for t in values[:-1]]
        check_times(row, ordinary, "ordinary")
        saves = [v[-1] for _, v in frames]
        match(row, "saveMeanMs", fmean(saves) / MS)
        match(row, "saveMaxMs", max(saves) / MS)
        lengths = sorted(gaps[i+1] for pos, _ in frames for i in range(pos, pos+PERIOD-1))
        for p in (50, 95):
            match(row, f"gapP{p}Ms", percentile(lengths, p))
        match(row, "gapMeanMs", fmean(lengths) / MS)
    return batches, intervals


def segment(batches, names):
    frames = [values for s in names for _, values in batches[s]]
    return ([t for row in frames for t in row], [t for row in frames for t in row[:-1]],
            [row[-1] for row in frames])


def excess(ns):
    return sum(max(0, t - 50*MS) for t in ns) / MS


def block_means(batches, names):
    # 20-tick aligned groups. Only the autosave is omitted in each final block.
    return [fmean(values[i:min(i+20, PERIOD-1)]) / MS for s in names
            for _, values in batches[s] for i in range(0, PERIOD, 20)]


def aligned(a, b, frames, preceding):
    """Use complete stages at dominant common cadence, including ordinary tails and GC."""
    choices = mc.supported([a, b], preceding, mc.SCOPES["common25"])
    names = [s for s, g in choices.items() if
             all(int(preceding[mc.ARMS[k], s, g]["count"]) * 10 >= 9 * 796 for k in (a, b))]
    if not names:
        return None
    left, right = (segment(frames[k], names) for k in (a, b))
    blocks = [x-y for x, y in zip(block_means(frames[a], names), block_means(frames[b], names))]
    check(len(blocks) == 40*len(names), "block count")
    return dict(pair=a+b, stages=len(names), names=names,
                saving=mc.delta(fmean(left[1])/MS, fmean(right[1])/MS),
                total=mc.delta(fmean(left[0])/MS, fmean(right[0])/MS),
                wins=sum(x > 0 for x in blocks), blocks=len(blocks), median=median(blocks))

def verify(archive):
    cohort, detail, preceding = mc.load(archive)
    frames = {}

    def read(path):
        check(archive.namelist().count(path) == 1 and archive.getinfo(path).file_size <= 2 * 1024**2,
              "missing, ambiguous or oversized trace")
        return archive.read(path).decode("utf8")

    def table(path):
        return list(csv.DictReader(io.StringIO(read(path + ".csv"))))

    for key, label in list(mc.ARMS.items()) + list(zip(("D", "E"), PROFILE)):
        profile = label in PROFILE
        raw = decode(read(f"ticks/{label}.csv"), PERIOD*(40 if profile else 90))
        if profile:
            windows = table(f"timers-{label}/windows")
            rows = table(f"timers-{label}/checks")
            d = {r["stage"]: r for r in rows}
            check(len(d) == len(rows), "duplicate profile stage")
        else:
            group = ("supplement" if key in ("A′", "S") else "range" if key == "R" else "abc")
            windows = [r for r in table(f"report/{group}/windows") if r["label"] == label]
            d = {s: r for (lab, s), r in detail.items() if lab == label}
        batches, intervals = frames_for_arm(label, raw, windows, d, profile)
        frames[key] = batches
        if profile:
            continue
        actual = {(s, k): v for (arm, s, k), v in preceding.items() if arm == label}
        check(set(actual) == set(intervals), "missing interval group")
        for rk, values in intervals.items():
            check_times(actual[rk], values)
        for scope, names in mc.SCOPES.items():
            values = segment(batches, names)
            for prefix, seq in zip(("", "ordinary", "save"), values):
                check_times(cohort[label, scope], seq, prefix)
    return frames, preceding


def show(archive):
    frames, groups = verify(archive)
    print("Verified 6 x 36,000 and 2 x 16,000 synthetic ticks.")
    print("Excess body time above 50 ms across the same 25 stages (ms).")
    for k in mc.ARMS:
        _, ordinary, saves = segment(frames[k], mc.SCOPES["common25"])
        print(f"{k:3}  ordinary {excess(ordinary):9.3f}  save ticks {excess(saves):9.3f}")
    print("Complete stages at >=90% common preceding band. No trimming within a stage.")
    print("Pair    Stages     Mean saving    Ordinary saving    Faster blocks    Median block saving")
    for a, b in mc.PAIRS:
        r = aligned(a, b, frames, groups)
        if not r:
            print(a+b, "no common stage")
            continue
        print(f"{a+b:5} {r['stages']:7d}  " +
              "   ".join(f"{ms:+7.3f} {pct:+6.2f}%" for ms, pct in (r["total"], r["saving"])) +
              f"    {r['wins']:4d}/{r['blocks']:<4d}       {r['median']:+7.3f} ms")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("metrics")
    with ZipFile(parser.parse_args().metrics) as archive:
        show(archive)
