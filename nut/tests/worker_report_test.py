"""Cross-check exact worker overlap identities in stopped lab reports."""
import unittest
from report_workers import activity, activity_row, fallback_details


def snapshots(workers=2):
    values = dict(compressionJobs=25, compressionBytes=81920, queuedNs=5000, workerNs=120,
                  producerNs=70, busyNs=100, jointNs=60, multiNs=20, overlapNs=72,
                  compressionWaits=13, waitNs=6400)
    start = dict.fromkeys(values, 1000)
    end = {k: v + start[k] for k, v in values.items()}
    return (dict(start, gzipWorkers=workers, point="ready", compressionPeak=0),
            dict(end, gzipWorkers=workers, point="drained", compressionPeak=workers))


class WorkerReportTest(unittest.TestCase):
    def test_fallback_reasons(self):
        start = dict(gzipFallbacksTotal=0, zlibFallbacksTotal=0)
        self.assertEqual(fallback_details(start, start), "")
        old = dict(start, gzipFallbacksTotal=34)
        self.assertEqual(fallback_details(start, old), "  gzipUnclassified=34")
        new = dict(start, zlibFallbacksTotal=3, zlibRejectedTotal=0, zlibTimeoutTotal=1,
                   zlibInterruptedTotal=2, zlibWorkerFailureTotal=0)
        self.assertEqual(fallback_details(start, new), "  zlibInterrupted=2  zlibTimeout=1")
        self.assertEqual(fallback_details(new, dict(new, zlibFallbacksTotal=4, zlibWorkerFailureTotal=1)),
                         "  zlibWorkerFailure=1")
        for a, b in [(old, start), (new, start), (start, dict(new, zlibInterruptedTotal=-1)),
                     (start, dict(new, zlibFallbacksTotal=4)), (start, dict(old, gzipRejectedTotal=34))]:
            with self.assertRaises(ValueError):
                fallback_details(a, b)

    def test_intervals(self):
        for n in (1, 2, 3, 4):
            a, b = snapshots(n)
            if n == 1:
                b.update(workerNs=1100, multiNs=1000, overlapNs=1060)
            for total in range(1100 if n == 1 else 1120, 1101 + (n - 1) * 20):
                b["workerNs"] = total
                peak, diff = activity(a, b, n)
                self.assertEqual((peak, diff["workerNs"]), (n, total - 1000))
                row = activity_row(a, b, n)
                self.assertIn(f"avgWhileBusy={(total - 1000) / 100:.3f}", row)
                self.assertIn("meanQueueUs=0.20", row)

    def test_overlap_excludes_double_counting(self):
        a, b = snapshots()
        for k in ("busyNs", "multiNs", "jointNs", "overlapNs", "workerNs", "producerNs"):
            b[k] = a[k] + (b[k] - a[k]) * 1000000
        row = activity_row(a, b, 2)
        self.assertIn("bothMs=8.00 overlapPctOfBusy=72.00", row)
        for union, both in ((60, 20), (80, 0)):
            b["overlapNs"] = a["overlapNs"] + union * 1000000
            row = activity_row(a, b, 2)
            self.assertIn(f"bothMs={both:.2f} overlapPctOfBusy={union:.2f}", row)

    def test_inconsistent(self):
        a, b = snapshots()
        for key, value in [("point", "ready"), ("compressionPeak", 3), ("compressionPeak", 1),
                           ("gzipWorkers", 1), ("compressionJobs", 1000), ("queuedNs", 999),
                           ("workerNs", 1119), ("workerNs", 1121), ("overlapNs", 1059),
                           ("overlapNs", 1081), ("producerNs", 1059), ("busyNs", 1000)]:
            with self.assertRaises(ValueError):
                activity(a, {**b, key: value}, 2)
        with self.assertRaises(ValueError):
            activity(b, a, 2)


if __name__ == "__main__":
    unittest.main()
