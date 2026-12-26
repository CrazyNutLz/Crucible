from copy import deepcopy
import unittest

from matrix_equivalence import Snapshot, changes, digest, parts


def region():
    return {b"Sections": [{b"Y": 1, b"Blocks": b"data", b"BlockLight": b"lit"},
                          {b"Y": 2, b"Data": b"tags", b"SkyLight": b"sky"}],
            b"TileEntities": [{b"x": 1, b"y": 2, b"z": 1, b"id": b"RCAdminAnchorTile", b"uuid": {b"L": 1}},
                              {b"x": 1, b"y": 2, b"z": 0, b"id": b"GT", b"mStoredEnergy": 2048}],
            b"Entities": [], b"LightPopulated": 1, b"LastUpdate": 889, b"HeightMap": b"heights"}


class TestValues(unittest.TestCase):
    def test_component_identity(self):
        c, e = region(), region()
        e[b"TileEntities"][0][b"uuid"] = {b"L": 2}
        e[b"TileEntities"].reverse()
        e[b"Sections"].reverse()
        self.assertEqual(parts(c)[0], parts(e)[0])
        self.assertNotEqual(parts(c)[1], parts(e)[1])
        for key, callback in [
                ("tiles", lambda q: q[b"TileEntities"][1].update({b"mStoredEnergy": 2047})),
                ("terrain", lambda q: q[b"Sections"][0].update({b"Blocks": b"changed"})),
                ("lighting", lambda q: q[b"Sections"][1].update({b"SkyLight": b"changed"})),
                ("pending", lambda q: q.update({b"TileTicks": [{b"t": 2}]})),
                ("entities", lambda q: q[b"Entities"].append({b"id": b"item"})),
                ("clocks", lambda q: q.update({b"LastUpdate": 888})),
                ("other", lambda q: q.update({b"HeightMap": b"changed"}))]:
            alt = deepcopy(c)
            callback(alt)
            result = changes({1: parts(c)[0]}, {1: parts(alt)[0]})
            self.assertEqual([k for k, v in result.items() if v], [key])
        self.assertNotEqual(digest(b"abc"), digest(memoryview(b"abc")))

    def test_different_order_duplicate_and_missing(self):
        a, b = region(), region()
        b[b"TileEntities"][0][b"uuid"] = {b"L": 3}
        left, right = Snapshot(), Snapshot()
        left.observe(1, 0, 0, a)
        left.observe(2, 0, 0, b)
        right.observe(2, 0, 0, b)
        with self.assertRaises(ValueError):
            changes(left.coords, right.coords)
        right.observe(1, 0, 0, a)
        self.assertEqual(left.finish(2), right.finish(2))
        for d in (1, 3):
            with self.assertRaises(ValueError):
                left.observe(d, 0, 0, a)
        a[b"Sections"].append(dict(a[b"Sections"][0]))
        with self.assertRaises(ValueError):
            parts(a)


if __name__ == "__main__":
    unittest.main()
