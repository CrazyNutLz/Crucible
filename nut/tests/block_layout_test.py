"""Synthetic 12-bit section boundaries and damage with intact tile inventories."""
import unittest
from collections import Counter

from verify_blocks import BLOCKS, MACHINE, block, fixture, inspect, registry, sections


def section(y):
    return {b"Y": y, b"Blocks": bytearray(4096), b"Add": bytearray(2048), b"Data": bytearray(2048)}


class CheckBlocks(unittest.TestCase):
    def test_nibbles(self):
        raw = section(15)
        raw[b"Blocks"][4094:] = b"\x11\x22"
        raw[b"Add"][2047] = 0xfe
        raw[b"Data"][2047] = 0x43
        index = sections([raw])
        self.assertEqual(block(index, 14, 255, 15), (0xe11, 3))
        self.assertEqual(block(index, 15, 255, 15), (0xf22, 4))
        del raw[b"Add"]
        self.assertEqual(block(sections([raw]), 14, 255, 15), (17, 3))
        for xyz in ((-1, 255, 15), (15, 256, 15), (16, 255, 15), (1, 10, 0), (0, 0, 16)):
            with self.assertRaises(ValueError):
                block(index, *xyz)

    def test_sections(self):
        for rows in ([section(16)], [section(-1)], [section(2), section(2)]):
            with self.assertRaises(ValueError):
                sections(rows)
        for key in (b"Blocks", b"Data", b"Add", b"BlockLight", b"SkyLight"):
            bad = section(0)
            bad[key] = bytes(2047)
            with self.assertRaises(ValueError):
                sections([bad])

    def test_registry(self):
        values = [{b"K": b"\x01" + n, b"V": i} for i, n in enumerate(BLOCKS.values())]
        item = {b"K": b"\x02" + BLOCKS["gt"], b"V": 19000}
        self.assertEqual(registry(values + [item])["air"], 0)
        for broken in (values + values[:1], values[:-1] + [item],
                       values[:-1] + [{**values[-1], b"V": 4096}], values[:-1] + [{**values[-1], b"V": 0}]):
            with self.assertRaises(ValueError):
                registry(broken)

    def test_ghost_or_rotated(self):
        raw = section(0)
        raw[b"Blocks"][0], raw[b"Add"][0], raw[b"Data"][0] = 187, 11, 1
        tile = {b"x": 0, b"y": 0, b"z": 0, b"id": MACHINE, b"mID": 261}
        expected = [((0, 0, 0), "gt", 1, MACHINE, 261)]
        mapping = {"gt": 3003}
        state = {b"Sections": [raw], b"TileEntities": [tile]}
        self.assertEqual(inspect(state, mapping, expected), {(0, 0, 0): (3003, 1)})
        for key in (b"Blocks", b"Data", b"Add"):
            raw[key][0] ^= 1
            with self.assertRaises(ValueError):
                inspect(state, mapping, expected)
            raw[key][0] ^= 1
        for tiles in ([], [tile, tile], [{**tile, b"mID": 140}], [{**tile, b"z": 1}]):
            with self.assertRaises(ValueError):
                inspect({**state, b"TileEntities": tiles}, mapping, expected)

    def test_blast_and_wireless_geometry(self):
        for d in (0, 1):
            for hot in (False, True):
                layout = list(fixture(d, lines=120, links=25, active=hot))
                count = Counter(row[1] for row in layout)
                self.assertEqual(len(layout), len({pos for pos, *_ in layout}))
                self.assertEqual((count["shell"], count["anchor"], count["hopper"]), (32, 1, 240))
                self.assertEqual((count["lava"], count["air"]), (2, 1) if hot else (0, 3))
                sender, = [r for r in layout if r[0] == (1, 165, 1)]
                self.assertEqual(sender[-1], 15040 if d == 0 else 207)
        self.assertEqual(len({pos for pos, *_ in fixture(0, machines=2048)}), 2049)


if __name__ == "__main__":
    unittest.main()
