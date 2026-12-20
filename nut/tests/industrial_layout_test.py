import unittest
from pathlib import Path
from unittest.mock import patch

import industrial_layout
from industrial_check import check_stock
from verify_blocks import fixture


class IndustrialLayoutTest(unittest.TestCase):
    def test_guard_large_layout(self):
        for dims, lines in ((16, 64), (32, 32), (1, 120), (8, 119)):
            self.assertTrue(industrial_layout.valid_size(dims, lines, False))
            self.assertFalse(industrial_layout.valid_size(dims, lines, True))
        for dims, lines in ((16, 65), (16, 120), (10, 112)):
            self.assertFalse(industrial_layout.valid_size(dims, lines, False))
            self.assertTrue(industrial_layout.valid_size(dims, lines, True))
        for dims, lines in ((0, 120), (1, 121), (16, 0), (17, 120), (17, 65), (33, 1)):
            for mode in (False, True):
                self.assertFalse(industrial_layout.valid_size(dims, lines, mode))

    def test_stock_limits(self):
        for batch, duration, period in ((4, 1000, 100), (128, 18000, 600), (1536, 198000, 3000)):
            self.assertTrue(industrial_layout.valid_stock(batch, duration, period, True))
        for batch, duration, period in ((3, 1000, 100), (1537, 198000, 3000), (128, 16000, 800),
                                        (4, 7200, 600), (4, 1000, 99), (4, 210000, 6000),
                                        (320, 42000, 200)):
            self.assertFalse(industrial_layout.valid_stock(batch, duration, period, True))
        self.assertTrue(industrial_layout.valid_stock(1536, 1200, 300, False))

    def test_stock_progress(self):
        rows = [dict(stock="40", inputs="40"), dict(stock="30", inputs="35"), dict(stock="0", inputs="0")]
        check_stock(rows, 10, 4, True)
        check_stock([rows[-1]] * 3, 10, 4, False)
        for series in (rows[1:], rows[:-1], [rows[0], rows[2], rows[1], rows[2]],
                       [rows[0], dict(stock="5", inputs="4"), rows[2]]):
            with self.assertRaises(RuntimeError):
                check_stock(series, 10, 4, True)

    def test_stock_positions(self):
        base = set(fixture(0, lines=120, links=25, active=True, span=True))
        stocked = list(fixture(0, lines=120, links=25, active=True, span=True, stock=True))
        self.assertEqual(len(stocked), len({r[0] for r in stocked}))
        self.assertTrue(base <= set(stocked))
        extra = set(stocked) - base
        self.assertEqual(len(extra), 120)
        chests = {pos for pos, kind, *_ in stocked if kind == "chest"}
        for row in extra:
            (x, y, z), name, *_ = row
            self.assertEqual(name, "chest")
            for dx, dz in ((1, 0), (0, 1), (-1, 0), (0, -1)):
                self.assertNotIn((x + dx, y, z + dz), chests)
            self.assertIn(((x, y - 1, z), "hopper", 0, b"Hopper", None), base)

    def test_two_load_topology(self):
        for d, n, valid in ((16, 60, True), (16, 61, False), (8, 120, True), (17, 3, False), (16, 2, False)):
            self.assertEqual(industrial_layout.valid_branch(d, n), valid)
        self.assertEqual(industrial_layout.loads({}), 1)
        self.assertEqual(industrial_layout.loads({"loads": "2"}), 2)
        for k in ("0", "1", "3", "two"):
            with self.assertRaises(ValueError):
                industrial_layout.loads({"loads": k})
        for stock in (False, True):
            rows = list(fixture(0, lines=120, links=25, active=True, span=True, stock=stock, fork=True))
            grid = {pos: (kind, machine) for pos, kind, _, _, machine in rows}
            self.assertEqual(len(grid), len(rows))
            self.assertTrue(all(0 <= z < 16 and x >> 4 in (-1, 0, 1) for x, _, z in grid))
            for j in range(120):
                x, y, z = industrial_layout.line(j, True)
                self.assertEqual(grid[x + 2, y, z], ("gt", 1246))
                self.assertEqual(grid[x + 3, y, z], ("gt", 261))
                self.assertEqual(grid[x + 2, y, z + 1], ("gt", 261))
                self.assertEqual(grid[x + 2, y + 1, z + 1], ("hopper", None))
            for (x, y, z), (kind, _) in grid.items():
                if kind == "chest":
                    self.assertNotEqual(grid.get((x + 1, y, z)), ("chest", None))
                    self.assertNotEqual(grid.get((x, y, z + 1)), ("chest", None))

    def test_positions(self):
        for span in (False, True):
            rows = list(fixture(0, lines=120, links=25, active=True, span=span))
            self.assertEqual(len(rows), len({r[0] for r in rows}))
            self.assertEqual({pos[0] >> 4 for pos, *_ in rows}, {-1, 0, 1} if span else {0})
            self.assertEqual({pos[2] >> 4 for pos, *_ in rows}, {0})
        self.assertEqual(industrial_layout.line(0, True), (1, 105, 1))
        self.assertEqual(industrial_layout.line(2, True), (-3, 105, 2))
        self.assertEqual([industrial_layout.line(j, True)[0] for j in (1, 4, 7)], [15, 14, 13])
        for j in range(120):
            self.assertEqual(industrial_layout.line(j, False),
                             (1 + 5 * (j % 3), 105 + 6 * (j // 15), 1 + 3 * (j // 3 % 5)))

    def test_signed_chunks(self):
        def row(x, position):
            return x, 0, {b"TileEntities": [{b"x": position, b"z": 7}]}
        west = [row(-1, -3)]
        east = [row(0, 0), row(1, 16)]
        with patch("industrial_layout.chunks", side_effect=[west, east]):
            parts = industrial_layout.read_chunks(Path("unused"), True)
            self.assertEqual(len(industrial_layout.all_tiles(parts)), 3)
        for out in ([west, east[:1]], [west, east + east], [[row(-1, 0)], east],
                    [[], west + east], [west, [row(0, -1), row(1, 16)]]):
            with patch("industrial_layout.chunks", side_effect=out), self.assertRaises(ValueError):
                industrial_layout.read_chunks(Path("unused"), True)


if __name__ == "__main__":
    unittest.main()
