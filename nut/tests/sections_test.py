"""Synthetic NBT comparisons, including a change invisible to ordinary numeric equality."""
from collections import Counter
import gzip
from pathlib import Path
import struct
import unittest
import zlib

from report_regions import diagnose_sections, differences, validate_slots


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

    def test_explain_mismatch(self):
        def section(y):
            return {b"Y": y, b"Blocks": bytearray(4096), b"Data": bytearray(2048)}
        a, b = section(1), section(1)
        a[b"Blocks"][17], b[b"Blocks"][17] = 3, 2
        a[b"Data"][8] = 128
        counts = Counter()
        p = Path("PERSONAL_DIM_1100/region/r.0.0.mca")
        diagnose_sections({b"Sections": [a, section(3)]}, {b"Sections": [b]}, p, counts)
        self.assertEqual(counts["private", "chunks"], 1)
        self.assertEqual(counts["private", "unmatched section heights"], 1)
        self.assertEqual(counts["private", "block/meta", (3, 8), (2, 0)], 1)
        self.assertEqual(sum(counts.values()), 3)

    def test_positions(self):
        path = Path("DIM1/region/r.0.0.mca")
        seed = {(path, 0)}
        a, b = seed | {(path, 1)}, seed | {(path, 32)}
        self.assertEqual(validate_slots(seed, a, b), [1, 1])
        self.assertEqual(validate_slots(seed, a, a), [0, 0])
        self.assertEqual(validate_slots(seed, a, seed, collect=True), [1, 0])
        for x, y in ((set(), seed), (seed, b), (a, seed | {(Path("region/r.0.0.mca"), 1)}),
                     (a | {(path, 2)}, b | {(path, 3)})):
            with self.assertRaises(ValueError):
                validate_slots(seed, x, y)


if __name__ == "__main__":
    unittest.main()
