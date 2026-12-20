import unittest

from report_daily import daily


def row(count, ordinary, save):
    return dict(ticks=count + 1, ordinary=count, saves=1,
                meanMs=(count * ordinary + save) / (count + 1), ordinaryMs=ordinary, peakMs=max(save, ordinary),
                medianMs=ordinary, p95Ms=ordinary, p99Ms=ordinary, saveTickMs=save, ordinaryPeakMs=ordinary,
                excessMs=0, over50=0, over100=0, over1000=0)


class DailyTest(unittest.TestCase):
    def test_tick_weighting(self):
        spans, stats = daily([row(100, 4, 600), row(300, 2, 80)])
        self.assertEqual(spans, (402, 400))
        self.assertAlmostEqual(stats["ordinaryMs"], 2.5)
        self.assertAlmostEqual(stats["inclSavesMs"], 1680 / 402)
        self.assertAlmostEqual(stats["window_p99Ms"], 3)
        self.assertAlmostEqual(stats["worstSaveMs"], 600)

    def test_keep_spike(self):
        spike = row(100, 1, 200)
        spike.update(ordinaryMs=11, meanMs=1300 / 101, over50=1, over100=1,
                     over1000=1, ordinaryPeakMs=1001, peakMs=1001, excessMs=951)
        _, stats = daily([spike, row(100, 1, 300)])
        self.assertEqual(stats["over50"], 1)
        self.assertEqual(stats["excessMs"], 951)
        self.assertAlmostEqual(stats["ordinaryMs"], 6)
        self.assertAlmostEqual(stats["worstNormalMs"], 1001)

    def test_missing_and_invalid_records(self):
        bad = row(400, 1, 50)
        del bad["ordinaryPeakMs"]
        for rows in ([], [bad], [{**row(110, 2, 80), "saves": 0}]):
            with self.assertRaises(ValueError):
                daily(rows)


if __name__ == "__main__":
    unittest.main()
