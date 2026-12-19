"""Clock rollover, resolution and ambiguous pause proximity."""
import unittest
from report_pauses import buckets, nearby, parse_gc


class PauseTest(unittest.TestCase):
    def setUp(self):
        self.text = (
            "[2020-12-31T23:59:58.002+0800][0.002s][info][gc] Using G1\n"
            "[2020-12-31T23:59:58.200+0800][0.200s][info][gc] GC(0) Pause Young (Normal) 50.000ms\n"
            "[2021-01-01T00:00:00.010+0800][2.010s][info][gc] GC(1) Pause Remark 16.500ms\n")
        self.rows, self.tz, self.start = parse_gc(self.text)
        self.console = ["[23:59:59] NutProbe gc point=ready collections=1",
                        "[00:00:00] [NutTick] ticks=6000",
                        f"[00:00:00] NutProbe checkpoint ms={self.start + 2051} World=42",
                        "[00:00:01] NutProbe gc point=drained collections=2",
                        "[00:00:02] [NutTick] ticks=6000"]

    def test_midnight(self):
        points, end = buckets(self.console, self.tz)
        self.assertEqual(points, [(0, self.start + 1000), (1, self.start + 2000), (2, self.start + 3000)])
        self.assertEqual(end, self.start + 2051)
        self.assertEqual(self.rows[-1][-1], "Remark")
        # A longer save tick can span a nearby pause in an earlier second.
        self.assertEqual(len(nearby(self.rows, self.start + 2000, 100)), 1)
        self.assertEqual(len(nearby(self.rows, self.start + 2000, 900)), 2)
        self.assertFalse(nearby(self.rows, self.start + 5000, 900))

    def test_bad_clock(self):
        for text in (self.text.replace("2.010s", "4.010s"), self.text.replace(" Using G1", ""),
                     self.text.replace("16.500ms", "unknown"), self.text.replace("00:00:00.010", "00:00:15.010")):
            with self.assertRaises(ValueError):
                parse_gc(text)
        for lines in (self.console[::-1], self.console[:3], self.console + self.console,
                      [s.replace("[00:00:00]", "[00:00:03]") for s in self.console]):
            with self.assertRaises(ValueError):
                buckets(lines, self.tz)


if __name__ == "__main__":
    unittest.main()
