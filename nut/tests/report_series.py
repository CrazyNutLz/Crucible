"""Reconstruct exact tick percentiles from an opt-in ordered pack lab trace."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import struct
import zlib

from report_cadence import check, windows


FIELDS = r" window=(\d+) offset=(\d+) crc32=(\d+) ns=([A-Za-z0-9+/=]+)"


def quantile(ordered, permille):
    return ordered[(len(ordered) * permille - 1) // 1000]


def validate_tick(raw, row):
    ns = struct.unpack(">" + str(len(raw) // 8) + "q", raw)
    check(ns[-1] < 0 and min(ns[:-1]) >= 0, "expected only a final autosave")
    save = ~ns[-1]
    normal = sorted(ns[:-1])
    check(len(normal) == int(row["ordinary"]) and len(ns) == int(row["ticks"]), "window size mismatch")
    measured = dict(meanMs=(sum(normal) + save) / len(ns), peakMs=max(save, normal[-1]),
                    ordinaryMs=sum(normal) / len(normal), saveTickMs=save, ordinaryPeakMs=normal[-1],
                    medianMs=quantile(normal, 500), p95Ms=quantile(normal, 950), p99Ms=quantile(normal, 990),
                    excessMs=sum(max(0, v - 50_000_000) for v in normal))
    for key, nanos in measured.items():
        check(abs(float(row[key]) * 1e6 - nanos) < 50.01, "mismatched " + key)
    for ms in (50, 100, 1000):
        check(sum(v > ms * 1_000_000 for v in normal) == int(row[f"over{ms}"]), "outlier count discrepancy")
    return ns[:-1] + (save,)


def frames(text, period, rounds, name):
    check(100 <= period <= 12000 and rounds > 0, "invalid dimensions")
    text = text.split("CONSOLE: Forcing save")[0]
    label = "[" + name + "]"
    pattern = re.compile(re.escape(label) + FIELDS)
    series, buf, digest = [], bytearray(), None
    for line in text.splitlines():
        if label not in line:
            continue
        m = pattern.fullmatch(line[line.rindex(label):].rstrip())
        check(m is not None, "malformed tick series")
        window, offset, crc = map(int, m.groups()[:3])
        check(window == len(series) + 1 <= rounds and offset * 8 == len(buf), "out of order series")
        check(digest is None or crc == digest, "inconsistent series checksum")
        digest = crc
        data = base64.b64decode(m[4], validate=True)
        check(len(data) == min(period - offset, 128) * 8, "wrong sample count")
        buf.extend(data)
        if len(buf) == 8 * period:
            check(zlib.crc32(buf) == digest, "bad series checksum")
            series.append(bytes(buf))
            buf.clear()
            digest = None
    check(not buf and len(series) == rounds, "truncated tick series")
    return series


def verify(text, period, rounds):
    rows, detail = windows(text)
    check(detail and len(rows) == rounds, "incomplete checkpoint sequence")
    raw = frames(text, period, rounds, "NutSeries")
    return [validate_tick(data, row[1]) for data, row in zip(raw, rows)]


def check_trial(series, rows, seed):
    from report_trial import arm
    check(len(series) == len(rows) and seed != 0, "missing trial windows")
    for number, (window, row) in enumerate(zip(series, rows)):
        branches = [[], []]
        for offset, ns in enumerate(window[:-1]):
            branches[arm(number * len(window) + offset, seed)].append(ns)
        for letter, times in zip("ab", branches):
            times.sort()
            check(len(times) == int(row[letter + "Count"]) > 0, "inconsistent trial count")
            actual = dict(Ns=sum(times), MedianNs=quantile(times, 500), P95Ns=quantile(times, 950),
                          P99Ns=quantile(times, 990), MaxNs=times[-1])
            for key, value in actual.items():
                check(value == int(row[letter + key]), "trial mismatch " + letter + key)


def read(folder):
    check(folder.name.startswith("nut-pack-") and
          (folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes(), "unfinished lab")
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    jar, = folder.glob("Crucible-*-server.jar")
    check(jar.resolve() == folder.resolve() / jar.name and
          hashlib.sha256(jar.read_bytes()).hexdigest() == record["jar"], "untested core")
    flags = record["flags"]

    def option(key):
        value, = [s.split("=", 1)[1] for s in flags if s.startswith("-Dnut." + key + "=")]
        return value

    check(option("lab.tickSeries") == "true", "tick series not enabled")
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    series = verify(text, int(option("tickReport")), int(option("lab.rounds")))
    if any(s.startswith("-Dnut.lab.trial=") for s in flags):
        from report_trial import read_trial
        _, rows = read_trial(folder, 0)
        check_trial(series, rows, int(option("lab.trialSeed")))
    return series


def summary(samples):
    ordered = sorted(samples)
    check(ordered, "missing durations")
    return (len(ordered), sum(ordered) / len(ordered) / 1e6,
            *(quantile(ordered, p) / 1e6 for p in (500, 950, 990, 999)),
            ordered[-1] / 1e6, sum(v > 50_000_000 for v in ordered))


def partition(series, skip=0, until=None):
    if until is None:
        until = len(series)
    check(0 <= skip < until <= len(series), "invalid range of windows")
    rows = series[skip:until]
    ordinary = [n for row in rows for n in row[:-1]]
    saves = [row[-1] for row in rows]
    first = [row[0] for i, row in enumerate(rows, skip) if i > 0]
    other = [n for i, row in enumerate(rows, skip) for n in row[int(i > 0):-1]]
    return {"ordinary": ordinary, "after_save": first, "other_ordinary": other,
            "saves": saves, "all": [v for row in rows for v in row]}


def report(folder, skip, until):
    series = read(folder)
    print(folder.name, "windows", skip + 1, "through", until if until is not None else len(series))
    print("ms per tick           n      mean       p50       p95       p99     p99.9        max  >50")
    for label, numbers in partition(series, skip, until).items():
        if numbers:
            size, *values, over = summary(numbers)
            print(f"{label:15} {size:7d}", "".join(f"{n:10.4f}" for n in values), f"{over:4d}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--until", type=int, help="last included window")
    args = cli.parse_args()
    for path in args.labs:
        report(path, args.skip, args.until)
