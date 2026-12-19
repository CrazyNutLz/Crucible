"""Distinguish runtime fields from real drift and malformed industrial NBT."""
import struct
import unittest

from compare_industry import MachineTags, validated_bytes


STATE = {"blast": 140, "completed": 0, "blastStep": 1026}


def numeric(kind, field, value, **extra):
    t = MachineTags.Tile({b"id": kind, field: value, **{k.encode(): v for k, v in extra.items()}})
    t.encoded = b"\x03" + struct.pack(">H", len(field)) + field + struct.pack(">i", value) + b"\x00"
    return t


def anchor(most, least):
    t = MachineTags.Tile({b"id": b"RCAdminAnchorTile", b"uuid": {b"most": most, b"least": least}})
    t.encoded = (b"\x0a\x00\x04uuid\x04\x00\x04most" + struct.pack(">q", most)
                 + b"\x04\x00\x05least" + struct.pack(">q", least) + b"\x00\x00")
    return t


class IndustrialBytesTest(unittest.TestCase):
    def test_idle_phase(self):
        def hopper(cd, elapsed):
            h = numeric(b"Hopper", b"TransferCooldown", cd)
            return validated_bytes(h, elapsed, STATE, set())
        self.assertEqual(hopper(2, 15), hopper(6, 19))
        for age in range(-16, 17):
            for cd in range(1, 9):
                self.assertEqual(hopper(cd, age), hopper(cd, age + 8))
                self.assertNotEqual(hopper(cd, age), hopper(cd, age + 1))
        for invalid in (-1, 0, 9):
            with self.assertRaises(ValueError):
                hopper(invalid, 0)

    def test_step(self):
        def blast(value, age):
            t = numeric(b"BaseMetaTileEntity", b"mProgresstime", value, mID=140, mMaxProgresstime=7200)
            return validated_bytes(t, age, STATE, set())
        self.assertEqual(blast(1041, 15), blast(1045, 19))
        for wrong in (14, 16, -15):
            with self.assertRaises(ValueError):
                blast(1041, wrong)
        gt = numeric(b"BaseMetaTileEntity", b"mProgresstime", 0, mID=140)
        self.assertEqual(validated_bytes(gt, 400, {**STATE, "completed": 16}, set()), (gt.encoded, "exact"))

    def test_uuid_only(self):
        seen = set()
        a = anchor(16384, -2**63)
        b = anchor(16385, -2**63 + 1)
        self.assertEqual(validated_bytes(a, 0, STATE, seen), validated_bytes(b, 0, STATE, seen))
        for bad in (a, anchor(0, -2**63), anchor(16386, 0)):
            with self.assertRaises(ValueError):
                validated_bytes(bad, 0, STATE, seen)
        b.encoded = b"\x01\x00\x07powered\x01" + b.encoded
        self.assertNotEqual(validated_bytes(a, 0, STATE, set()), validated_bytes(b, 0, STATE, set()))

    def test_ambiguous_or_missing(self):
        h = numeric(b"Hopper", b"TransferCooldown", 3)
        encoded = h.encoded
        for wrong in (b"", encoded * 2, encoded[:-3]):
            h.encoded = wrong
            with self.assertRaises(ValueError):
                validated_bytes(h, 0, STATE, set())


if __name__ == "__main__":
    unittest.main()
