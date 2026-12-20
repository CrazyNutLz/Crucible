from contextlib import redirect_stdout
import io
import unittest

from report_trial import arm, combine, effects, verify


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

    def test_pairing(self):
        def row(n, seed, original, changed, feature="smallEntityQueries"):
            times = dict(aCount=n, bCount=5 - n, aNs=n * original * 1000000, bNs=(5 - n) * changed * 1000000,
                         aBytes=n * original * 80, bBytes=(5 - n) * changed * 40)
            return dict(window=1, lastTick=6, seed=seed, feature=feature, **times)
        a = ("key1", [row(3, 5, 2, 1)])
        b = ("key1", [row(2, -5, 1, 2)])
        control = ("key1", [row(3, 5, 1, 1, "control")])
        self.assertEqual(combine([a, b]), combine([a, b, control]))
        self.assertEqual(effects(combine([a, b]), "Ns"), ([5, 5], 1.6, 1.6, [0.0]))
        self.assertEqual(effects(combine([a, b]), "Bytes"), ([5, 5], 128, 64, [-64]))
        for bad in ([a], [a, a], [a, control], [a, ("key2", b[1])],
                    [a, ("key1", [row(3, -5, 1, 1)])], [a, ("key1", [row(2, -4, 1, 1)])],
                    [a, ("key1", [row(2, -5, 1, 1, "tileCursor")])],
                    [a, b, a], [a, b, ("key1", [row(2, 7, 1, 1, "control")])]):
            with self.assertRaises(ValueError):
                combine(bad)

    def test_complement(self):
        for i in range(1600):
            self.assertNotEqual(arm(i, 123), arm(i, -123))
            if i % 80 < 40:
                self.assertNotEqual(arm(i, 123), arm(i + 40, 123))

    def test_allocation_samples(self):
        import re
        data = re.sub(r"([ab])Count=(\d+)", lambda m:
                      f"{m[0]} {m[1]}Bytes={int(m[2]) * 64} {m[1]}MedianBytes=64"
                      f" {m[1]}P95Bytes=64 {m[1]}MaxBytes=64", self.text)
        with redirect_stdout(io.StringIO()):
            self.assertEqual(len(verify(data, "control", self.seed, 175, 2, True)), 2)
        with self.assertRaises(ValueError):
            verify(data, "control", self.seed, 175, 2)
        with self.assertRaises(ValueError):
            verify(self.text, "control", self.seed, 175, 2, True)
        for key in ("aBytes", "aMedianBytes", "bP95Bytes", "bMaxBytes"):
            for changed in ("=", "=9999999", "Missing="):
                raw = re.sub(key + r"=\d+", key + changed + "0", data, count=1)
                with self.subTest(key=key, changed=changed), self.assertRaises(ValueError):
                    verify(raw, "control", self.seed, 175, 2, True)

    def test_reporting(self):
        with redirect_stdout(io.StringIO()):
            self.assertEqual(len(verify(self.text, "control", self.seed, 175, 2)), 2)
        for key in ("seed", "aCount", "bCount", "aNs", "window", "lastTick", "bMaxNs", "aP99Ns"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify(self.text.replace(key + "=", key + "=9", 1), "control", self.seed, 175, 2)


if __name__ == "__main__":
    unittest.main()
