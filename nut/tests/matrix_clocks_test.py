from collections import Counter
import unittest

import matrix_clocks as clocks


class TestLoadedClocks(unittest.TestCase):
    def test_transition_durations(self):
        count, missing = clocks.inactive_ticks()
        self.assertEqual(count, 36000)
        self.assertEqual(missing, [1200]*32 + [6000]*32 + [14400]*64 + [22800]*128)
        count, missing = clocks.inactive_ticks(True)
        self.assertEqual(count, 16000)
        self.assertEqual(Counter(missing), {800: 32, 3600: 32, 5600: 192})

    def test_both_world_clocks(self):
        a = {b"Time": 1000, b"DayTime": 1200300}
        b = {k: v+700 for k, v in a.items()}
        clocks.elapsed(a, b, 700)
        for k in b:
            with self.assertRaises(ValueError):
                clocks.elapsed(a, {**b, k: b[k]-1}, 700)

    def test_configuration_and_nbt_share_counters(self):
        cfg = "I:dimId=1100\n  S:worldTime=981\nI:rainTime=42\nI:thunderTime=680\nB:cloudsEnabled=true\n"
        info = {b"DayTime": 981, b"rainTime": 42, b"thunderTime": 680}
        original = clocks.properties(cfg, 1100, info)
        changed = {**info, b"DayTime": 999}
        self.assertEqual(original, clocks.properties(cfg.replace("981", "999"), 1100, changed))
        self.assertNotEqual(original, clocks.properties(cfg.replace("true", "false"), 1100, info))
        for s in (cfg.replace("1100", "1101"), cfg.replace("42", "44"), cfg + "I:rainTime=42",
                  cfg.replace("981", "982"), cfg.replace("I:thunderTime", "I:missing")):
            with self.subTest(cfg=s), self.assertRaises(ValueError):
                clocks.properties(s, 1100, info)


if __name__ == "__main__":
    unittest.main()
