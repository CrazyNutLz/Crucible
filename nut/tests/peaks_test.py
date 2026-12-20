from datetime import datetime
import unittest

from report_peaks import estimate, pauses, verify


class PeakTest(unittest.TestCase):
    def setUp(self):
        self.text = """[NutSave] merged=true complete=true worlds=2
[NutTick] ticks=100 meanMs=2.99 peakMs=200 ordinary=99 ordinaryMs=1 medianMs=1 p95Ms=1 p99Ms=1 saves=1 saveTickMs=200 ordinaryPeakMs=1 over50=0 over100=0 over1000=0 excessMs=0
NutProbe round=1 events=2 unique=2
[Nut-Profile/INFO] [NutProfile] window=1 ticks=100 lastTick=100 updates=300 droppedWindows=0 worldNs=98000000 tileNs=30000000 forgeNs=1500000 tickNs=14500000 entityNs=50000000 trackerNs=6000000 preNs=200000 postNs=300000
"""
        for i in [1, 2, 3, 4, 100]:
            save = i == 100
            row = (f"[Nut-Profile/INFO] [NutPeak] window=1 kind={'save' if save else 'ordinary'} "
                   f"rank={1 if save else i} tick={i} ns={200000000 if save else 1000000} "
                   f"startMs={i*50} endMs={i*50+(200 if save else 1)} startLagNs=0 endLagNs=100 "
                   "preNs=100 postNs=200 worldNs=980000 tileNs=300000 forgeNs=15000 tickNs=145000 "
                   "entityNs=500000 trackerNs=60000 updates=3 worldPeakNs=700000 dim=-1 samplePeakNs=1000 "
                   "tileType=example.Test meta=35 tileDim=0 x=-3 y=65 z=1 "
                   "handlerPeakNs=125 handler=example.handle scope=server phase=END\n")
            self.text += row

    def test_alignment(self):
        self.assertEqual(len(verify(self.text, 100, 1)[1]), 5)
        for old, new in (("rank=2", "rank=3"), ("tick=100", "tick=99"), ("ns=1000000", "ns=1230000"),
                         ("x=-3 ", ""), ("scope=server", "scope=world"), ("phase=END", "phase=START"),
                         ("updates=300", "updates=12"), ("kind=save", "kind=ordinary"), ("dim=-1", "dim=-1 dim=1"),
                         ("tileNs=300000 ", "tileNs=300 "), ("lastTick=100", "lastTick=101"),
                         ("startLagNs=0", "startLagNs=-1"), ("handler=example.handle", "")):
            with self.subTest(old=old), self.assertRaises((ValueError, RuntimeError)):
                verify(self.text.replace(old, new, 1), 100, 1)

    def test_main_accounting(self):
        head = "schedulerNs=50000 queueNs=10000 chunkIoNs=15000 networkNs=20000 syncTasks=50 syncTaskNs=40000"
        peak = ("schedulerNs=5000 queueNs=1000 chunkIoNs=1500 networkNs=2000 "
                "syncTasks=2 syncTaskNs=4000 taskPeakNs=3000 taskType=example.Run")
        text = self.text.replace("window=1 ticks=100", "window=1 " + head + " ticks=100")
        text = text.replace("scope=server", peak + " scope=server")
        self.assertEqual(verify(text, 100, 1)[1][0]["taskType"], "example.Run")
        for old, new in (("syncTasks=2 ", "syncTasks=1 "), ("syncTaskNs=4000 ", "syncTaskNs=6000 "),
                         ("taskType=example.Run", ""), ("networkNs=2000 ", "networkNs=30000 "),
                         ("schedulerNs=5000 ", "schedulerNs=10 "), ("syncTasks=50", "syncTasks=3"),
                         ("taskPeakNs=3000", "taskPeakNs=5000"), (peak, ""), (head, "")):
            with self.subTest(old=old), self.assertRaises((ValueError, RuntimeError)):
                verify(text.replace(old, new, 1), 100, 1)

    def test_gc(self):
        wall = "2026-01-02T03:04:05.555+0800"
        end = round(datetime.strptime(wall, "%Y-%m-%dT%H:%M:%S.%f%z").timestamp() * 1000)
        prefix = f"[{wall}][22.322s][info ][gc] GC(7) "
        lines = prefix + "Pause Young (Mixed) 24M->15M(42M) 5.555ms\n" + prefix + "Concurrent Mark Cycle 30.0ms"
        events = pauses(lines)
        self.assertEqual(events, [(end - 5.555, end)])
        with self.assertRaises(RuntimeError):
            pauses(lines.replace("ms", "unknown"))
        row = dict(startMs=end - 4, endMs=end + 2, ns=6000000, startLagNs=0, endLagNs=0)
        self.assertAlmostEqual(estimate(row, events), 4, places=3)
        self.assertEqual(estimate(row, []), 0)
        self.assertEqual(estimate(row, events + [(end - 2, end + 1)]), 5)
        self.assertIsNone(estimate(dict(row, endMs=end + 7), events))
        self.assertIsNone(estimate(dict(row, endLagNs=1200000), events))


if __name__ == "__main__":
    unittest.main()
