import io
import unittest
import zipfile

from unittest.mock import patch, MagicMock

from report_daily import collect, daily, interval, probe_entries


def row(count, ordinary, save):
    return dict(ticks=count + 1, ordinary=count, saves=1,
                meanMs=(count * ordinary + save) / (count + 1), ordinaryMs=ordinary, peakMs=max(save, ordinary),
                medianMs=ordinary, p95Ms=ordinary, p99Ms=ordinary, saveTickMs=save, ordinaryPeakMs=ordinary,
                excessMs=0, over50=0, over100=0, over1000=0)


class DailyTest(unittest.TestCase):
    def test_window_boundaries(self):
        rows = [(i, row(100, i, 50), {}) for i in range(1, 7)]
        self.assertEqual(interval(rows, 1, 4), [r[1] for r in rows[1:4]])
        self.assertEqual(interval(rows, 5, None), [rows[-1][1]])
        for skip, until in ((-1, 4), (0, 0), (3, 3), (2, 7), (6, None)):
            with self.assertRaises(ValueError):
                interval(rows, skip, until)

    def test_last_window(self):
        rows = [(i, row(100, i, 50), {"worlds": 2}) for i in range(1, 5)]
        stats = dict(mainMiB=3, fileMiB=4, gcCount=2, gcMs=4, drainMs=100)
        with patch("report_daily.windows", return_value=(rows, True)), \
                patch("report_daily.probe_entries", return_value=()), \
                patch("report_daily.measure", return_value=((1, 2, ()), None, stats)) as measure:
            folder = MagicMock()
            key, _, result = collect(folder, 3, 4)
            self.assertEqual(key[2], (101, 100))
            self.assertEqual(result["ordinaryMs"], 4)
            self.assertEqual(result["drainMs"], 100)
            measure.assert_called_once_with(folder, 2)

    def test_plugin_content(self):
        def probe(year, bytecode, descriptor=True):
            f = io.BytesIO()
            with zipfile.ZipFile(f, "w") as archive:
                if descriptor:
                    archive.writestr("plugin.yml", b"fixture")
                entry = zipfile.ZipInfo("nut/test/InventoryProbe.class", (year, 1, 1, 1, 1, 1))
                archive.writestr(entry, bytecode)
            return probe_entries(f)
        self.assertEqual(probe(2024, b"one"), probe(2025, b"one"))
        self.assertNotEqual(probe(2024, b"one"), probe(2024, b"two"))
        with self.assertRaises(ValueError):
            probe(2024, b"one", False)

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
