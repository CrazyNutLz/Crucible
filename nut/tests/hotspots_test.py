import datetime
import unittest

from report_hotspots import bounds, check_filters


class HotBoundsTest(unittest.TestCase):
    def setUp(self):
        self.end = int(datetime.datetime(2025, 1, 2, 0, 0, 30, 250000).timestamp() * 1000)
        self.text = ("[23:58:30] [Server thread/INFO] NutProbe ready seed=false\n"
                     "[23:59:30] [Server thread/INFO] NutProbe round=1 events=70\n"
                     "[00:00:29] [Server thread/INFO] NutProbe round=2 events=70\n"
                     f"NutProbe checkpoint ms={self.end}\n")

    def test_exact_type_filter(self):
        for kind in ("", "net.minecraft.world.ChunkPosition", "java.util.HashMap$Node", "[I", "[[Ljava.lang.Object;"):
            check_filters(20, "TileEntityHopper", kind)
        for kind in ("x|y", "ab*cd", "java.util.Map ", "[", "[Lbad", "x\n"):
            with self.assertRaises(ValueError):
                check_filters(20, "", kind)

    def test_midnight_and_partial_seconds(self):
        for skip, elapsed in ((0, 119250), (1, 59250), (2, 250)):
            self.assertEqual(bounds(self.text, skip), (self.end - elapsed, self.end))

    def test_last_included_round(self):
        self.assertEqual(bounds(self.text, 1, 2), (self.end - 59250, self.end - 1250))
        self.assertEqual(bounds(self.text, 0, 1), (self.end - 119250, self.end - 60250))
        for stop in (-1, 0, 1, 3):
            with self.assertRaises(ValueError):
                bounds(self.text, 1, stop)
        for text in (self.text.replace("00:00:29", "23:59:31"), self.text.replace("00:00:29", "23:59:15"),
                     self.text + "[00:00:28] NutProbe round=2 events=70"):
            with self.assertRaises(ValueError):
                bounds(text, 1, 2)

    def test_unmatched_windows(self):
        for text, skip in ((self.text, -1), (self.text, 3), (self.text + self.text, 1),
                           (self.text.replace("round=1", "round=10"), 1),
                           (self.text.replace("23:59:30", "00:00:30"), 1),
                           (self.text.replace("23:59:30", "13:59:30"), 1)):
            with self.assertRaises(ValueError):
                bounds(text, skip)


if __name__ == "__main__":
    unittest.main()
