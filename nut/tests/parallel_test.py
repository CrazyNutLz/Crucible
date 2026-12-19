"""Exercise counterfactual timing bounds without a server or a world file."""
import unittest

from report_parallel import analyze


def window(n):
    timings = []
    for key in ("world", "tick", "tile"):
        timings.append(f"{key}Ns=100 {key}Floor2Ns=50 {key}Floor4Ns=25 {key}Floor8Ns=20 {key}Replay4Ns=37")
    return (f"[NutTick] ticks=100 meanMs=2.5000\n"
            f"[Nut-Profile/INFO] [NutProfile] window={n} ticks=100 lastTick={n*100} worlds=800 droppedWindows=0 "
            + " ".join(timings) + "\n"
            f"[Nut-Profile/INFO] [NutProfile] window={n} dim=5 worldNs=20 tickNs=20 tileNs=20\n")


class ParallelTest(unittest.TestCase):
    def test_skip(self):
        rows = analyze(window(1) + window(2), skip=1, expected=2)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["world"], (100, 50, 25, 20, 37))
        self.assertEqual(rows[0]["nanos"], 250000000)

    def test_reject(self):
        for old, new in [("worldFloor4Ns=25", "worldFloor4Ns=24"),
                         ("tickReplay4Ns=37", "tickReplay4Ns=12"),
                         ("tileNs=20", "tileNs=51"),
                         ("lastTick=100", "lastTick=99"),
                         ("droppedWindows=0", "droppedWindows=1")]:
            with self.assertRaises(RuntimeError):
                analyze(window(1).replace(old, new))
        with self.assertRaises(RuntimeError):
            analyze(window(1), expected=2)


if __name__ == "__main__":
    unittest.main()
