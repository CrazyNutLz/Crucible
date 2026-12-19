"""Show individual save windows, separating ordinary outliers from periodic saves."""
import argparse
import math
from pathlib import Path
import re


def check(ok, message):
    if not ok:
        raise ValueError(message)


def validate(r):
    ticks, ordinary = int(r["ticks"]), int(r["ordinary"])
    check(ticks == ordinary + 1 and int(r["saves"]) == 1 and ordinary > 0, "expected one save per window")
    avg, peak, normal, median, p95, p99, save = (float(r[k]) for k in (
        "meanMs", "peakMs", "ordinaryMs", "medianMs", "p95Ms", "p99Ms", "saveTickMs"))
    check(all(math.isfinite(v) and v >= 0 for v in (avg, peak, normal, median, p95, p99, save)), "invalid duration")
    check(median <= p95 <= p99 <= peak and max(avg, normal, save) <= peak, "inconsistent percentiles")
    check(abs((normal * ordinary + save) / ticks - avg) < .00011, "inconsistent means")
    detail = ("over50", "over100", "over1000", "ordinaryPeakMs", "excessMs")
    if all(k not in r for k in detail):
        return False
    check(all(k in r for k in detail), "incomplete ordinary outlier fields")
    slow, high, seconds = (int(r[k]) for k in detail[:3])
    p, extra = (float(r[k]) for k in detail[3:])
    check(ordinary >= slow >= high >= seconds >= 0, "invalid outlier counts")
    check(max(normal, p99) <= p and max(p, save) == peak, "peak inconsistent with save or ordinary ticks")
    for threshold, count in ((50, slow), (100, high), (1000, seconds)):
        # Printed values have four decimal places, including exact boundaries.
        check(p >= threshold if count else p <= threshold, "outlier count does not explain peak")
    check(0 <= extra <= (normal + .000051) * ordinary - 50 * slow + .000051
          and extra + .00011 >= max(p - 50, high * 50 + seconds * 900)
          and (slow > 0 or extra == 0), "invalid excess time")
    return True


def windows(text):
    sample = text.split("CONSOLE: Forcing save")[0]
    rounds = list(re.finditer(r"NutProbe round=(\d+) events=\d+ unique=\d+", sample))
    check(rounds and [int(r[1]) for r in rounds] == list(range(1, len(rounds) + 1)), "incomplete checkpoints")
    mode = None
    rows = []
    start = 0
    for end in rounds:
        lines = sample[start:end.end()].splitlines()
        start = end.end()
        def find(prefix):
            matches = [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in lines if prefix in line]
            check(len(matches) == 1, "expected one " + prefix + " per checkpoint")
            return matches[0]
        r = find("[NutTick] ticks=")
        save = find("[NutSave] merged=true")
        check(save["complete"] == "true", "incomplete save")
        active = validate(r)
        check(mode is None or mode == active, "mixed reporting formats")
        mode = active
        rows.append((int(end[1]), r, save))
    return rows, mode


def report(folder, skip=0):
    check((folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes()
          and folder.name.startswith("nut-pack-"), "expected a completed pack lab")
    rows, mode = windows((folder / "console.txt").read_text("utf8", errors="replace"))
    check(0 <= skip < len(rows), "invalid windows to skip")
    print(folder.name, "ms per tick, independent save windows")
    print("window ticks    mean   normal   median     p99     peak  saveTick  worldPass       fml"
          + ("   normalPeak >50 >100 >1000 excessMs" if mode else "  ordinary peak not collected"))
    for number, tick, save in rows[skip:]:
        data = [tick[k] for k in ("meanMs", "ordinaryMs", "medianMs", "p99Ms", "peakMs", "saveTickMs")]
        print(f"{number:6d} {int(tick['ticks']):5d}" + "".join(f" {float(v):8.3f}" for v in data)
              + f" {float(save['worldPassMs']):9.3f} {float(save['fmlMs']):9.3f}"
              + (f" {float(tick['ordinaryPeakMs']):11.3f} {int(tick['over50']):3d} {int(tick['over100']):4d}"
                 f" {int(tick['over1000']):5d} {float(tick['excessMs']):8.2f}" if mode else ""))
    if mode:
        print("Totals exclude scheduled saves", {key: sum(int(t[key]) for _, t, _ in rows[skip:])
              for key in ("ordinary", "over50", "over100", "over1000")})


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--skip", default=0, type=int)
    args = cli.parse_args()
    for path in args.labs:
        report(path, args.skip)
