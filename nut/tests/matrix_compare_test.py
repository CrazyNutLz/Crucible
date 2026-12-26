import unittest
from matrix_compare import ARMS, contrasts, delta, index, shared, supported


class TestCohorts(unittest.TestCase):
    def test_same_coverage(self):
        rows = []
        # The fourth arm misses one tier. Equal-stage averaging uses both 50 and 61 ms groups.
        for k in "BCSR":
            for n, band, value in [(32, "48to52", 1), (64, "59to64", 5), (128, "48to52", 100)]:
                rows.append(dict(label=ARMS[k], stage="anchor." + str(n), precedingMs=band,
                                 count=399 if k == "R" and n == 128 else 400, meanMs=value))
        columns = ("label", "stage", "precedingMs")
        groups = index(rows, columns)
        subset, means = shared("BCSR", groups, "anchor")
        self.assertEqual(subset, {"anchor.32": "48to52", "anchor.64": "59to64"})
        self.assertEqual(means, {k: 3.0 for k in "BCSR"})
        self.assertEqual(shared(("A′", "B", "C", "S", "R"), groups, "anchor"), ({}, {}))
        self.assertEqual(len(shared("BC", groups, "anchor")[0]), 3)
        with self.assertRaises(ValueError):
            index(rows + [rows[-1]], columns)
        for k in "BCSR":
            groups[ARMS[k], "anchor.32", "59to64"] = {"count": 400}
        with self.assertRaises(ValueError):
            supported("BCSR", groups, subset)

    def test_signed_effect_and_interaction(self):
        v = contrasts(dict(B=6, C=5, S=4, R=2), ["BC", "SR", "CR", "BS"])
        self.assertEqual(v["interaction"], (1, None))
        self.assertEqual(v["SR"], (2, 50))
        self.assertEqual(delta(1, 1.25), (-0.25, -25))
        for bad in (float("nan"), float("inf"), 0, -1):
            with self.assertRaises(ValueError):
                delta(1, bad)

    def test_archive_evidence_and_raw_counts(self):
        import csv
        import io
        import json
        from zipfile import ZipFile
        from matrix_compare import load, SCOPES

        def fixture(changed):
            proof, summaries, detail, pacing = [], [], [], []
            for key, label in ARMS.items():
                proof.append(dict(label=label, seedSHA256="seed", probe="probe", jar=key.startswith("A"),
                                  result=[512, 2619, 333, 36864], windows=90, anomalies=0,
                                  excluded=["early.256"] if key == "A′" else []))
                values = dict(meanMs=2, ordinaryMeanMs=1, saveMeanMs=401, normalKiB=10, processCpuMs=1.1,
                              maxMs=401, ordinaryMaxMs=1, heapPeakMiB=500, handles=6, p95Ms=1, p99Ms=1)
                for s, names in SCOPES.items():
                    n = len(names)
                    summaries.append(dict(label=label, scope=s, count=800*n, saveCount=2*n,
                                          over50=2*n, ordinaryOver50=0, gcCount=n, gcMs=2*n, **values))
                equal = dict.fromkeys(("n worlds tickets ticketsEnd active activeEnd loaded loadedEnd entities "
                                       "entitiesEnd tiles tilesEnd scheduled scheduledEnd idle1200 idle1200End "
                                       "forced forcedEnd lines issued outputStart outputEnd").split(), 0)
                for s in SCOPES["common25"]:
                    detail.append(dict(label=label, stage=s, count=800, ordinaryCount=798, over50=2,
                                       ordinaryOver50=0, gcCount=1, gcMs=2, **equal, **values))
                    pacing.append(dict(label=label, stage=s, precedingMs="48to52", count=796, meanMs=1))
            if changed == "input":
                proof[3]["seedSHA256"] = "other"
            elif changed == "target":
                detail[-1]["tickets"] += 1
            elif changed == "peaks":
                summaries[0]["over50"] += 1
            elif changed == "gap":
                pacing[0]["count"] -= 1
            elif changed == "time":
                detail[1]["meanMs"] += .001
            buf = io.BytesIO()
            with ZipFile(buf, "w") as out:
                def save(path, data):
                    stream = io.StringIO()
                    writer = csv.DictWriter(stream, list(data[0]))
                    writer.writeheader()
                    writer.writerows(data)
                    out.writestr("report/" + path + ".csv", stream.getvalue())
                for path, keys in [("abc", ("A", "B", "C")), ("range", ("C", "R")), ("supplement", ("A′", "S"))]:
                    for kind, rows in [("stages", detail), ("preceding", pacing)]:
                        save(path + "/" + kind, [r for r in rows if r["label"] in {ARMS[k] for k in keys}])
                save("supplement/matched", summaries)
                out.writestr("checks/evidence.json", json.dumps(proof))
            with ZipFile(buf) as archive:
                return load(archive)

        cohort, details, gaps = fixture(None)
        self.assertEqual((len(cohort), len(details), len(gaps)), (42, 150, 150))
        for fault in ("input", "target", "peaks", "gap", "time"):
            with self.assertRaises(ValueError):
                fixture(fault)

    def test_pilot_matches_preceding_pace_only(self):
        from matrix_compare import pilot_rows, pilot_summary
        values = {}

        def add(arm, n, band, value, count=410):
            values[ARMS[arm], "empty." + str(n), band] = dict(meanMs=value, count=count)

        add("A", 32, "59to64", 12)
        add("A′", 32, "48to52", 5)
        add("S", 32, "48to52", 6)
        add("A", 64, "59to64", 11)
        add("A′", 64, "59to64", 7)
        add("S", 64, "59to64", 7)
        add("A", 128, "48to52", 9, 399)
        add("S", 128, "48to52", 3)
        add("A", 256, "59to64", 12)
        add("S", 256, "48to52", 2)
        out = pilot_rows("S", values)
        self.assertEqual(len(out), 2)
        a, b = sorted(out, key=lambda r: r["stage"])
        self.assertEqual((a["reference"], a["savingMs"]), ("A′", -1))
        self.assertEqual((b["reference"], b["savingMs"]), ("A+A′", 2))
        self.assertEqual(pilot_summary(out)[:3], (7, 6.5, .5))
        self.assertFalse(pilot_rows("C", values))
        with self.assertRaises(ValueError):
            pilot_summary(out + out)
