"""No server input. Check the counted-work guard using synthetic and adversarial intervals."""
from types import SimpleNamespace
import unittest

from pack_lab import check_shared_activity


class SharedActivityTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(rounds=6, dimensions=207, stall_ms=24000,
                                    unload_delay_ticks=900, unload_scenario="auto", carry_registry=True)
        self.sample = ("NutProbe round=1 events=262 unique=262\nNutProbe stallQueuedMs=24000\n"
                       "NutProbe round=2 events=262 unique=262\nNutProbe round=3 events=262 unique=262\n"
                       "NutProbe stallFinishedMs=24000.5\nNutProbe round=4 events=262 unique=262")

    def run_case(self, jobs, files, writes):
        end = dict(gzipSharedJobsTotal=jobs, gzipFilesTotal=files, gzipSharedWritesTotal=writes)
        check_shared_activity(self.sample, self.args, [dict.fromkeys(end, 0), end])

    def test_overlap(self):
        self.run_case(13, 1233, 3685)
        for case in [(12, 1233, 3685), (13, 1233, 3677), (13, 1233, 3700), (13, 803, 2409)]:
            with self.assertRaises(RuntimeError):
                self.run_case(*case)

    def test_no_stall(self):
        self.args.stall_ms = 0
        self.run_case(13, 1562, 4670)
        with self.assertRaises(RuntimeError):
            self.run_case(13, 1233, 3685)

    def test_no_crossing(self):
        self.sample = "NutProbe stallQueuedMs=24000\nNutProbe stallFinishedMs=24000.0"
        self.run_case(13, 1561, 4667)
        with self.assertRaises(RuntimeError):
            self.run_case(13, 1233, 3685)

    def test_incomplete_measurement(self):
        for text in [self.sample.split("NutProbe stallFinishedMs")[0], self.sample * 2]:
            self.sample = text
            with self.assertRaises(RuntimeError):
                self.run_case(13, 1233, 3685)


if __name__ == "__main__":
    unittest.main()
