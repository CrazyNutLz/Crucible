"""Locate GC log pauses near save ticks in a stopped, instrumented pack lab."""
import argparse
from datetime import datetime
import math
from pathlib import Path
import re
from statistics import median

from report_cadence import check, windows


def parse_gc(text):
    pauses = []
    previous = None
    header = re.match(r"^\[([^]]+)]\[([\d.]+)s]\[info\s*]\[gc\s*] Using G1\b", text)
    check(header, "expected the start of the G1 log")
    initial = datetime.fromisoformat(header[1])
    check(initial.tzinfo, "GC timestamp has no timezone")
    start = round((initial.timestamp() - float(header[2])) * 1000)
    for line in text.splitlines():
        if " Pause " not in line:
            continue
        match = re.match(r"^\[([^]]+)]\[([\d.]+)s]\[info\s*]\[gc\s*].*? Pause (\w+).*? ([\d.]+)ms\s*$", line)
        check(match, "expected the isolated JVM's time, uptime and GC decorators")
        stamp = datetime.fromisoformat(match[1])
        end = round(stamp.timestamp() * 1000)
        duration = float(match[4])
        check(stamp.tzinfo == initial.tzinfo and abs(end - start - float(match[2]) * 1000) <= 1000,
              "GC clock drift beyond the extra second")
        check(stamp.tzinfo and math.isfinite(duration) and duration >= 0, "missing offset or invalid pause")
        if previous is not None:
            check(end >= previous, "reversed GC clock")
        previous = end
        pauses.append((end - duration, end, duration, match[3]))
    check(pauses, "no GC timestamps, cannot match the log clock")
    return pauses, initial.tzinfo, start


def buckets(lines, tz):
    # The final probe includes both the console time and a millisecond Unix time.
    # Resolve the date (including crossing midnight) relative to this pair.
    anchors = [line for line in lines if "NutProbe checkpoint ms=" in line]
    check(len(anchors) == 1, "expected one final checkpoint")
    mark = int(re.search(r"NutProbe checkpoint ms=(\d+)", anchors[0])[1])
    ref = datetime.fromtimestamp(mark / 1000, tz=tz)
    check(anchors[0].startswith(ref.strftime("[%H:%M:%S]")), "console and GC clock offsets differ")
    points = []
    kinds = ("NutProbe gc point=ready ", "[NutTick] ticks=", "NutProbe gc point=drained ")
    for line in lines:
        for index, key in enumerate(kinds):
            if key not in line:
                continue
            h, m, s = map(int, re.match(r"^\[(\d\d):(\d\d):(\d\d)]", line).groups())
            bucket = round(ref.replace(hour=h, minute=m, second=s, microsecond=0).timestamp() * 1000)
            if bucket - mark > 43200000:
                bucket -= 86400000
            if mark - bucket > 43200000:
                bucket += 86400000
            check(not points or points[-1][1] <= bucket, "reversed console clock")
            points.append((index, bucket))
            if index == 2:
                return points, mark
    raise ValueError("no drained checkpoint")


def nearby(pauses, second, save):
    # Check every possible save end in the logged second, plus one whole
    # second on either side. GC timestamps also have millisecond resolution.
    return [p for p in pauses if p[1] >= second - save - 1001 and p[0] <= second + 2001]


def report(folder, skip=0):
    check(folder.name.startswith("nut-pack-") and (folder / ".passed").read_bytes()
          == (folder / ".isolated").read_bytes(), "expected a stopped pack lab")
    console = (folder / "console.txt").read_text("utf8", errors="replace").split("CONSOLE: Forcing save")[0]
    rows, _ = windows(console)
    check(not any(folder.glob("gc-lab.log.*")), "rotated GC log")
    pauses, tz, start = parse_gc((folder / "gc-lab.log").read_text("utf8"))
    times, checkpoint = buckets(console.splitlines(), tz)
    check([k for k, _ in times] == [0] + [1] * len(rows) + [2], "incomplete window clock")
    check(0 <= skip < len(rows), "invalid windows to skip")
    check(0 <= times[0][1] + 1000 - start <= 601000, "log start does not match this lab")
    # The final probe precedes the explicit drain. Drop pauses which could
    # only come from shutdown, even if they fell in the same logged second.
    pauses = [p for p in pauses if p[0] <= checkpoint + 1 and p[1] >= times[0][1] - 1]
    clean = []
    print(folder.name, "save end second with one extra second on each side, proximity only")
    for (i, tick, save), (_, second) in zip(rows[skip:], times[skip + 1:-1]):
        total, fml = float(tick["saveTickMs"]), float(save["fmlMs"])
        possible = nearby(pauses, second, total)
        if not possible:
            clean.append((total, fml))
        print(f"window {i} save {total:.2f} ms FML {fml:.2f} ms",
              ", ".join(f"{p[3]} {p[2]:.3f} ms" for p in possible) or "no nearby logged pause")
    if clean:
        print("No nearby pause", len(clean), "of", len(rows) - skip, "median save and FML ms",
              *(round(median(x), 2) for x in zip(*clean)))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--skip", default=0, type=int)
    args = cli.parse_args()
    for path in args.labs:
        report(path, args.skip)
