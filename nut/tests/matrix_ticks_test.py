import unittest
from types import SimpleNamespace

import matrix_ticks as t
from report_matrix import summary


class TestSyntheticClocks(unittest.TestCase):
    def test_numeric_round_trip_and_corruption(self):
        clock = SimpleNamespace(starts=[0, 20, 40], work=[10, 12, 200], ignoredLabel="DO-NOT-EXPORT")
        data = t.encode(clock)
        self.assertEqual(t.decode(data, 3), ([10, 12, 200], [0, 20, 20]))
        self.assertNotIn("DO-NOT-EXPORT", data)
        for bad in ("1,10,55", "3,10,0", "1,00,0", "1,10,-3", "1,10,0,4", "1,x,2",
                    "1,21,0", "1,10,0\n1,10,0", "1,10,0\n", "1,1=0,0"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                t.decode(data.replace("1,10,0", bad), 3)
        with self.assertRaises(ValueError):
            t.decode(data, 2)

    def test_rolling_nearest_rank(self):
        self.assertEqual(t.percentile([t.MS*i for i in range(1, 21)], 95), 19)
        self.assertEqual(t.percentile([t.MS*i for i in range(1, 21)], 99), 20)
        self.assertEqual(t.excess([t.MS*50, t.MS*45, t.MS*51]), 1)
        for n in (1, 19, 20, 399, 400, 798, 800, 20000):
            samples = [((j * 43) % 201) * t.MS + j % 2 for j in range(n)]
            row = {k: round(v, 6) for k, v in summary(samples).items()}
            t.check_times(row, samples)
            for key in row:
                with self.subTest(n=n, key=key), self.assertRaises(ValueError):
                    t.check_times({**row, key: row[key] + 1}, samples)
            with self.assertRaises(ValueError):
                t.check_times({**row, "p95Ms": row["p95Ms"] + 0.000001}, samples)

    def test_bins_at_edges(self):
        self.assertEqual([t.band(k * t.MS) for k in [47, 48, 51, 52, 58, 59, 63, 64]],
                         ["under48", "48to52", "48to52", "other", "other", "59to64", "59to64", "other"])

    def test_keep_ordinary_outliers(self):
        # A real outlier is kept, even when that observation had a different preceding gap.
        name = "anchor.32"
        clocks = {"B": [2*t.MS]*399 + [900*t.MS], "C": [t.MS]*399 + [1200*t.MS]}
        clocks["C"][1] += 798*t.MS
        frames = {k: {name: [(0, x), (400, x)]} for k, x in clocks.items()}
        groups = {(t.mc.ARMS[k], name, "48to52"): dict(count=717) for k in clocks}
        r = t.aligned("B", "C", frames, groups)
        self.assertEqual((r["stages"], r["wins"], r["blocks"]), (1, 38, 40))
        self.assertEqual(r["saving"], (-1, -50))
        self.assertEqual(r["median"], 1)
        self.assertLess(r["total"][0], -1)
        groups[t.mc.ARMS["B"], name, "48to52"]["count"] = 716
        self.assertIsNone(t.aligned("B", "C", frames, groups))
        del groups[t.mc.ARMS["B"], name, "48to52"]
        groups[t.mc.ARMS["B"], name, "59to64"] = dict(count=717)
        self.assertIsNone(t.aligned("B", "C", frames, groups))


if __name__ == "__main__":
    unittest.main()
