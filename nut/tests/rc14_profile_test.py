import importlib.util
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
RC = ROOT / "nut/rc14"
_spec = importlib.util.spec_from_file_location("nut_rc14_guard", RC / "profile_guard.py")
guard = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(guard)


def args(values=None):
    props = {**guard.RECOMMENDED, **(values or {})}
    lines = list(guard.JVM_BASE) + ["-Dnut." + k + "=" + v for k, v in props.items()]
    return ("\n".join([*lines, "-Dpdp.historyDays=7", ""])).encode("ascii")


class Profile(unittest.TestCase):
    def test_inventory(self):
        flags = set()
        for source in ("src/main/java", "forge/src/main/java", "patches"):
            for f in (ROOT / source).rglob("*.java.patch" if source == "patches" else "*.java"):
                flags.update(re.findall(rb'"(nut\.[A-Za-z0-9.]+)"', f.read_bytes()))
        doc = (RC / "参数与启停.md").read_text("utf8")
        rows = re.findall(r"^\| \x60nut\.([A-Za-z0-9.]+)\x60 \|([^|]+)\|([^|]+)\|", doc, re.M)
        self.assertEqual(len(rows), 73)
        extra = (ROOT / "nut/rc14b/参数与启停.md").read_text("utf8")
        delta = re.findall(r"^\| \x60nut\.([A-Za-z0-9.]+)\x60 \|([^|]+)\|([^|]+)\|", extra, re.M)
        self.assertEqual(len(delta), 3)
        rows += delta
        self.assertEqual(len(rows), len(flags))
        self.assertEqual({("nut." + row[0]).encode() for row in rows}, flags)
        selected = {k: recommended for k, default, recommended in rows}
        for k, v in guard.RC2_RECOMMENDED.items():
            self.assertEqual(v, selected[k], k)

    def test_rc2_scope(self):
        with self.assertRaises(ValueError):
            guard.validate_profile(args(), rc2=True)
        with self.assertRaises(ValueError):
            guard.validate_profile(args(guard.RC2_RECOMMENDED))
        for value in ("true", "false"):
            data = args(dict(guard.RC2_RECOMMENDED, stallWatch=value, singleChunkStep=value))
            self.assertEqual(guard.validate_profile(data, rc2=True)[0]["singleChunkStep"], value)
            self.assertEqual(guard.validate_profile(data, rc2=True)[0]["stallWatch"], value)
            for line in data.splitlines(keepends=True):
                with self.assertRaises(ValueError):
                    guard.validate_profile(data.replace(line, b""), rc2=True)
        for n in ("0", "30", "60"):
            guard.validate_profile(args(dict(guard.RC2_RECOMMENDED, hotSampleSeconds=n)), rc2=True)
        for key, value in (("singleChunkStep", "1"), ("stallWatch", "1"), ("stallWatch", "off"), ("hotSampleSeconds", "2"),
                           ("hotSampleSeconds", "true"), ("hotSampleSeconds", "005"), ("lab.trial", "true"),
                           ("saveEnergyCells", "false"), ("packetWorkers", "1")):
            with self.assertRaises(ValueError):
                guard.validate_profile(args({**guard.RC2_RECOMMENDED, key: value}), rc2=True)

    def test_profile_variants(self):
        for data in (args(), args().replace(b"\n", b"\r\n")):
            self.assertEqual((guard.RECOMMENDED, 7), guard.validate_profile(data))
        for key in guard.TOGGLE:
            for value in ("true", "false"):
                opts, _ = guard.validate_profile(args({key: value}))
                self.assertEqual(opts[key], value)
        guard.validate_profile(args(dict(sparseChunks="false", bulkRegionHeaders="false",
                                         gzipWorkers="0", parallelChunks="false", packItemData="false",
                                         unloadDelayTicks="0", tickHistory="false", tickReport="0")))
        guard.validate_profile(args(dict(profileTicks="1200", profilePositions="8192", profileTop="12",
                                         profileGT="true", profileStride="32", listenerStride="64")))

    def test_blocked_settings(self):
        for key, value in (("lab.trial", "true"), ("ignored", "false"), ("profileTicks", "01200"),
                           ("profileTop", "33"), ("listenerStride", "3"), ("profilePositions", "32"),
                           ("profileStride", "0"), ("packetWorkers", "1"), ("tickReport", "0"),
                           ("unloadDelayTicks", "1200"), ("saveEnergyCells", "false"),
                           ("gzipWorkers", "0"), ("gzipWorkers", "4"), ("rangeChecks", "true"),
                           ("stageRegionWrites", "true"), ("mergeShutdownConfigs", "true"),
                           ("sparseChunks", "True"), ("magicTreeGuard", "false")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                guard.validate_profile(args({key: value}))

    def test_line_integrity(self):
        data = args()
        for bad in (b"@args\n", b"-Dnut.sparseChunks=false\n", b"-Dpdp.historyDays=1\n", b"-Xmx8G\n",
                    b"\xef\xbb\xbf", b"-Dnut.extra=-1", b"\t", b"\0", b"\r", b"#" * 8193):
            with self.assertRaises(ValueError):
                guard.validate_profile(data + bad)
        for line in data.splitlines(keepends=True):
            with self.subTest(removed=line), self.assertRaises(ValueError):
                guard.validate_profile(data.replace(line, b""))


if __name__ == "__main__":
    unittest.main()
