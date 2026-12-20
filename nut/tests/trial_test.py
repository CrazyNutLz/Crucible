from contextlib import redirect_stdout
import io
import unittest

from report_trial import arm, verify


class TrialTest(unittest.TestCase):
    def setUp(self):
        self.seed = 13
        self.text = ""
        for window in (1, 2):
            end = 175 * window
            n = sum(arm(i, self.seed) for i in range(end - 175, end - 1))
            self.text += "[NutSave] merged=true complete=true\n"
            self.text += f"[NutTrial] feature=control seed=13 window={window} lastTick={end}"
            for key, count in (("a", 174 - n), ("b", n)):
                self.text += f" {key}Count={count} {key}Ns={count * 1000000}"
                self.text += "".join(f" {key}{f}Ns=1000000" for f in ("Median", "P95", "P99", "Max"))
            self.text += ("\n[NutTick] ticks=175 meanMs=1 peakMs=1 ordinary=174 ordinaryMs=1 medianMs=1"
                          " p95Ms=1 p99Ms=1 saves=1 saveTickMs=1 ordinaryPeakMs=1 over50=0 over100=0"
                          " over1000=0 excessMs=0\n")
            self.text += f"NutProbe round={window} events=20 unique=20\n"

    def test_complement(self):
        for i in range(1600):
            self.assertNotEqual(arm(i, 123), arm(i, -123))
            if i % 80 < 40:
                self.assertNotEqual(arm(i, 123), arm(i + 40, 123))

    def test_reporting(self):
        with redirect_stdout(io.StringIO()):
            self.assertEqual(len(verify(self.text, "control", self.seed, 175, 2)), 2)
        for key in ("seed", "aCount", "bCount", "aNs", "window", "lastTick", "bMaxNs", "aP99Ns"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify(self.text.replace(key + "=", key + "=9", 1), "control", self.seed, 175, 2)


if __name__ == "__main__":
    unittest.main()
