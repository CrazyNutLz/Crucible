import base64
import struct
import unittest
import zlib

import report_pacing as pacing


def fixture(drift=0, width=200, early=False):
    lines, work, start = [], [], 0
    for w in range(1, 4):
        body = [3_000_000] * 99 + [130_000_000]
        intervals = [0 if w == 1 else 140_000_000] + [50_000_000] * 99
        if w == 2:
            intervals[10] = 2 if early else 150_000_000
        buf = struct.pack(">100q", *intervals)
        start += sum(intervals)
        epoch = 5_000_000 + (start + body[-1]) // 1_000_000 + (drift if w == 2 else 0)
        lines.append(f"[NutPacing]: [NutGap] window={w} offset=0 crc32={zlib.crc32(buf)} "
                     f"ns={base64.b64encode(buf).decode()}")
        lines.append(f"[NutClock] window={w} relativeStartNs={start} epochMs={epoch} "
                     f"fromEndNs={width // 2} widthNs={width}")
        work.append(body)
    return "\n".join(lines), work


class PaceTest(unittest.TestCase):
    def test_intervals(self):
        result = pacing.verify(*fixture())
        self.assertEqual(len(result.starts), 300)
        self.assertEqual(result.starts[100] - result.starts[99], 140_000_000)
        picked = pacing.span(result, 1, 3)
        rows = pacing.groups(result, picked)
        self.assertEqual(len(rows["all"]), 199)
        self.assertEqual(rows["after_save"], [140_000_000])
        self.assertEqual(sorted(rows["after_ordinary"]), [50_000_000] * 197 + [150_000_000])
        self.assertEqual(max(rows["outside_body"]), 147_000_000)
        self.assertEqual(min(rows["outside_body"]), 10_000_000)
        for args in ((-1, 1), (1, 1), (0, 4)):
            with self.assertRaises(ValueError):
                pacing.span(result, *args)

    def test_gc(self):
        result = pacing.verify(*fixture())
        start, work_end, stop = pacing.estimate_clock(result, 109)
        self.assertEqual(stop - start, 150)
        events = [(work_end - 2, work_end + 2), (start + 2, work_end + 3),
                  (work_end + 3, work_end + 9), (stop, stop + 9)]
        a, b, unknown, top = pacing.analyze(result, [109], events)
        self.assertEqual((a, b, unknown), (2, 9, 0))
        self.assertEqual(top, [(150_000_000, 109, 2, 9)])
        self.assertIsNone(pacing.estimate_clock(result, 3))

    def test_clocks(self):
        result = pacing.verify(*fixture(drift=1))
        for t in (99, 100, 198, 199):
            self.assertEqual(pacing.estimate_clock(result, t)[2], pacing.estimate_clock(result, t + 1)[0])
        for bad in (fixture(drift=20), fixture(width=1_000_001)):
            result = pacing.verify(*bad)
            a, b, unknown, top = pacing.analyze(result, [100, 199], [(0, 1e9)])
            self.assertEqual((a, b, unknown, len(top)), (0, 0, 2, 1))

    def test_damage(self):
        text, samples = fixture()
        for before, after in (("relativeStartNs=4950000000", "relativeStartNs=4950000001"),
                              ("NutGap", "Missing"), ("NutClock", "Missing"),
                              ("widthNs=200", "widthNs=210"), ("offset=0", "offset=128"),
                              ("window=1", "window=2"), ("epochMs=", "epochMs=-")):
            with self.subTest(field=before), self.assertRaises(ValueError):
                pacing.verify(text.replace(before, after, 1), samples)
        with self.assertRaises(ValueError):
            pacing.verify(*fixture(early=True))
