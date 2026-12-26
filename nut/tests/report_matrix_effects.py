"""Pool actual tick samples and compute marginal load costs from completed, equal-length arms."""
import argparse
from collections import defaultdict
import statistics as stats
from pathlib import Path

from report_cadence import check
from report_matrix import PERIOD, SIZES, compare, stages, summary, trace, write


def costs(label, data):
    """Signed increments. Distinguish measured pairs from estimates per bundle of components."""
    rows = {r["stage"]: r for r in data}
    check(list(rows) == stages() and len(data) == len(rows), "requires one full matrix")
    out = []

    def contrast(case, target, references, unit, added):
        check(added > 0, "zero denominator")
        current = rows[target]
        delta = dict(label=label, case=case, target=target, reference="+".join(references),
                     added=added, unit=unit)
        for key in ("meanMs", "ordinaryMeanMs", "ordinaryP50Ms", "privateWorldMs", "saveMeanMs", "normalKiB"):
            value = current[key] - stats.fmean(rows[r][key] for r in references)
            delta[key] = value
            delta[key + "PerUnit"] = value / added
        out.append(delta)

    for n in SIZES:
        idle = "fixedIdle.32" if n == 32 else "scaledIdle." + str(n)
        run = "fixedRun.32" if n == 32 else "scaledRun." + str(n)
        empty, anchor = "empty." + str(n), "anchor." + str(n)
        contrast("empty", empty, ["empty.0"], "dimension", n)
        contrast("anchor", anchor, [empty], "anchor+9chunks", n)
        contrast("idle", idle, [anchor], "line", n * 8)
        contrast("production", run, [idle], "line", n * 8)
        if n > 32:
            for kind in ("Idle", "Run"):
                contrast("fixed" + kind, "fixed" + kind + "." + str(n), ["fixed" + kind + ".32"],
                         "extraEmptyDimension", n - 32)
                contrast("scaled" + kind, "scaled" + kind + "." + str(n), ["fixed" + kind + "." + str(n)],
                         "extraAnchor+9chunks+8lines", n - 32)
    contrast("dense", "dense.256", ["settled.256", "cold.256"], "extraAnchor+9chunks", 35)
    contrast("returnToSparse", "cold.256", ["settled.256"], "transition", 1)
    return out


def aggregate(label, raw, windows):
    # Never take the mean of subgroup percentiles. Treat buildup and release
    # separately. Keep the complete run for the cost actually paid by the JVM.
    records = []
    check(len(raw) == len(windows) and all(len(v) == PERIOD for v in raw), "unaligned windows")
    buckets = defaultdict(list)
    for ticks, frame in zip(raw, windows):
        stage = frame["stage"]
        for key in ("all", "setup" if stage == "setup" else "steady"):
            buckets[key].append(ticks)
        if stage != "setup":
            buckets[stage.split(".")[0]].append(ticks)
    for key, frames in buckets.items():
        ticks = [ns for frame in frames for ns in frame]
        saves = [frame[-1] for frame in frames]
        ordinary = [ns for frame in frames for ns in frame[:-1]]
        row = dict(label=label, scope=key, **summary(ticks))
        for prefix, group in (("save", saves), ("ordinary", ordinary)):
            row.update({prefix + k[0].upper() + k[1:]: v for k, v in summary(group).items()})
        records.append(row)
    return records


def matched_scopes():
    """Separate fixed and scaling loads. The 32-world origin belongs to both curves."""
    common = [s for s in stages() if s not in ("early.256", "cold.256")]
    result = {"common25": common}
    for case in ("empty", "anchor", "fixedIdle", "fixedRun", "scaledIdle", "scaledRun"):
        result[case] = [s for s in common if s.startswith(case + ".")]
        if case.startswith("scaled"):
            result[case].insert(0, case.replace("scaled", "fixed") + ".32")
    return result


def matched(label, raw, windows, stages_in):
    """Recompute quantiles across the paired cohort. No averaging of percentiles."""
    check(len(windows) == len(raw) and all(len(t) == PERIOD for t in raw), "incomplete windows")
    group = {r["stage"]: r for r in stages_in}
    check(len(group) == len(stages_in), "duplicate stage")
    result = []
    for scope, names in matched_scopes().items():
        take = [(row["stage"], ts) for row, ts in zip(windows, raw) if row["stage"] in names]
        check([name for name, _ in take] == [name for name in names for _ in range(2)], "unmatched windows")
        check(all(name in group for name in names), "missing meters")
        rows = [group[name] for name in names]
        for k, r in enumerate(rows):
            ticks = list(take[k * 2][1]) + list(take[k * 2 + 1][1])
            check(len(ticks) == r["count"] and r["over50"] == sum(t > 50_000_000 for t in ticks)
                  and abs(r["meanMs"] - stats.fmean(ticks) / 1e6) < 1e-8, "stage and clock disagree")
        ts = [v for _, v in take]
        full = summary([t for seq in ts for t in seq])
        for prefix, samples in [("save", [x[-1] for x in ts]), ("ordinary", [t for x in ts for t in x[:-1]])]:
            full.update({prefix + key[0].upper() + key[1:]: value for key, value in summary(samples).items()})
        full["tps"] = stats.harmonic_mean(r["tps"] for r in rows)
        for key in ("normalKiB", "kibPerTick", "saveMiB", "mainCpuMs", "processCpuMs", "privateWorldMs",
                    "rssMiB", "privateMiB"):
            full[key] = stats.fmean(r[key] for r in rows)
        full["processCores"] = full["processCpuMs"] * full["tps"] / 1000
        for key in ("gcCount", "gcMs"):
            full[key] = sum(r[key] for r in rows)
        for key in ("heapPeakMiB", "rssPeakMiB", "handles"):
            full[key] = max(r[key] for r in rows)
        result.append(dict(label=label, scope=scope, **full))
    return result


def preceding_gap(label, raw, pace, windows):
    # Only descriptive. The preceding interval is itself affected by load.
    # Never filter the primary results based on the current or preceding tick.
    groups = defaultdict(list)
    for i, frame in enumerate(windows):
        if frame["stage"] == "setup":
            continue
        for j in range(1, PERIOD - 1):
            idx = i * PERIOD + j
            gap = pace.starts[idx] - pace.starts[idx - 1]
            band = ("under48" if gap < 48_000_000 else "48to52" if gap < 52_000_000 else
                    "59to64" if 59_000_000 <= gap < 64_000_000 else "other")
            groups[frame["stage"], band].append(raw[i][j])
    return [dict(label=label, stage=s, precedingMs=g, **summary(t)) for (s, g), t in groups.items()]


def report(folder, labels, dest, variable="sparseChunks"):
    rows, windows, differences = compare(folder, labels, variable)
    pooled, costs_out, intervals = [], [], []
    for label in labels:
        series = (folder / (label + ".log")).read_text("utf8", errors="replace").split("NutMatrix COMPLETE")[0]
        raw, _, pace = trace(series)
        frames = [r for r in windows if r["label"] == label]
        costs_out.extend(costs(label, [r for r in rows if r["label"] == label]))
        pooled.extend(aggregate(label, raw, frames))
        intervals.extend(preceding_gap(label, raw, pace, frames))
    dest.mkdir(parents=True, exist_ok=True)
    for key, values in (("stages", rows), ("windows", windows), ("comparisons", differences),
                        ("pooled", pooled), ("costs", costs_out), ("preceding", intervals)):
        if values:
            write(dest / (key + ".csv"), values)
    print("PASS", len(rows), "stages", len(windows), "windows", len(differences), "paired stages")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("labels", nargs="+")
    parser.add_argument("--variable", choices=("sparseChunks", "rangeChecks"), default="sparseChunks")
    a = parser.parse_args()
    report(a.folder, a.labels, a.output, a.variable)
