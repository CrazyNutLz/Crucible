from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

import report_matrix_profile as r


class TestProfile(unittest.TestCase):
    def test_separate_queue_completion_and_wait(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "times.csv"
            base = ("window,thread,phase,calls,ns,peakNs\n"
                    "1,io,anvilIO,8,5400000,2000000\n"
                    "1,ioDuringWait,anvilIO,4,2800000,2000000\n")
            for line in ("0,all,invalid,470,0,0\n", "0,all,ticks,350,0,0\n"):
                path.write_text(base + line, "utf8")
                with self.assertRaises(ValueError):
                    r.counters(path, [{"stage": "run"}])
            end = "0,all,ticks,406,0,0\n"
            path.write_text(base + end, "utf8")
            parsed = r.counters(path, [{"stage": "run"}])
            self.assertEqual([(row["thread"], row["totalMs"]) for row in parsed], [("io", 5.4), ("ioDuringWait", 2.8)])
            path.write_text(base + "1,io,anvilIO,8,5,2\n" + end, "utf8")
            with self.assertRaises(ValueError):
                r.counters(path, [{"stage": "run"}])

    def test_save_gate_background_and_targets(self):
        stages = [dict(stage="test", n=1, background="[-1,0]")]
        frames = [dict(stage="test", worlds=3)] * 2
        times = [dict(thread="main", window=i, phase=p, calls=3 if p == "saveAllChunks" else 2)
                 for i in (1, 2) for p in ("saveAllChunks", "saveLevel", "worldInfo", "fmlHandler",
                                          "saveChunks", "worldSaveEvent", "saveTickets")]
        header = "window,dimension,entered,allowed,declined,posted\n"
        ok = "x,-1,1,0,1,0\nx,0,1,1,0,1\nx,1100,1,1,0,1\n"
        with TemporaryDirectory() as folder:
            path = Path(folder) / "gate.csv"

            def run(rows, counters):
                path.write_text(header + ok.replace("x", "1") + rows.replace("x", "2"), "utf8")
                return r.save_coverage(path, stages, frames, counters)

            result = run(ok, times)
            self.assertEqual([x["targetEvents"] for x in result], [1, 1])
            self.assertEqual([x["backgroundDeclined"] for x in result], [1, 1])
            for bad in ("", ok + ok, ok.replace("1100", "1101"), ok.replace("1100", "-1"),
                        ok.replace("-1,1,0", "1100,1,0").replace("1100,1,1", "-1,1,1"),
                        ok.replace("-1,1,0", "0,1,0").replace(",0,1,1", ",-1,1,1"),
                        ok[:-2] + "0\n", "0,0,0,0,0,0\n"):
                with self.assertRaises(ValueError):
                    run(bad, times)
            with self.assertRaises(ValueError):
                run(ok, times[:-1])

    def test_world_body_intervals(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "matrix-entity.csv"
            data = ["tick,calls"] + [f"{i},{256 if i % 200 == 0 else 0}" for i in range(1, 408)]
            path.write_text("\n".join(data), "utf8")
            frames = [dict(stage="empty.256")]
            times = [dict(window=1, calls=512, thread="main", phase="entityAndTile")]
            pace = SimpleNamespace(work=[3000000] * 400)
            row, = r.entity_cadence(path, frames, times, pace)
            self.assertEqual((row["first"], row["last"], row["nonSaveAboveMinMs"]), (200, 400, 3))
            with self.assertRaises(ValueError):
                r.entity_cadence(path, frames, [], pace)
            data[1] = "2,0"
            path.write_text("\n".join(data), "utf8")
            with self.assertRaises(ValueError):
                r.entity_cadence(path, frames, times, pace)

    def test_barrier_boundaries(self):
        windows = [{"stage": "early"}, {"stage": "setup"}]
        row = ("[NutClock] window=1\n[NutFlush] waitNs=46000000 clearNs=4000000 anvilCalls=2 "
               "anvilNs=42000000 otherCalls=1 otherNs=4000000 interrupted=false")
        self.assertEqual(r.flushes(row, windows)[0]["stage"], "setup")
        for bad in (row.replace("46000000", "45999999"), row.replace("42000000", "42000001"),
                    row.replace("false", "unavailable"), row.replace("anvilCalls=2", "anvilCalls=-1")):
            with self.assertRaises(ValueError):
                r.flushes(bad, windows)
        with self.assertRaises(ValueError):
            r.flushes(row, windows[:1])

    def test_weight_is_bytes(self):
        pace = SimpleNamespace(offsets=[100], starts=list(range(0, 4000, 10)), work=[6] * 400)
        with TemporaryDirectory() as folder:
            path = Path(folder) / "frame.tsv"
            rows = ("4080\tObjectAllocationSample\tmain\t4096\t[I\tArrayList.add World.func_72904_c\n"
                    "4085\tObjectAllocationSample\tmain\t512\t[I\tWorld.func_72904_c\n")
            path.write_text(rows, "utf8")
            result, = r.jfr([path], [{"stage": "anchor.256"}], pace)
            self.assertEqual((result["category"], result["samples"]), ("rangeCheck", 2))
            self.assertEqual((result["weightedBytes"], result["durationMs"]), (4608, 0))

    def test_join_keeps_events_on_one_side_of_boundary(self):
        pace = SimpleNamespace(offsets=[100], starts=list(range(0, 4000, 10)), work=[6] * 400)
        with TemporaryDirectory() as folder:
            path = Path(folder) / "frame.tsv"
            rows = ("4089\tExecutionSample\tmain\t0\t-\tx.onPreWorldTick\n"
                    "4090\tNativeMethodSample\tio\t0\t-\tx.FileDispatcherImpl.force0\n"
                    "4096\tFileWrite\tio\t3000\t-\tz.WorldDataSaver\n")
            path.write_text(rows, "utf8")
            parts = r.jfr([path], [{"stage": "dense.256"}], pace)
            self.assertEqual([(p["period"], p["category"]) for p in parts],
                             [("normal", "worldStart"), ("save", "force")])
            path.write_text(rows + "4096\tDataLoss\tother\t0\t-\t\n", "utf8")
            with self.assertRaises(ValueError):
                r.jfr([path], [{"stage": "dense.256"}], pace)


if __name__ == "__main__":
    unittest.main()
