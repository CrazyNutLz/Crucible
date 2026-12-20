"""Measure ordinary MSPT by tick count within each independent matched process."""
import argparse
import hashlib
from pathlib import Path
from statistics import median
from zipfile import ZipFile

from compare_series import measure, require
from report_cadence import validate, windows


def daily(rows):
    require(rows and all(validate(r) for r in rows), "need full ordinary tick reports")
    ticks = sum(int(r["ticks"]) for r in rows)
    normal = sum(int(r["ordinary"]) for r in rows)
    summary = {
        "ordinaryMs": sum(int(r["ordinary"]) * float(r["ordinaryMs"]) for r in rows) / normal,
        "inclSavesMs": sum(int(r["ticks"]) * float(r["meanMs"]) for r in rows) / ticks,
        "worstNormalMs": max(float(r["ordinaryPeakMs"]) for r in rows),
        "worstSaveMs": max(float(r["saveTickMs"]) for r in rows),
        "over50": sum(int(r["over50"]) for r in rows),
        "excessMs": sum(float(r["excessMs"]) for r in rows),
    }
    # Quantiles of individual ticks cannot be recovered from per-window quantiles.
    for field in ("medianMs", "p95Ms", "p99Ms", "saveTickMs"):
        summary["window_" + field] = median(float(r[field]) for r in rows)
    return (ticks, normal), summary


def probe_entries(jar):
    """Compare probe contents, independent of ZIP dates and enumeration order."""
    with ZipFile(jar) as plugin:
        names = plugin.namelist()
        require(len(names) == len(set(names)) and {"plugin.yml", "nut/test/InventoryProbe.class"} <= set(names),
                "incomplete or ambiguous lab probe")
        return tuple(sorted((name, hashlib.sha256(plugin.read(name)).digest()) for name in names))


def interval(records, skip, until):
    stop = len(records) if until is None else until
    require(0 <= skip < stop <= len(records), "invalid last window or warmup")
    return [row for _, row, _ in records[skip:stop]]


def collect(folder, skip, until=None):
    records, detailed = windows((folder / "console.txt").read_text("utf8", errors="replace"))
    require(detailed and len(records) >= 2 and 0 <= skip < len(records), "missing ordinary tick counts")
    # The final window has a drain instead of an idle poll. A last-window
    # timing still needs the preceding writer observation to be uncensored.
    key, variant, other = measure(folder, min(skip, len(records) - 2))
    require(not any(s.startswith(("-Dnut.profileTicks=", "-Dnut.workerTimings=true",
                                  "-Dnut.regionTimings=true")) for s in key[2]),
            "exclude detailed diagnostic runs")
    shape = tuple((int(t["ticks"]), int(t["ordinary"]), int(s["worlds"])) for _, t, s in records)
    spans, sample = daily(interval(records, skip, until))
    probe = probe_entries(folder / "plugins/InventoryProbe.jar")
    sample["firstSaveMs"] = float(records[0][1]["saveTickMs"])
    for name in ("mainMiB", "fileMiB", "gcCount", "gcMs", "drainMs"):
        sample[name] = other[name]
    return (key, shape, spans, probe), variant, sample


def compare(left, right, skip, until=None):
    require(left and len(left) == len(right), "supply matched pairs in the same pair order")
    require(len({p.resolve() for p in left + right}) == len(left + right), "repeated sample directory")
    groups = [[collect(p, skip, until) for p in paths] for paths in (left, right)]
    key = groups[0][0][0]
    for group in groups:
        require(all(item[0][3] == key[3] for item in group), "different lab probe contents")
        require(all(item[0] == key for item in group), "mismatched seed, settings, counts or production")
        require(all(item[1] == group[0][1] for item in group), "mixed builds or settings in a group")
    print("Pairs", len(left), "windows", skip + 1, "through", until or len(key[1]), "ticks per measured process", key[2][0],
          "ordinary", key[2][1])
    print("Per-run ordinary and inclusive means are tick weighted. window_ rows are medians of window results.")
    print("Allocation, GC, firstSave and drain cover the full run. Worst times use maxima. Others use run medians.")
    for name in groups[0][0][2]:
        raw = [[entry[2][name] for entry in group] for group in groups]
        agg = max if name.startswith("worst") else median
        old, new = map(agg, raw)
        change = f"{(new / old - 1) * 100:+.2f}%" if old else "n/a"
        data = " / ".join(",".join(f"{n:.4f}" for n in values) for values in raw)
        print(f"{name:20} {old:10.4f} {new:10.4f} {change:>10}   {data}")
        if name == "ordinaryMs":
            print("Paired ordinary deltas in ms (candidate minus control)",
                  [round(b - a, 5) for a, b in zip(*raw)])


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--control", nargs="+", required=True, type=Path)
    cli.add_argument("--candidate", nargs="+", required=True, type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--until", type=int, help="last included window for tick timings. Full workload must match")
    args = cli.parse_args()
    compare(args.control, args.candidate, args.skip, args.until)
