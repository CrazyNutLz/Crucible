import unittest
from struct import pack

from matrix_typed import WireNBT, read_chunk, compare
from matrix_equivalence import digest


def string(value):
    return pack(">H", len(value)) + value


def tag(kind, name, data):
    return bytes([kind]) + string(name) + data


def compound(*parts):
    return b"".join(parts) + b"\0"


def listtag(name, entries):
    return tag(9, name, pack(">Bi", 10, len(entries)) + b"".join(entries))


def fixture(anchor=(1, 2), clocks=(12, 6), fields=(), reverse=False):
    tile = compound(tag(8, b"id", string(b"RCAdminAnchorTile")),
                    tag(10, b"uuid", compound(tag(4, b"most", pack(">q", anchor[0])),
                                              tag(4, b"least", pack(">q", anchor[1])))),
                    *(tag(3, k, pack(">i", n)) for k, n in ((b"x", 6), (b"y", 98), (b"z", 4))))
    sections = [compound(tag(1, b"Y", bytes([n]))) for n in (2, 3)]
    level = compound(tag(3, b"xPos", pack(">i", 0)), tag(3, b"zPos", pack(">i", 0)),
                     tag(4, b"LastUpdate", pack(">q", clocks[0])), tag(4, b"InhabitedTime", pack(">q", clocks[1])),
                     listtag(b"Sections", sections[::-1] if reverse else sections), listtag(b"TileEntities", [tile]),
                     *fields)
    return tag(10, b"", compound(tag(10, b"Level", level)))


def read(**options):
    return read_chunk(fixture(**options), 0, 0, set())


class TypedTest(unittest.TestCase):
    def test_tag_width_signed_zero_and_nan(self):
        def labels(kind, raw):
            return digest(WireNBT(tag(10, b"", compound(tag(kind, b"n", raw)))).root())
        self.assertEqual(len(set(labels(k, bytes(n)) for k, n in enumerate((1, 2, 4, 8, 4, 8), 1))), 6)
        self.assertNotEqual(labels(5, bytes(4)), labels(5, bytes.fromhex("80000000")))
        self.assertNotEqual(labels(5, bytes.fromhex("7FC00000")), labels(5, bytes.fromhex("7FC00001")))
        self.assertNotEqual(labels(7, bytes(4)), labels(11, bytes(4)))
        self.assertNotEqual(labels(9, bytes(5)), labels(9, bytes.fromhex("0100000000")))
        with self.assertRaises(ValueError):
            labels(9, bytes.fromhex("ff00000000"))

    def test_type_retained_in_lists_and_compound(self):
        a, b = tag(1, b"A", b"a"), tag(1, b"B", b"b")
        self.assertEqual(read(fields=(a, b)), read(fields=(b, a)))
        self.assertNotEqual(read(fields=(a, b)), read(fields=(a, tag(2, b"B", b"\x00b"))))
        for k in (1, 2):
            f = tag(9, b"otherList", pack(">Bi", k, 2) + b"AB" * k)
            g = tag(9, b"otherList", pack(">Bi", k, 2) + b"BA" * k)
            self.assertNotEqual(read(fields=(f,)), read(fields=(g,)))
        with self.assertRaises(ValueError):
            read(fields=(a, a))

    def test_order_only_is_visible(self):
        ordered, sorted_values, *_ = read()
        alt = read(reverse=True)
        self.assertNotEqual(ordered, alt[0])
        self.assertEqual(sorted_values, alt[1])

    def test_only_anchor_uuid_and_clock_values_are_separated(self):
        self.assertEqual(read(), read(anchor=(2, 1)))
        coords = {(1, 0, 0): read()}
        other = {(1, 0, 0): read(clocks=(16, 5))}
        diff = compare(coords, other)
        self.assertEqual(diff["orderedChanged"], 0)
        self.assertEqual(diff["lastUpdateChanged"], 1)
        self.assertEqual(diff["lastUpdateMaxDelta"], 4)
        self.assertEqual(diff["inhabitedTimeMinDelta"], -1)
        with self.assertRaises(ValueError):
            compare(coords, {(2, 0, 0): read()})
        with self.assertRaises(ValueError):
            read(anchor=(0, 0))
        with self.assertRaises(ValueError):
            read_chunk(fixture(), 0, 0, {(1, 2)})
        with self.assertRaises(ValueError):
            read_chunk(fixture(), -1, 0, set())


if __name__ == "__main__":
    unittest.main()
