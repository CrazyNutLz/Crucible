"""Exercise the local archive settings guard without writing any files."""
import unittest
from archive_lab import check_profile


class ProfileTest(unittest.TestCase):
    def setUp(self):
        self.data = b"# synthetic flags\n-Dnut.gzipWorkers=2\n-Dnut.packItemData=true\n"
        self.run = {"flags": ["-Dnut.lab.dimensions=8", "-Dnut.packItemData=true", "-Dnut.gzipWorkers=2",
                              "-Xlog:gc=info:file=gc-test.log"]}

    def test_exact(self):
        self.assertEqual(check_profile(self.data, self.run), 2)

    def test_forbid(self):
        for bad in (b"", self.data.replace(b"=2", b"=0"), self.data.replace(b"-Dnut.gzipWorkers=2", b""),
                    self.data + b"-Dnut.gzipWorkers=2", self.data + b"-Dnut.gzipWorkers=3",
                    self.data + b"-Dnut.lab.dimensions=8", self.data + b"@other",
                    self.data + b"-Dnut.extraFlag=true", self.data + b"-Xmx2g"):
            with self.assertRaises(ValueError):
                check_profile(bad, self.run)
        self.run["flags"].append("-Dnut.packItemData=false")
        with self.assertRaises(ValueError):
            check_profile(self.data, self.run)


class IntegrityTest(unittest.TestCase):
    @staticmethod
    def package(files):
        import io
        import zipfile
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as archive:
            for name, value in files.items():
                archive.writestr(name, value)
        return stream.getvalue()

    def setUp(self):
        from archive_lab import NOTES, PROFILE_FILES
        self.build = "1.2.0-dev-abcd123"
        self.jar = f"Crucible-1.7.10-nut-{self.build}-server.jar"
        self.files = {"nut/" + name: b"test" for name in NOTES + PROFILE_FILES}
        self.files["REVISION.txt"] = ("Core " + "abcd123" + "0" * 33 + "\nNotes " + "1" * 40 + "\nLab\n").encode()
        self.files[self.jar] = self.core(self.build)

    def core(self, version, suffix="0", branch="nut/core-1.2"):
        text = ("Implementation-Version: 1.7.10-nut-" + version
                + "\nThermos-Git-Hash: abcd123" + suffix * 33 + "\nThermos-Git-Branch: " + branch
                + "\nMain-Class: cpw.mods.fml.relauncher.ServerLaunchWrapper\n")
        return self.package({"META-INF/MANIFEST.MF": text, "io/github/crucible/nut/TickWindow.class": b"x"})

    def verify(self, files, extra=b""):
        from archive_lab import sha
        from verify_archive import contents
        entries = "".join(sha(v) + "  " + k + "\n" for k, v in files.items()).encode() + extra
        return contents(self.package({**files, "SHA256SUMS.txt": entries}), self.build)

    def test_allowed(self):
        files, jar = self.verify(self.files)
        self.assertEqual((files, jar), (self.files, self.jar))

    def test_stage_13(self):
        from archive_lab import layout, NOTES_13, PROFILE_13
        self.build = "1.3.0-dev-abcd123"
        self.jar = f"Crucible-1.7.10-nut-{self.build}-server.jar"
        self.assertEqual(layout(self.build), ("nut/core-1.3", NOTES_13, PROFILE_13))
        base = {"nut/" + name: b"test" for name in NOTES_13}
        base[self.jar] = self.core(self.build, branch="nut/core-1.3")
        base["REVISION.txt"] = self.files["REVISION.txt"]
        self.assertEqual(self.verify(base), (base, self.jar))
        complete = {**base, **{"nut/" + key: b"settings" for key in PROFILE_13}}
        self.assertEqual(self.verify(complete), (complete, self.jar))
        for key in ("nut/1.3研发记录.md", "nut/1.3验证记录.md", "nut/1.3阶段报告.md",
                    "nut/isolated-1.2.jvmargs", "nut/isolated-1.3.jvmargs"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify({name: data for name, data in complete.items() if name != key})
        for extra in ({self.jar: self.core(self.build)}, {"nut/secret.yml": b"private"},
                      {"nut/ordinary.jfr": b"trace"}, {"nut/1.3隔离测试索引.md": b"private"}):
            with self.assertRaises(ValueError):
                self.verify({**complete, **extra})
        for unsupported in ("1.4.0-dev-abcd123", "1.3.0-dev-xxxxxxx", "1.3.0-dev-abc", "../1.3.0-dev-abcd123"):
            with self.assertRaises(ValueError):
                layout(unsupported)

    def test_reject(self):
        from archive_lab import sha
        for key in ("nut/1.2阶段报告.md", "nut/isolated-1.2.jvmargs", "REVISION.txt", self.jar):
            with self.assertRaises(ValueError):
                self.verify({name: data for name, data in self.files.items() if name != key})
        # Deliberately recalculate the internal checksums for each bad package.
        for change in ({"../extra": b"x"}, {"console.txt": b"x"}, {"World/level.dat": b"x"},
                       {self.jar: self.core("1.2.0-dev-ff00112")}, {self.jar: self.core(self.build, "1")},
                       {self.jar: self.core(self.build, branch="HEAD")},
                       {"REVISION.txt": self.files["REVISION.txt"].replace(b"abcd123", b"0001122")}):
            with self.assertRaises(ValueError):
                self.verify({**self.files, **change})
        duplicate = sha(self.files[self.jar]) + "  " + self.jar
        with self.assertRaises(ValueError):
            self.verify(self.files, duplicate.encode())


if __name__ == "__main__":
    unittest.main()
