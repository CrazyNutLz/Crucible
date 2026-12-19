"""Counter boundaries and rejected cadence reports."""
import unittest
from report_cadence import validate, windows


class CadenceTest(unittest.TestCase):
    def setUp(self):
        # 96 x 1 ms, then 50, 100, 1000 and a scheduled 300 ms save.
        self.base = dict(ticks=100, ordinary=99, saves=1, ordinaryMs=1246 / 99, meanMs=15.46, medianMs=1,
                         p95Ms=1, p99Ms=1000, peakMs=1000, saveTickMs=300)
        self.row = dict(self.base, ordinaryPeakMs=1000, over50=2, over100=1, over1000=0, excessMs=1000)

    def test_exact(self):
        self.assertTrue(validate(self.row))
        self.assertFalse(validate(self.base))

    def test_mismatch(self):
        for key, value in (("over50", 0), ("over100", 3), ("excessMs", 900), ("meanMs", 5),
                           ("ordinaryPeakMs", 300), ("peakMs", float("inf")), ("saves", 2), ("medianMs", 10)):
            with self.assertRaises(ValueError):
                validate({**self.row, key: value})
        del self.row["over50"]
        with self.assertRaises(ValueError):
            validate(self.row)

    def test_order(self):
        line = "[NutTick] " + " ".join(f"{k}={v}" for k, v in self.row.items()) + "\n"
        save = "[NutSave] merged=true complete=true\n"
        checkpoint = "NutProbe round=1 events=2 unique=2\n"
        text = save + line + checkpoint
        rows, mode = windows(text + "CONSOLE: Forcing save\n" + text)
        self.assertTrue(mode)
        self.assertEqual(len(rows), 1)
        for value in (text + text, save + checkpoint, line + checkpoint, line + text, save + text):
            with self.assertRaises(ValueError):
                windows(value)


if __name__ == "__main__":
    unittest.main()
