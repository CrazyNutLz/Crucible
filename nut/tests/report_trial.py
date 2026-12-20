"""Validate and summarize a diagnostic trial. Not a fixed-core speed comparison."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from statistics import median

from report_cadence import check, windows


def arm(index, seed):
    pos = index % 80
    x = ((index // 80 * 40 + pos % 40) ^ (abs(seed) * 0x9e3779b9)) & 0xffffffff
    x = ((x ^ (x >> 16)) * 0x7feb352d) & 0xffffffff
    x = ((x ^ (x >> 15)) * 0x846ca68b) & 0xffffffff
    return (x >= 0x80000000) ^ (pos >= 40) ^ (seed < 0)


def verify(text, feature, seed, period, rounds, allocations=False):
    rows, _ = windows(text)
    sample = text.split("CONSOLE: Forcing save")[0]
    trials = [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in sample.splitlines()
              if "[NutTrial] feature=" in line]
    check(len(rows) == len(trials) == rounds and period >= 100, "incomplete trial")
    for (number, tick, save), trial in zip(rows, trials):
        check(trial["feature"] == feature and int(trial["seed"]) == seed
              and int(trial["window"]) == number and int(tick["ticks"]) == period
              and int(trial["lastTick"]) == number * period, "trial window changed")
        # Each synthetic lab schedules precisely one save, at the end of the window.
        count = sum(arm(i, seed) for i in range((number - 1) * period, number * period - 1))
        total = 0
        for key, n in (("a", period - 1 - count), ("b", count)):
            amount, nanos, mid, p95, p99, peak = [int(trial[key + field]) for field in
                    ("Count", "Ns", "MedianNs", "P95Ns", "P99Ns", "MaxNs")]
            check(amount == n and n > 0 and 0 <= mid <= p95 <= p99 <= peak <= nanos <= peak * n,
                  "inconsistent assignment or time")
            fields = [key + f for f in ("Bytes", "MedianBytes", "P95Bytes", "MaxBytes")]
            check([k in trial for k in fields] == [allocations] * 4, "allocation accounting mismatch")
            if allocations:
                size, typical, upper, maximum = [int(trial[f]) for f in fields]
                m, p = (n - 1) // 2, (n * 95 - 1) // 100
                low = typical * (p - m) + upper * (n - 1 - p) + maximum
                high = typical * (1 + m) + upper * (p - m) + maximum * (n - 1 - p)
                check(0 <= typical <= upper <= maximum and low <= size <= high,
                      "inconsistent allocation sum or percentile")
            total += nanos
        check(abs(total / (period - 1) / 1e6 - float(tick["ordinaryMs"])) < .000051,
              "trial times disagree with ordinary ticks")
        peak = max(int(trial[k + "MaxNs"]) for k in ("a", "b"))
        check(abs(peak / 1e6 - float(tick["ordinaryPeakMs"])) < .000051, "trial peak mismatch")
    print("verified trial", feature, "seed", seed, "windows", rounds)
    return trials


def read_trial(folder, skip):
    check((folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes(), "unfinished lab")
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    jar, = folder.glob("Crucible-*-server.jar")
    check(hashlib.sha256(jar.read_bytes()).hexdigest() == record["jar"], "untested core")
    def option(key):
        value, = [s.split("=", 1)[1] for s in record["flags"] if s.startswith("-Dnut." + key + "=")]
        return value
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    results = verify(text, option("lab.trial"), int(option("lab.trialSeed")),
                     int(option("tickReport")), int(option("lab.rounds")),
                     "-Dnut.lab.trialAllocations=true" in record["flags"])
    check(0 <= skip < len(results), "no samples after warmup")
    return record, results[skip:]


def report(folder, skip):
    _, rows = read_trial(folder, skip)
    print("Ordinary ticks only, A = baseline, B = selected option. Window mean MSPT:")
    for row in rows:
        a, b = [int(row[k + "Ns"]) / int(row[k + "Count"]) / 1e6 for k in ("a", "b")]
        print(f"  {int(row['window']):3d} A {a:.4f} B {b:.4f} delta {b - a:+.4f}")
    for k in ("a", "b"):
        count = sum(int(r[k + "Count"]) for r in rows)
        mean = sum(int(r[k + "Ns"]) for r in rows) / count / 1e6
        quantiles = [median(int(r[k + metric]) for r in rows) / 1e6
                     for metric in ("MedianNs", "P95Ns", "P99Ns")]
        peak = max(int(r[k + "MaxNs"]) for r in rows) / 1e6
        print(k.upper(), "n", count, "mean", round(mean, 5), "window p50/95/99 medians",
              [round(q, 4) for q in quantiles], "peak", round(peak, 4))
        if k + "Bytes" in rows[0]:
            mean_bytes = sum(int(r[k + "Bytes"]) for r in rows) / count
            sizes = [median(int(r[k + name + "Bytes"]) for r in rows) for name in ("Median", "P95")]
            print(k.upper(), "main thread bytes/tick", round(mean_bytes, 1),
                  "window p50/95 medians", sizes, "max", max(int(r[k + "MaxBytes"]) for r in rows))


def diagnostic(folder, skip):
    from compare_lab import read
    from report_daily import probe_entries

    record, rows = read_trial(folder, skip)
    flags = record.pop("flags")
    feature = rows[0]["feature"]
    check(record.get("base") and record.get("metrics") == 2, "need a common stopped seed and current counters")
    check("recording" not in record and not (folder / ".recorded").exists() and not any(folder.glob("*.jfr")),
          "exclude JFR diagnostics")
    check("-Dnut.lab.cpuReport=true" in flags and "-Dnut.lab.watchIO=true" in flags
          and not any(f.startswith(("-Dnut.profileTicks=", "-Dnut.regionTimings=true",
                                   "-Dnut.workerTimings=true")) for f in flags),
          "unexpected instrumentation")
    check("-Dnut." + feature + "=true" not in flags, "trial feature cannot be fixed on")
    remaining = [s for s in flags if not s.startswith(("-Dnut.lab.trial=", "-Dnut.lab.trialSeed="))]
    workload, _ = read(folder, skip, quiet=True)
    probe = probe_entries(folder / "plugins/InventoryProbe.jar")
    return (workload, record, remaining, probe), rows


def combine(runs):
    check(len(runs) in (2, 3), "supply two complementary runs and optionally one control")
    key, a = runs[0]
    _, b = runs[1]
    check(all(other == key for other, _ in runs), "different workload, core, JVM, parameters or probe")
    check(a and all(len(r) == len(a) for _, r in runs), "mismatched windows")
    seed = int(a[0]["seed"])
    feature = a[0]["feature"]
    check(0 < abs(seed) <= 2147483647 and feature != "control" and b[0]["feature"] == feature
          and int(b[0]["seed"]) == -seed, "need opposing seeds for the same feature")
    if len(runs) == 3:
        reference = runs[2][1][0]
        check(reference["feature"] == "control" and abs(int(reference["seed"])) == abs(seed),
              "control assignment does not match")
    for x, y in zip(a, b):
        check(x["window"] == y["window"] and x["lastTick"] == y["lastTick"]
              and x["aCount"] == y["bCount"] and x["bCount"] == y["aCount"], "unbalanced trial window")
    return [a, b]


def effects(series, metric):
    scale = 1e6 if metric == "Ns" else 1
    counts, totals, deltas = [0, 0], [0, 0], []
    for group in zip(*series):
        means = []
        for i, side in enumerate("ab"):
            n = sum(int(r[side + "Count"]) for r in group)
            value = sum(int(r[side + metric]) for r in group)
            totals[i] += value
            counts[i] += n
            means.append(value / n / scale)
        deltas.append(means[1] - means[0])
    a, b = [v / n / scale for v, n in zip(totals, counts)]
    return counts, a, b, deltas


def paired(folders, skip):
    check(len({folder.resolve() for folder in folders}) == len(folders), "duplicate trial folder")
    runs = [diagnostic(folder, skip) for folder in folders]
    pair = combine(runs)
    print("Ordinary ticks only. A original, B selected. Negative difference favors B.")
    print("Window differences pair opposite assignments. These are diagnostics, not fixed-option results.")
    series = [("first", [pair[0]]), ("reverse", [pair[1]]), ("paired", pair)]
    if len(runs) == 3:
        series.append(("control", [runs[2][1]]))
    metrics = ["Ns", "Bytes"] if "aBytes" in pair[0][0] else ["Ns"]
    for metric in metrics:
        print("MSPT" if metric == "Ns" else "Main thread bytes/ordinary tick")
        for label, rows in series:
            n, a, b, delta = effects(rows, metric)
            change = f"{(b / a - 1) * 100:+.2f}%" if a else "n/a"
            print(f"{label} n={n[0]}/{n[1]} A={a:.5f} B={b:.5f} delta={b - a:+.5f} {change}"
                  f" median_window_delta={median(delta):+.5f} lower={sum(d < 0 for d in delta)}/{len(delta)}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--paired", action="store_true", help="two opposite seeds, optionally followed by control")
    args = cli.parse_args()
    if args.paired:
        paired(args.labs, args.skip)
    else:
        for path in args.labs:
            report(path, args.skip)
