import unittest
from pathlib import Path
from unittest.mock import patch

import industrial_layout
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
