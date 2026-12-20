import base64
import struct
import unittest
import zlib

import report_series as series
from report_trial import arm


def fixture(number, values, save):
    data = struct.pack(">" + str(len(values) + 1) + "q", *values, ~save)
    checksum = zlib.crc32(data)
    lines = ["[NutSave] merged=true complete=true"]
    for k in range(0, len(data), 1024):
        b64 = base64.b64encode(data[k:k + 1024]).decode("ascii")
        lines.append(f"[INFO] [NutSeries]: [NutSeries] window={number} offset={k // 8} crc32={checksum} ns={b64}")
    n = len(values)
    ordered = sorted(values)
    extra = sum(max(0, t - 50_000_000) for t in values)
    lines.append(f"[NutTick] ticks={n + 1} meanMs={(sum(values) + save) / (n+1) / 1e6:.4f} "
                 f"peakMs={max(ordered[-1], save)/1e6:.4f} ordinary={n} ordinaryMs={sum(values)/n/1e6:.4f} "
                 f"medianMs={ordered[(n-1)//2]/1e6:.4f} p95Ms={ordered[(95*n-1)//100]/1e6:.4f} "
                 f"p99Ms={ordered[(99*n-1)//100]/1e6:.4f} saves=1 saveTickMs={save/1e6:.4f} "
                 f"ordinaryPeakMs={ordered[-1]/1e6:.4f} excessMs={extra/1e6:.4f} " +
                 " ".join(f"over{t}={sum(v > t * 1_000_000 for v in values)}" for t in (50, 100, 1000)))
    lines.append(f"NutProbe round={number} events=1 unique=1")
    return "\n".join(lines) + "\n"


class SeriesTest(unittest.TestCase):
    def setUp(self):
        self.items = [1_000_000_001, 50_000_000, 50_000_001, 100_000_001, *range(252)]
        self.first = fixture(1, self.items, 0)
        self.second = fixture(2, self.items[::-1], 100_000_000)
        self.text = self.first + self.second

    def test_roundtrip(self):
        rows = series.verify(self.text, 257, 2)
        self.assertEqual(rows, [(*self.items, 0), (*self.items[::-1], 100_000_000)])
        groups = series.partition(rows)
        self.assertEqual(groups["after_save"], [251])
        self.assertEqual(groups["other_ordinary"], self.items + self.items[::-1][1:])
        self.assertEqual(groups["all"], list(rows[0] + rows[1]))
        self.assertEqual(series.partition(rows, 1)["after_save"], [251])
        self.assertEqual(series.partition(rows, 0, 1)["after_save"], [])
        self.assertEqual(series.summary(groups["ordinary"])[-1], 6)
        self.assertEqual(series.summary(range(1, 1001))[2:7], (0.0005, 0.00095, 0.00099, 0.000999, 0.001))
        for lo, hi in ((-1, 1), (0, 0), (1, 1), (0, 3)):
            with self.assertRaises(ValueError):
                series.partition(rows, lo, hi)

    def test_damaged_trace(self):
        lines = self.text.splitlines(keepends=True)
        for t in (self.text.replace("window=1", "window=2", 1),
                  self.text.replace("offset=128", "offset=0", 1),
                  self.text.replace("crc32=", "crc32=9", 1),
                  self.text.replace(" ns=", " ns=AAAA", 1),
                  self.text.replace(" ns=", " ns=!", 1),
                  self.text.replace("over100=2", "over100=3", 1),
                  self.text.replace("ordinaryPeakMs=1000.0000", "ordinaryPeakMs=1001.0000", 1),
                  "".join(lines[:1] + lines[2:]), "".join(lines[:3] + lines[4:]),
                  self.text + lines[1], self.first + self.first):
            with self.subTest(sample=t[:75]), self.assertRaises(ValueError):
                series.verify(t, 257, 2)
        for data in ((-1, -2, 1), (1, 2, 3)):
            with self.assertRaises(ValueError):
                series.validate_tick(struct.pack(">qqq", *data), {})

    def test_trial(self):
        windows = series.verify(self.text, 257, 2)
        rows = []
        for i, window in enumerate(windows):
            row = {}
            for j, letter in enumerate("ab"):
                d = sorted(t for k, t in enumerate(window[:-1]) if arm(i * 257 + k, -71) == j)
                row[letter + "Count"] = len(d)
                row[letter + "Ns"] = sum(d)
                row[letter + "MaxNs"] = d[-1]
                for pct, label in ((50, "Median"), (95, "P95"), (99, "P99")):
                    row[letter + label + "Ns"] = d[(len(d) * pct - 1) // 100]
            rows.append(row)
        series.check_trial(windows, rows, -71)
        with self.assertRaises(ValueError):
            series.check_trial(windows, rows, 71)
        rows[-1]["bNs"] += 1
        with self.assertRaises(ValueError):
            series.check_trial(windows, rows, -71)


if __name__ == "__main__":
    unittest.main()
