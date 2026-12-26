import unittest
from report_matrix_jfr import classify, locate, releases, symbol


class TestIntervals(unittest.TestCase):
    def test_runnable_and_sleeping(self):
        starts = [i * 50_000_000 for i in range(800)]
        duration = [10_000_000] * len(starts)
        windows = [{"stage": "setup"}, {"stage": "anchor.256"}]
        probes = {0: "firstRelease"}
        at = lambda t, role="main": locate(starts, duration, windows, probes, t, role)
        self.assertIsNone(at(-1))
        self.assertEqual(at(0), (1, "setup", "firstRelease", True))
        self.assertIsNone(at(starts[1]))
        self.assertIsNone(at(starts[400] + duration[400]))
        self.assertEqual(at(starts[400] + duration[400], "io"), (2, "anchor.256", "normal", True))
        self.assertEqual(at(starts[400] + 5_000_000), (2, "anchor.256", "normal", False))
        self.assertEqual(at(starts[-1]), (2, "anchor.256", "save", True))
        self.assertIsNone(at(starts[-1] + duration[-1], "io"))

    def test_period_and_type(self):
        self.assertEqual(classify("FileWrite", "io", "save", "level", "")[1], "level")
        with self.assertRaises(ValueError):
            classify("FileWrite", "io", "save", "arbitrary", "")
        for trace, expected in (("FileDispatcherImpl.force0 WorldDataSaver", "metadataForce"),
                                ("RandomAccessFile.readInt RegionFile.<init>", "openReadInt")):
            self.assertEqual(classify("NativeMethodSample", "io", "firstRelease", "-", trace)[0], expected)
        self.assertEqual(classify("ExecutionSample", "main", "save", "-",
                                  "RegistryBatch$Order.matches")[0], "compare")
        self.assertEqual(classify("JavaMonitorEnter", "main", "normal", "-",
                                  "RegionFileCache.func_0")[1], "RegionFileCache")

    def test_prepare_releases(self):
        text = "".join(f"NutMatrix preparing stage={s} start=0 tick={t}\n"
                       for s, t in [("empty.0", 2001), ("fixedIdle.32", 4401), ("scaledIdle.64", 10401)])
        entries = releases(text)
        self.assertEqual(sorted(k for k, v in entries.items() if v == "firstRelease"), [2000, 4400, 10400])
        self.assertEqual(len(entries), 3 * 128)
        with self.assertRaises(ValueError):
            releases(text + text)
        with self.assertRaises(ValueError):
            releases("")

    def test_exported_symbols(self):
        self.assertEqual(symbol("[Ljava.lang.Object;"), "java.lang.Object[]")
        self.assertEqual(symbol("[[I"), "[[I")
        self.assertEqual(symbol("net.minecraft.World$$Lambda/0xffffffff.run"), "net.minecraft.World$$Lambda.run")
        for value in ("not.a.retained.name", "java.util.@", "gregtech.bad#path", "java." + "a" * 240):
            self.assertEqual(symbol(value), "other")


if __name__ == "__main__":
    unittest.main()
