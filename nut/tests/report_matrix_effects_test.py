from types import SimpleNamespace
import unittest

import report_matrix_effects as e


class TestEffects(unittest.TestCase):
    def test_same_denominators_and_signed_costs(self):
        data = []
        for stage in e.stages():
            k, n = stage.split(".")
            value = int(n) * 4 + (70 if k == "dense" else 0) - (8 if k.endswith("Run") else 0)
            data.append(dict(stage=stage, meanMs=value, ordinaryMeanMs=value,
                             ordinaryP50Ms=value, privateWorldMs=value, saveMeanMs=value, normalKiB=value))
        rows = e.costs("test", data)
        self.assertEqual(len(rows), 30)
        self.assertTrue(all(r["ordinaryMeanMsPerUnit"] == 4 for r in rows if r["case"] in ("empty", "fixedRun")))
        self.assertEqual(next(r for r in rows if r["case"] == "production")["meanMsPerUnit"], -8 / 256)
        self.assertEqual(rows[-2]["meanMsPerUnit"], 2)
        with self.assertRaises(ValueError):
            e.costs("test", data[:-1])

    def test_pooled_quantiles_include_all_spikes(self):
        frames = [[10_000_000] * 399 + [200_000_000], [70_000_000] * 399 + [500_000_000],
                  [50_000_000] * 399 + [700_000_000]]
        windows = [{"stage": k} for k in ("setup", "empty.0", "empty.32")]
        by_group = {r["scope"]: r for r in e.aggregate("lab", frames, windows)}
        self.assertEqual(by_group["all"]["count"], 1200)
        self.assertEqual(by_group["steady"]["p95Ms"], 70)
        self.assertEqual(by_group["empty"]["ordinaryOver50"], 399)
        self.assertEqual(by_group["setup"]["ordinaryOver50"], 0)
        self.assertEqual(by_group["empty"]["over50"], 401)
        self.assertEqual(by_group["all"]["saveCount"], 3)
        with self.assertRaises(ValueError):
            e.aggregate("lab", frames[:1], windows)

    def test_matched_samples_and_shared_origin(self):
        ticks, windows, records = [], [], []
        for i, stage in enumerate(e.stages()):
            ms = 90 if stage in ("fixedRun.32", "cold.256", "early.256") else 1
            ticks.extend([[ms * 1_000_000] * 399 + [500_000_000]] * 2)
            windows.extend([dict(stage=stage)] * 2)
            records.append(dict(stage=stage, count=800, meanMs=(ms * 399 + 500) / 400, over50=800 if ms > 50 else 2,
                                tps=10 if i % 2 else 20, normalKiB=i, kibPerTick=i, saveMiB=i, mainCpuMs=i,
                                processCpuMs=i, privateWorldMs=i, rssMiB=i, privateMiB=i, gcCount=1, gcMs=2,
                                heapPeakMiB=i, rssPeakMiB=i, handles=i))
        rows = {r["scope"]: r for r in e.matched("arm", ticks, windows, records)}
        self.assertEqual(rows["common25"]["count"], 20000)
        self.assertEqual(rows["common25"]["ordinaryOver50"], 798)
        self.assertEqual(rows["common25"]["saveCount"], 50)
        self.assertEqual(rows["common25"]["gcCount"], 25)
        for group in ("fixedRun", "scaledRun"):
            self.assertEqual(rows[group]["ordinaryP95Ms"], 90)
            self.assertEqual(rows[group]["over50"], 806)
            self.assertEqual(rows[group]["count"], 3200)
        for args in ((ticks[:-1], windows, records), (ticks, windows, records + records),
                     (ticks[3:], windows[3:], records), (ticks, windows, records[:8])):
            with self.assertRaises(ValueError):
                e.matched("broken", *args)
        ticks[4] = [0] * 400
        with self.assertRaises(ValueError):
            e.matched("skewed", ticks, windows, records)

    def test_previous_gap_only(self):
        pace = SimpleNamespace(starts=[i * 50_000_000 for i in range(400)])
        pace.starts[100] += 10_000_000
        times = [1_000_000] * 400
        times[100] = 100_000_000
        rows = e.preceding_gap("lab", [times], pace, [{"stage": "empty.0"}])
        self.assertEqual(sum(r["count"] for r in rows), 398)
        self.assertEqual(next(r["over50"] for r in rows if r["precedingMs"] == "59to64"), 1)


if __name__ == "__main__":
    unittest.main()
