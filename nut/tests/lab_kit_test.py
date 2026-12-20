"""Only disposable stand-ins are used by these integrity tests."""
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
import zipfile

from lab_kit import LabKit


class KitTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.build = Path(temp.name).resolve()
        self.libs = self.build / "seed"
        self.libs.mkdir()
        (self.libs / "api.jar").write_bytes(b"seed")
        data = BytesIO()
        with zipfile.ZipFile(data, "w") as archive:
            archive.writestr("mods/one.jar", b"one")
            archive.writestr("mods/two.jar", b"two")
            archive.writestr("libraries/api.jar", b"old")
            archive.writestr("config/not-borrowed.cfg", b"private")
        self.z = zipfile.ZipFile(data)
        self.addCleanup(self.z.close)

    def fresh(self, name):
        folder = self.build / ("nut-pack-" + name)
        folder.mkdir()
        (folder / ".isolated").write_text("1")
        return folder

    def start(self, name):
        kit = LabKit(self.build, self.fresh(name), "series")
        kit.install(self.z, self.libs)
        return kit

    def test_roundtrip(self):
        first = self.start("first")
        self.assertEqual(len(first.files), 3)
        self.assertEqual((first.folder / "libraries/api.jar").read_bytes(), b"seed")
        self.assertFalse((first.folder / "config").exists())
        (first.folder / "mods/dynamic.jar").write_bytes(b"extra")
        (first.folder / "World").mkdir()
        with self.assertRaises(ValueError):
            self.start("busy")
        first.finish()
        with self.assertRaises(ValueError):
            LabKit(self.build, first.folder, "other")
        other = self.start("next")
        self.assertEqual((other.folder / "mods/one.jar").read_bytes(), b"one")
        self.assertFalse((other.folder / "mods/dynamic.jar").exists())
        self.assertTrue((first.folder / "mods/dynamic.jar").is_file())
        self.assertFalse((other.folder / "World").exists())
        other.finish()
        self.assertEqual((self.libs / "api.jar").read_bytes(), b"seed")

    def test_tampering_keeps_install(self):
        kit = self.start("first")
        (kit.folder / "mods/two.jar").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            kit.finish()
        self.assertTrue((kit.folder / "mods/one.jar").is_file())
        self.assertFalse(kit.ready.exists())

    def test_tampering_in_pool(self):
        kit = self.start("first")
        kit.finish()
        (kit.pool / "mods/two.jar").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            self.start("bad")
        self.assertFalse((self.build / "nut-pack-bad/mods/one.jar").exists())

    def test_changed_seed(self):
        self.start("first").finish()
        (self.libs / "api.jar").write_bytes(b"new")
        with self.assertRaises(ValueError):
            self.start("bad")

    def test_path_guard(self):
        folder = self.fresh("first")
        for name in ("../", "..", "", "/outside", "abc.txt", "a" * 25):
            with self.assertRaises(ValueError):
                LabKit(self.build, folder, name)
        (folder / ".passed").write_text("1")
        with self.assertRaises(ValueError):
            LabKit(self.build, folder, "test")


if __name__ == "__main__":
    unittest.main()
