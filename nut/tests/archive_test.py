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


if __name__ == "__main__":
    unittest.main()
