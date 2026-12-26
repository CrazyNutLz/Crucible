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
