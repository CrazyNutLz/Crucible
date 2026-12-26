import unittest

from report_pacing import Pace
import report_matrix_tail as tail


def clock():
    return Pace(400, [n * 50_000_000 for n in range(800)], [10_000_000] * 800, [0, 0])


def slow():
    return ("[NutFlush] waitNs=49000000 clearNs=1000000 anvilCalls=2 anvilNs=30000000 "
            "otherCalls=1 otherNs=19000000 interrupted=false")


def entry(dim=1228):
    return "[NutUnload] dim=%s saveMs=0.001 flushMs=50.100" % dim


class TestTails(unittest.TestCase):
    def test_interpolate_actual_cycle_coverage(self):
        p = clock()
        samples = [(t * 50_000_000 + 100, 100_000 * t) for t in range(385, 510, 15)]
        data = tail.cycles_by_interval(p, 400, 500, samples)
        self.assertEqual(data["cycleSamples"], 7)
        self.assertAlmostEqual(data["cycleTicks"], 90)
        self.assertAlmostEqual(data["processMCycles"], .1)
        self.assertIsNone(tail.cycles_by_interval(p, 400, 500, samples[:4])["cycleTicks"])
        with self.assertRaises(ValueError):
            tail.cycles_by_interval(p, 400, 500, samples[:5] + samples[2:])
        p.offsets[0] = -3_000_000
        self.assertIsNone(tail.cycles_by_interval(p, 400, 500, samples)["cycleTicks"])

    def test_variable_gap_drift_and_fractional_tick(self):
        p = clock()
        for t in range(440, 800):
            p.starts[t] += 200_000_000
        data = [(20_025_000_000, 0), (21_975_000_000, 120), (25_150_000_000, 975_000)]
        row = tail.cycles_by_interval(p, 400, 500, data)
        self.assertAlmostEqual(row["cycleTicks"], 98.5)
        self.assertAlmostEqual(row["processMCycles"], .975 / 98.5)

    def test_no_save_in_bands(self):
        p = clock()
        p.work[399] = 45_000_000
        p.work[799] = 800_000_000
        pair = [{"stage": "anchor.32"}] * 2
        data = tail.after_save("lab", p, pair, [], [])
        self.assertEqual(len(data), 4)
        self.assertEqual(sum(row["count"] for row in data), 399)
        self.assertTrue(all(row["meanMs"] == 10 and row["previousSaveMs"] == 45 for row in data))
        self.assertEqual(data[-1]["last"], 399)
        self.assertEqual(tail.after_save("lab", p, [*pair[:1], {"stage": "setup"}], [], []), [])

    def test_overshoot_and_partial_recovery(self):
        p = clock()
        frames = [{"stage": "empty.32"}] * 2
        p.work[399] = 170_000_000
        for k in range(1, 401):
            p.starts[399 + k] += max(25, 120 - 35 * (k - 1)) * 1_000_000
        row, = tail.save_latency("lab", p, frames)
        self.assertEqual(row["tick"], 400)
        self.assertEqual((row["saveTickMs"], row["nextStartMs"], row["firstOffsetMs"]), (170, 170, 120))
        self.assertEqual((row["offset20Ms"], row["offset400Ms"]), (25, 25))
        self.assertEqual((row["shortFirst19"], row["firstWithinTick"]), (2, 3))
        for i in range(400, 800):
            p.starts[i] += 60_000_000
        row, = tail.save_latency("lab", p, frames)
        self.assertIsNone(row["firstWithinTick"])
        self.assertEqual(tail.save_latency("lab", p, [frames[0], {"stage": "setup"}]), [])
        p.starts[411] = p.starts[410]
        with self.assertRaises(ValueError):
            tail.save_latency("lab", p, frames)

    def test_gc_overlap_nested_and_unknown(self):
        p = clock()
        p.work[799] = 600_000_000
        rows = tail.gc_effects("lab", p, [{"stage": "setup"}, {"stage": "empty.32"}],
                               [(20000, 20022), (20002, 20005), (20059, 20060)])
        data = {(r["scope"], r["kind"]): r for r in rows}
        one = data["steady", "ordinary"]
        self.assertEqual((one["inTick"], one["inTickMs"], one["betweenMs"]), (2, 11, 12))
        self.assertEqual(data["setup", "ordinary"]["missing"], 399)
        self.assertEqual(data["steady", "save"]["over50Missing"], 1)
        p.offsets[1] = None
        drift = tail.after_save("lab", p, [{"stage": "empty.32"}] * 2, [], [])
        self.assertTrue(all(r["gcInMs"] is None and r["gcUnknown"] == r["count"] for r in drift))

    def test_release_schedule(self):
        for profile in (True, False):
            selected = [tail.expected_ids(stage, profile) for stage in tail.stages(profile)]
            self.assertEqual(sum(map(len, selected)), 704)
            for ids in selected:
                self.assertEqual(len(set(ids)), len(ids))
                self.assertEqual(sorted(i % 128 for i in ids), [i % 128 for i in ids])
        self.assertEqual(tail.expected_ids("fixedIdle.32", False)[:4], [128, 129, 130, 131])
        self.assertEqual(tail.expected_ids("empty.0", True)[:4], [0, 128, 1, 129])

    def test_report_only_observed_slow_details(self):
        found = list(tail.decoded_releases([slow(), entry(), entry(1229)], [128, 129], True))
        self.assertEqual(found[0][3]["otherCalls"], 1)
        self.assertEqual(found[0][0], 0)
        self.assertIsNone(found[1][3])
        for lines in ([entry()], [entry(1229), entry()], [slow(), slow(), entry(), entry(1229)],
                      [entry(), entry(1229), slow()], [entry(), entry(1229), entry(1230)],
                      [slow(), entry().replace("50.100", "49.000"), entry(1229)]):
            with self.assertRaises(ValueError):
                list(tail.decoded_releases(lines, [128, 129], True))
        with self.assertRaises(ValueError):
            list(tail.decoded_releases([slow(), entry()], [128], False))

    def test_bad_flush_timings(self):
        for line in (slow().replace("49000000", "48000000"), slow().replace("19000000", "20000000"),
                     slow().replace("anvilCalls=2", "anvilCalls=-1"), slow().replace("false", "never")):
            with self.assertRaises(ValueError):
                tail.slow_sample(line)


if __name__ == "__main__":
    unittest.main()
