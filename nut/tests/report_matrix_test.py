import unittest
from types import SimpleNamespace
import report_matrix as m


class MatrixTest(unittest.TestCase):
    def test_plan(self):
        self.assertEqual(len(m.stages()), 27)
        self.assertEqual(len(m.stages(True)), 16)
        self.assertEqual(len(m.stages()), len(set(m.stages())))
        self.assertEqual(m.zone("dense.256"), (256, 291, 2048))
        self.assertEqual(m.zone("cold.256"), (256, 256, 2048))
        self.assertEqual(m.zone("empty.0"), (0, 0, 0))
        for n in m.SIZES:
            self.assertEqual(m.zone("fixedRun." + str(n)), (n, 32, 256))
            self.assertEqual(m.zone("anchor." + str(n)), (n, n, 0))
            self.assertEqual(m.zone("scaledIdle." + str(n)), (n, n, n * 8))

    def test_quarantine_one_natural_end_release_only(self):
        s = "early.256"
        early = dict(stage=s, n=256, first=401, tick=1201, ticks=800, wallNs=5, processNs=1,
                     bytes=4, saveBytes=1, saveCpuNs=0, cpuNs=1, worldNs=4, first32Ns=1, gcCount=0, gcMs=0,
                     heapStart=0, heapEnd=0, heapPeak=0, committed=0, topNs=1, saveEvents=515)
        c = dict(n=256, first=1100, tickets=0, dense=0, active=0, forced=0, pairs=0, loaded=0, tiles=0,
                 entities=0, scheduled=0, table="original")
        pair = [dict(c, tick=396, worlds=258), dict(c, tick=1201, worlds=257)]
        data = dict(stage=s, lines=0, forced=0, issued=0, output=0)
        left = dict(data, tick=396, allWorlds=258, edge="before", background="[0,1]")
        right = dict(data, tick=1201, allWorlds=257, edge="after", background="[0]")
        text = ("[NutClock] window=1 tick=400\n[NutUnload] dim=1 saveMs=1 flushMs=1\n"
                "[NutUnload] dim=1 action=unload\n[NutSave] merged=true\n"
                "[NutClock] window=2 tick=800\n[NutClock] window=3 tick=1200")
        saves = [dict(worlds=n) for n in (258, 257, 257)]
        m.end_transition(text, left, right, pair, early, "original", saves)
        with self.assertRaises(ValueError):
            m.audit(pair, left, right, early, "original", 0)
        for bad in (text.replace("dim=1", "dim=2"), text.replace("action=unload", "action=defer"),
                    text.replace("flushMs=1", "nothing=1")):
            with self.assertRaises(ValueError):
                m.end_transition(bad, left, right, pair, early, "original", saves)
        for bad in (dict(early, tick=1200), dict(early, saveEvents=514), dict(early, stage="empty.256")):
            with self.assertRaises(ValueError):
                m.end_transition(text, left, right, pair, bad, "original", saves)

    def test_distribution(self):
        r = m.summary([50_000_000] * 99 + [100_000_000])
        self.assertEqual(r["over50"], 1)
        self.assertEqual(r["over100"], 0)
        self.assertEqual(r["maxMs"], 100)
        self.assertEqual(r["p99Ms"], 50)
        self.assertEqual(r["meanMs"], 50.5)
        for ns in ([], [-1, 3]):
            with self.assertRaises(ValueError):
                m.summary(ns)

    def test_admission(self):
        meter = dict(stage="fixedRun.64", n=64, first=801, ticks=800, tick=1601, saveEvents=236)
        c = dict(n=64, tickets=32, forced=288, active=288, pairs=288, loaded=288, tiles=1824, dense=0,
                 first=1100, worlds=118, table="ActiveChunkMap")
        pair = [dict(c, tick=796), dict(c, tick=1601)]
        v = dict(stage="fixedRun.64", forced=288, issued=2048, lines=256, allWorlds=118, background="[0,1]")
        a = dict(v, tick=796, output=256, edge="before")
        b = dict(v, tick=1601, output=1792, edge="after")
        self.assertEqual(m.audit(pair, a, b, meter, c["table"], 0), 2048)
        for bad in (dict(b, output=256), dict(b, background="[1]"), dict(b, lines=128)):
            with self.assertRaises(ValueError):
                m.audit(pair, a, bad, meter, c["table"], 0)
        for bad in (dict(c, active=287), dict(c, tickets=31), dict(c, tiles=31), dict(c, pairs=289)):
            with self.assertRaises(ValueError):
                m.audit([pair[0], dict(bad, tick=1601)], a, b, meter, c["table"], 0)
        with self.assertRaises(ValueError):
            m.audit(pair, a, b, dict(meter, saveEvents=235), c["table"], 0)

    def test_cycle_edges(self):
        pace = SimpleNamespace(starts=list(range(800)), offsets=[10, 10])
        samples = [(i, 1000000 * i + (2000000000 if i > 409 else 0)) for i in range(10, 810, 15)]
        row = m.ordinary_cycles(samples, pace, 0, 2)
        self.assertAlmostEqual(row["estimatedProcessMCycles"], 1)
        self.assertGreater(row["cycleTicks"], 700)
        self.assertIsNone(m.ordinary_cycles(samples[:4], pace, 0, 2)["estimatedProcessMCycles"])
        with self.assertRaises(ValueError):
            m.ordinary_cycles(samples[:10] + [(165, 0)] + samples[11:], pace, 0, 1)

    def test_startup_signature(self):
        a = "[01:02:03] [thread/ERROR] [x]: first\n"
        b = "[other/FATAL] [y]: second\n"
        ready = "NutMatrix ready mode=matrix\n"
        sig = m.startup_signature
        self.assertEqual(sig(a + b + ready), sig(b + a + ready + b))
        self.assertNotEqual(sig(a + b), sig(a + b + b))
        self.assertNotEqual(sig(a), sig(a.replace("first", "next")))

    def test_reject_recovered_failure(self):
        ok = "ERROR] earlier startup\nNutMatrix ready mode=matrix\n"
        m.clean_run(ok + "Save complete.")
        for failure in ("ERROR]", "FATAL]", "AccessDeniedException", "Failed to write data"):
            with self.assertRaises(ValueError):
                m.clean_run(ok + failure + "\nSave complete.\nStopping server")
        for bad in ("", ok + ok):
            with self.assertRaises(ValueError):
                m.clean_run(bad)

    def test_incompatible_pair(self):
        base = dict(stage="empty.0", label="A", count=800, first=401, n=0, worlds=54)
        with self.assertRaises(ValueError):
            m.deltas(base, dict(base, label="B", n=32))
        with self.assertRaises(ValueError):
            m.deltas(base, dict(base, label="B", stage="empty.32"))


if __name__ == "__main__":
    unittest.main()
