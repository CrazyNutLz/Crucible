"""Reproduce the main 1.4 batch-2 contrasts from the local aggregate archive.

Usage: python -B -X utf8 nut/tests/matrix_compare.py metrics.zip
Only reads the named aggregate CSVs and test evidence. No raw traces required.
"""
import argparse
import csv
import io
import json
import math
from statistics import fmean
from zipfile import ZipFile

from report_cadence import check
from report_matrix import stages
from report_matrix_effects import matched_scopes

ARMS = {"A": "matA2", "A′": "matA3", "B": "matB2", "C": "matC2", "S": "matS2", "R": "matR2"}
PAIRS = (("A", "B"), ("A", "C"), ("A", "S"), ("A", "R"),
         ("A′", "B"), ("A′", "C"), ("A′", "S"), ("A′", "R"),
         ("B", "C"), ("S", "R"), ("B", "S"), ("C", "R"))
BANDS = ("48to52", "59to64")
SCOPES = matched_scopes()


def index(records, dims):
    data = {}
    for row in records:
        key = tuple(row[d] for d in dims)
        check(key not in data, "duplicate summary")
        data[key] = row
    return data


def supported(arms, by_gap, stages_in):
    """Use a common set of entire stages, not a different subset per comparison."""
    result = {}
    for stage in stages_in:
        ready = [band for band in BANDS if all(
            int(by_gap.get((ARMS[k], stage, band), {}).get("count", 0)) >= 400 for k in arms)]
        check(len(ready) <= 1, "more than 796 eligible observations in an 800-tick stage")
        if ready:
            result[stage] = ready[0]
    return result


def delta(a, b):
    check(a > 0 and b > 0 and math.isfinite(a) and math.isfinite(b), "invalid timing")
    return a - b, (a - b) * 100 / a


def contrasts(data, pairs):
    result = {a + b: delta(data[a], data[b]) for a, b in pairs}
    if all(k in data for k in "BCSR"):
        # Positive means that the measured saving for sparse is larger at range=on.
        raw = (data["S"] - data["R"]) - (data["B"] - data["C"])
        check(abs(raw - (data["C"] - data["R"] - data["B"] + data["S"])) < 1e-9,
              "inconsistent interaction")
        result["interaction"] = raw, None
    return result


def shared(arms, by_gap, scope):
    choices = supported(arms, by_gap, SCOPES[scope])
    if not choices:
        return choices, {}
    means = {k: fmean(float(by_gap[ARMS[k], s, g]["meanMs"]) for s, g in choices.items()) for k in arms}
    return choices, means


def pilot_rows(candidate, gaps, scope="common25"):
    """Descriptive sensitivity only. Match on preceding pace, never on the timing outcome."""
    check(candidate in ("B", "C", "S", "R"), "not a development arm")
    rows = []
    eligible = supported([candidate], gaps, SCOPES[scope])
    for s, b in eligible.items():
        controls = [a for a in ("A", "A′") if supported((a,), gaps, [s]).get(s) == b]
        if not controls:
            continue
        a = fmean(float(gaps[ARMS[c], s, b]["meanMs"]) for c in controls)
        v = float(gaps[ARMS[candidate], s, b]["meanMs"])
        ms, pct = delta(a, v)
        rows.append(dict(arm=candidate, stage=s, band=b, reference="+".join(controls),
                         pilotMs=a, observedMs=v, savingMs=ms, savingPct=pct))
    return rows


def pilot_summary(data):
    check(data and len({r["stage"] for r in data}) == len(data), "empty or duplicate comparison")
    a = fmean(r["pilotMs"] for r in data)
    b = fmean(r["observedMs"] for r in data)
    return a, b, *delta(a, b)


def validate(cohort, detail, gaps):
    columns = ("meanMs", "ordinaryMeanMs", "saveMeanMs", "normalKiB", "processCpuMs")
    additive = ("over50", "ordinaryOver50", "gcCount", "gcMs")
    invariant = ("n", "worlds", "tickets", "ticketsEnd", "active", "activeEnd", "loaded", "loadedEnd",
                 "entities", "entitiesEnd", "tiles", "tilesEnd", "scheduled", "scheduledEnd", "idle1200",
                 "idle1200End", "forced", "forcedEnd", "lines", "issued", "outputStart", "outputEnd")
    counts = {}
    for (label, stage, band), r in gaps.items():
        check(label in ARMS.values() and stage in stages() and int(r["count"]) > 0, "bad pacing input")
        counts[label, stage] = counts.get((label, stage), 0) + int(r["count"])
    for k, label in ARMS.items():
        for s in SCOPES["common25"]:
            row = detail[label, s]
            check(int(row["count"]) == 800 and int(row["ordinaryCount"]) == 798 and counts[label, s] == 796,
                  "incomplete cohort")
            check(all(row[c] == detail[ARMS["A"], s][c] for c in invariant), "workload not matched")
        for scope, names in SCOPES.items():
            matched = cohort[label, scope]
            check(int(matched["count"]) == len(names) * 800 and int(matched["saveCount"]) == len(names) * 2,
                  "wrong cohort size")
            for key in columns:
                value = fmean(float(detail[label, s][key]) for s in names)
                check(abs(value - float(matched[key])) < 0.000002, "aggregate disagrees with stages")
            for key in additive:
                check(sum(int(detail[label, s][key]) for s in names) == int(matched[key]), "wrong aggregate count")
            for key in ("maxMs", "ordinaryMaxMs", "heapPeakMiB", "handles"):
                check(max(float(detail[label, s][key]) for s in names) == float(matched[key]), "wrong maximum")
            check(0 < float(matched["p95Ms"]) <= float(matched["p99Ms"]) <= float(matched["maxMs"]),
                  "bad percentiles")


def load(archive):
    def read(name):
        check(archive.namelist().count(name) == 1 and archive.getinfo(name).file_size <= 6 * 1024**2,
              "missing or ambiguous metric")
        return archive.read(name).decode("utf8")

    def table(name):
        return list(csv.DictReader(io.StringIO(read("report/" + name + ".csv"))))

    def joined(name):
        return (table("abc/" + name) + [r for r in table("range/" + name) if r["label"] == ARMS["R"]]
                + table("supplement/" + name))

    proofs = {p["label"]: p for p in json.loads(read("checks/evidence.json"))}
    for k, label in ARMS.items():
        p = proofs[label]
        ref = proofs[ARMS["A"]]
        check(p["seedSHA256"] == ref["seedSHA256"] and p["probe"] == ref["probe"], "mismatched input")
        check((p["jar"] == ref["jar"]) == k.startswith("A"), "unexpected build")
        if not k.startswith("A"):
            check(p["jar"] == proofs[ARMS["B"]]["jar"], "inconsistent build")
        check(p["result"] == [512, 2619, 333, 36864] and p["windows"] == 90 and not p["anomalies"],
              "failed cold check")
        check(p["excluded"] == (["early.256"] if k == "A′" else []), "unexpected exception")
    cohort = index(table("supplement/matched"), ("label", "scope"))
    detail = index(joined("stages"), ("label", "stage"))
    gaps = index(joined("preceding"), ("label", "stage", "precedingMs"))
    validate(cohort, detail, gaps)
    return cohort, detail, gaps


def show(archive):
    cohort, _, gaps = load(archive)
    print("25 stages pooled. MSPT includes saves. Positive differences are savings.")
    print("Arm     MSPT      P95      P99       Max    >50  ordinary   saveMs    KiB/t")
    for k, label in ARMS.items():
        r = cohort[label, "common25"]
        v = [float(r[a]) for a in ("meanMs", "p95Ms", "p99Ms", "maxMs")]
        print(f"{k:3} " + " ".join(f"{t:8.3f}" for t in v)
              + f" {int(r['over50']):5d} {float(r['ordinaryMeanMs']):9.3f}"
                f" {float(r['saveMeanMs']):8.3f} {float(r['normalKiB']):8.2f}")
    for key in ("meanMs", "ordinaryMeanMs"):
        values = {k: float(cohort[label, "common25"][key]) for k, label in ARMS.items()}
        print(key)
        for pair, (ms, pct) in contrasts(values, PAIRS).items():
            print(f"{pair:12} {ms:+.4f} ms" + ("" if pct is None else f" {pct:+.2f}%"))
    print("Ordinary ticks with common preceding pace. Pilot baseline mix varies by arm.")
    for k in ("B", "C", "S", "R"):
        rows = pilot_rows(k, gaps)
        if rows:
            a, b, ms, pct = pilot_summary(rows)
            print(f"{k} {len(rows)} stages   {a:.4f} -> {b:.4f}   {ms:+.4f} ms {pct:+.2f}%")
        else:
            print(k, "no common band")
    for arms in (("A′", "B", "C", "S", "R"), ("B", "C", "S", "R")):
        choices, values = shared(arms, gaps, "common25")
        print("Ordinary means in shared bands", *arms, len(choices), "stages")
        print("Excluded", *[s for s in SCOPES["common25"] if s not in choices])
        if values:
            pairs = [(a, b) for a, b in PAIRS if a in arms and b in arms]
            for pair, (ms, pct) in contrasts(values, pairs).items():
                print(f"{pair:12} {ms:+.4f} ms" + ("" if pct is None else f" {pct:+.2f}%"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("metrics")
    with ZipFile(parser.parse_args().metrics) as archive:
        show(archive)
