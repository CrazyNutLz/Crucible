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
        selected = {k: recommended for k, default, recommended in rows}
        for k, v in guard.RC2_RECOMMENDED.items():
            self.assertEqual(v, selected[k], k)
        current = (ROOT / "nut/rc14c/参数与启停.md").read_text("utf8")
        overrides = re.findall(r"^\| `nut\.([A-Za-z0-9.]+)` \|([^|]+)\|([^|]+)\|", current, re.M)
        self.assertEqual({k for k, _, _ in overrides}, guard.RC3_TOGGLE)
        self.assertEqual(len(overrides), len(guard.RC3_TOGGLE))
        rows = [r for r in rows if r[0] not in guard.RC3_TOGGLE] + overrides
        daily = (ROOT / "nut/rc15/参数与启停.md").read_text("utf8")
        additions = re.findall(r"^\| `nut\.([A-Za-z0-9.]+)` \|([^|]+)\|([^|]+)\|", daily, re.M)
        self.assertEqual({k for k, _, _ in additions}, guard.RC15_TOGGLE)
        self.assertTrue(all(default == "false" and recommended == "true"
                            for _, default, recommended in additions))
        rows += additions
        self.assertEqual(len(rows), len(flags))
        self.assertEqual({("nut." + row[0]).encode() for row in rows}, flags)
        selected = {k: recommended for k, default, recommended in rows}
        for k, v in guard.RC3_RECOMMENDED.items():
            self.assertEqual(v, selected[k], k)

    def test_rc15_scope(self):
        profile = args(guard.RC15_RECOMMENDED)
        self.assertEqual((guard.RC15_RECOMMENDED, 7), guard.validate_profile(profile, rc15=True))
        for version in ({}, dict(rc2=True), dict(rc3=True), dict(rc15=True, rc3=True)):
            with self.assertRaises(ValueError):
                guard.validate_profile(profile, **version)
        for k in guard.RC15_TOGGLE:
            line = ("-Dnut." + k + "=true\n").encode()
            self.assertEqual(profile.count(line), 1)
            disabled = profile.replace(line, line.replace(b"true", b"false"))
            self.assertEqual(guard.validate_profile(disabled, rc15=True)[0][k], "false")
            for bad in (b"", line * 2, line.replace(b"true", b"1")):
                with self.assertRaises(ValueError):
                    guard.validate_profile(profile.replace(line, bad), rc15=True)

    def test_rc3_scope(self):
        profile = args(guard.RC3_RECOMMENDED)
        self.assertEqual((guard.RC3_RECOMMENDED, 7), guard.validate_profile(profile, rc3=True))
        for version in ({}, dict(rc2=True), dict(rc2=True, rc3=True)):
            with self.assertRaises(ValueError):
                guard.validate_profile(profile, **version)
        with self.assertRaises(ValueError):
            guard.validate_profile(args(guard.RC2_RECOMMENDED), rc3=True)
        for key in guard.RC3_TOGGLE:
            line = ("-Dnut." + key + "=true\n").encode()
            self.assertEqual(profile.count(line), 1)
            self.assertEqual(guard.validate_profile(profile.replace(line, line.replace(b"true", b"false")),
                                                   rc3=True)[0][key], "false")
            for bad in (b"", line * 2, line.replace(b"true", b"1")):
                with self.assertRaises(ValueError):
                    guard.validate_profile(profile.replace(line, bad), rc3=True)
        for key in ("carryRegistry", "packUnloadLists", "packetSingles", "directRegistryCheck", "chunkSlots"):
            with self.assertRaises(ValueError):
                guard.validate_profile(args({**guard.RC3_RECOMMENDED, key: "true"}), rc3=True)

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
