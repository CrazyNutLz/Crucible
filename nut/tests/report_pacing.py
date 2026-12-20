"""Reconstruct start-to-start gaps separately from tick work and approximate GC overlap."""
import argparse
from bisect import bisect_right
from dataclasses import dataclass
from itertools import accumulate
from pathlib import Path
import re
import struct

from report_cadence import check
import report_peaks
import report_series


CLOCK = re.compile(r"\[NutClock\] window=(\d+) relativeStartNs=(\d+) epochMs=(\d+) fromEndNs=(\d+) widthNs=(\d+)")


@dataclass(frozen=True)
class Pace:
    period: int
    starts: list
    work: list
    offsets: list


def verify(text, series):
    check(series and len({len(s) for s in series}) == 1, "inconsistent tick counts")
    period, rounds = len(series[0]), len(series)
    text = text.split("CONSOLE: Forcing save")[0]
    gaps = []
    for frame in report_series.frames(text, period, rounds, "NutGap"):
        gaps.extend(struct.unpack(f">{period}q", frame))
    work = [v for row in series for v in row]
    check(gaps[0] == 0 and all(g > 0 and g >= w >= 0 for g, w in zip(gaps[1:], work[:-1])),
          "backward tick clock or overlapping ticks")
    starts = list(accumulate(gaps))
    offsets = []
    for line in text.splitlines():
        if "[NutClock]" not in line:
            continue
        marker = CLOCK.fullmatch(line[line.rindex("[NutClock]"):].rstrip())
        check(marker, "malformed clock anchor")
        number, relative, epoch, lag, width = map(int, marker.groups())
        check(number == len(offsets) + 1 <= rounds and lag >= width // 2 and epoch > 0, "bad clock marker")
        end = number * period - 1
        check(starts[end] == relative, "checkpoint interval total changed")
        # A bad wall clock cannot invalidate monotonic deltas. Do not assign GC overlap
        # where calibration was slow or the two independent clocks drifted apart.
        offset = epoch * 1_000_000 - (relative + work[end] + lag)
        offsets.append(offset if width <= 1_000_000 else None)
    check(len(offsets) == rounds, "missing clock anchor")
    return Pace(period, starts, work, offsets)


def span(pace, skip, until):
    stop = len(pace.offsets) if until is None else until
    check(0 <= skip < stop <= len(pace.offsets), "bad window range")
    # Keep both starts inside the selected window range. Never fabricate a
    # closing interval or pull in the preceding warmup save.
    return range(skip * pace.period, stop * pace.period - 1)


def groups(pace, indices):
    all_gaps, saves, normal, outside = [], [], [], []
    for t in indices:
        gap = pace.starts[t + 1] - pace.starts[t]
        all_gaps.append(gap)
        (normal if (t + 1) % pace.period else saves).append(gap)
        outside.append(gap - pace.work[t])
    return {"all": all_gaps, "after_save": saves, "after_ordinary": normal, "outside_body": outside}


def estimate_clock(pace, t):
    # Anchor the interval ending in this window. For a gap that straddles a
    # save boundary, these are the two windows containing its starts.
    i = (t + 1) // pace.period
    if not i:
        return None
    a, b = pace.offsets[i-1:i+1]
    if a is None or b is None or abs(a - b) > 2_000_000:
        return None
    # Interpolate between neighboring anchors so adjacent gaps share one
    # endpoint, even across a window boundary. Keep absolute time in integer ns.
    first, last = pace.starts[i * pace.period - 1], pace.starts[(i + 1) * pace.period - 1]
    if last - first + (b - a) <= 0:
        return None

    def aligned(relative):
        return (a + relative + (b - a) * (relative - first) // (last - first)) / 1e6

    return aligned(pace.starts[t]), aligned(pace.starts[t] + pace.work[t]), aligned(pace.starts[t + 1])


def merged(events):
    intervals = []
    for left, right in sorted(events):
        if not intervals or left > intervals[-1][1]:
            intervals.append((left, right))
        else:
            intervals[-1] = (intervals[-1][0], max(right, intervals[-1][1]))
    return intervals


def overlap(events, ends, start, stop):
    # Compare local GC log times in ms. Never add nested pause records twice.
    total = 0.0
    for i in range(bisect_right(ends, start), len(events)):
        a, b = events[i]
        if a >= stop:
            break
        total += max(0, min(stop, b) - max(start, a))
    return total


def analyze(pace, indices, gc):
    gc = merged(gc)
    ends = [b for a, b in gc]
    inside, between, unknown = 0.0, 0.0, 0
    longest = []
    for t in indices:
        gap = pace.starts[t + 1] - pace.starts[t]
        times = estimate_clock(pace, t)
        body, pause = None, None
        if times is None:
            unknown += 1
        else:
            start, work_end, stop = times
            body, pause = overlap(gc, ends, start, work_end), overlap(gc, ends, work_end, stop)
            inside += body
            between += pause
        if gap > 50_000_000:
            longest.append((gap, t, body, pause))
    return inside, between, unknown, sorted(longest, reverse=True)


def report(folder, skip=2, until=None, top=5):
    import json
    from report_collectors import verify as sealed
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    check("-Dnut.lab.tickPacing=true" in record["flags"], "missing tick interval observation")
    series = report_series.read(folder)
    pace = verify((folder / "console.txt").read_text("utf8", errors="replace"), series)
    indices = span(pace, skip, until)
    data = groups(pace, indices)
    print(folder.name, "matched starts", len(indices) + 1, "observed starts/s",
          round(len(indices) * 1e9 / sum(data["all"]), 5))
    print("gaps in ms            n      mean       p50       p95       p99     p99.9        max  >100 >250")
    for label, numbers in data.items():
        if not numbers:
            continue
        size, *values, _ = report_series.summary(numbers)
        print(f"{label:15} {size:7d}", "".join(f"{n:10.4f}" for n in values),
              *(f"{sum(v > ms * 1_000_000 for v in numbers):4d}" for ms in (100, 250)))
    if not (folder / ".collector.json").is_file():
        print("No sealed collector logs. Omitting GC estimates.")
        return
    choice = json.loads((folder / ".collector.json").read_text("utf8"))["collector"]
    sealed(folder, choice)
    gc = report_peaks.pauses((folder / "gc-lab.log").read_text("utf8"))
    inside, between, unknown, longest = analyze(pace, indices, gc)
    print("Approximate GC overlap in ms, inside", round(inside, 3), "between", round(between, 3),
          "uncalibrated intervals", unknown)
    print("previous_tick kind gap_ms body_ms other_ms gc_in_ms gc_between_ms")
    for gap, t, body, pause in longest[:top]:
        work = pace.work[t]
        print(t + 1, "ordinary" if (t + 1) % pace.period else "save",
              *(f"{n / 1e6:.3f}" for n in (gap, work, gap - work)),
              *("unknown" if x is None else f"{x:.3f}" for x in (body, pause)))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--until", type=int)
    cli.add_argument("--top", type=int, default=5)
    options = cli.parse_args()
    if not 0 <= options.top <= 100:
        cli.error("--top must be 0..100")
    for lab in options.labs:
        report(lab, options.skip, options.until, options.top)
