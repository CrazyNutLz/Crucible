"""Synthetic NBT comparisons, including a change invisible to ordinary numeric equality."""
import gzip
from pathlib import Path
import struct
import unittest
import zlib

from report_regions import differences, validate_slots


def fixture(stamp=11, y=0, kind=1, codec=2):
    # Sections contains a single compound. Use either a byte or a short for Y.
    section = bytes([kind]) + b"\x00\x01Y" + y.to_bytes(kind, "big") + b"\x00"
    data = (b"\x0a\x00\x00\x0a\x00\x05Level\x09\x00\x08Sections\x0a\x00\x00\x00\x01" + section
            + b"\x04\x00\x0aLastUpdate" + struct.pack(">q", stamp) + b"\x00\x00")
    return bytes([codec]) + (gzip.compress(data, mtime=0) if codec == 1 else zlib.compress(data))


class SectionTest(unittest.TestCase):
    def test_wire_and_semantics(self):
        original = fixture()
        self.assertEqual(differences(original, original, "r", 0), ("wire", set()))
        self.assertEqual(differences(original, fixture(codec=1), "r", 0), ("encoding", set()))
        self.assertEqual(differences(original, fixture(12), "r", 0), ("nonsection", {b"LastUpdate"}))
        for changed in (fixture(kind=2), fixture(y=1), original + b"x", original[:-1], b"\x03" + original[1:]):
            with self.assertRaises((ValueError, zlib.error)):
                differences(original, changed, "r", 0)

    def test_positions(self):
        path = Path("DIM1/region/r.0.0.mca")
        seed = {(path, 0)}
        a, b = seed | {(path, 1)}, seed | {(path, 32)}
        self.assertEqual(validate_slots(seed, a, b), [1, 1])
        self.assertEqual(validate_slots(seed, a, a), [0, 0])
        for x, y in ((set(), seed), (seed, b), (a, seed | {(Path("region/r.0.0.mca"), 1)}),
                     (a | {(path, 2)}, b | {(path, 3)})):
            with self.assertRaises(ValueError):
                validate_slots(seed, x, y)


if __name__ == "__main__":
    unittest.main()
