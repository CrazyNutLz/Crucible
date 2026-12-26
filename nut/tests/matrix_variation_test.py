import unittest
from struct import pack

from matrix_typed import WireNBT
from matrix_typed_test import compound, tag, fixture, listtag, string
from matrix_variation import ground, sample, compare, node_clock


def section(ids, y=0, add=0, extra=b""):
    payload = ids.ljust(4096, b"\0")
    layers = [tag(1, b"Y", pack(">b", y)), tag(7, b"Blocks", pack(">i", len(payload)) + payload)]
    if add:
        layers.append(tag(7, b"Add", pack(">iB", 2048, add) + bytes(2047)))
    root = tag(10, b"", compound(listtag(b"Sections", [compound(*layers, extra)])))
    return WireNBT(root).root()[1][b"Sections"][2]


def dynamic(clock=20, cooldown=4, active=12, charge=0):
    coords = [tag(3, k, pack(">i", n)) for k, n in ((b"x", 2), (b"y", 10), (b"z", 5))]
    one = compound(tag(8, b"id", string(b"Hopper")), *coords, listtag(b"Items", []),
                   tag(3, b"TransferCooldown", pack(">i", cooldown)))
    two = compound(tag(8, b"id", string(b"TileExtendedNode")), *coords, tag(4, b"lastActive", pack(">q", active)),
                   tag(4, b"charge", pack(">q", charge)))
    raw = fixture(clocks=(clock, 0)).replace(b"TileEntities\x0a\x00\x00\x00\x01",
                                             b"TileEntities\x0a\x00\x00\x00\x03" + one + two)
    return {"fixture": sample(raw, 0, 0, set(), (10, 19))}


class VariationTest(unittest.TestCase):
    def test_grass_only_at_ground_and_no_high_bits(self):
        layer = section(bytes((2, 3, 2, 1)))
        self.assertEqual(ground(layer), 5)
        self.assertEqual(ground(layer), 0)
        self.assertEqual(ground(section(bytes((2, 2)), add=0x10)), 1)
        self.assertEqual(ground(section(bytes((2, 2)), add=0x01)), 2)
        self.assertEqual(ground(section(bytes((2, 2)), y=1)), 0)
        self.assertEqual(ground(section(bytes(256) + bytes((2,)))), 0)
        with self.assertRaises(ValueError):
            ground(section(b"", extra=tag(1, b"NewLayer", b"\0")))

    def test_any_unaccounted_difference_survives(self):
        normal = compare(dynamic(), dynamic(clock=21, cooldown=3, active=15))
        self.assertEqual((normal["cooldownChanges"], normal["phaseMismatch"]), (1, 0))
        self.assertEqual((normal["wallClockChanges"], normal["residualOrderedChunks"]), (1, 0))
        bad = compare(dynamic(), dynamic(clock=21, cooldown=4))
        self.assertEqual((bad["phaseMismatch"], bad["residualSortedChunks"]), (1, 1))
        self.assertEqual(compare(dynamic(), dynamic(charge=1))["residualSortedChunks"], 1)
        for bad in (dict(cooldown=0), dict(cooldown=9), dict(active=20), dict(active=9)):
            with self.assertRaises(ValueError):
                dynamic(**bad)

    def test_only_short_lived_pale_node_before_first_recharge(self):
        def invoke(stamp, modifier=1, duration=800, is_target=True, node_type=0):
            fields = {b"lastActive": (4, pack(">q", stamp)), b"modifier": (1, pack(">b", modifier)),
                      b"type": (1, pack(">b", node_type))}
            return node_clock(fields, (11, 31), duration, is_target)
        self.assertEqual(invoke(0), 0)
        self.assertEqual(invoke(13, -1), 13)
        self.assertEqual(invoke(19, duration=1200), 19)
        for args in [(0, 1, None), (0, 1, 1200), (0, -1), (0, 1, 801), (14,), (0, 1, 800, False),
                     (0, 1, 800, True, 2), (0, 2), (-1,), (35, -1), (7, -1), (10, 1, 1200)]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                invoke(*args)

    def test_grass_change_accounting(self):
        a, b = dynamic(), dynamic()
        a["fixture"]["grass"] = 0b0111
        b["fixture"]["grass"] = 0b1001
        u = compare(a, b)
        self.assertEqual((u["grassChunks"], u["grassToDirt"], u["dirtToGrass"]), (1, 2, 1))


if __name__ == "__main__":
    unittest.main()
