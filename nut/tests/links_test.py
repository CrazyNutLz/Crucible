from copy import deepcopy
import unittest

from report_links import bounds, group_ids, positive_control, verify


def window(number=1):
    p = f"[Nut-Profile/INFO] [NutProfile] window={number} "
    q = f"[Nut-Profile/INFO] [NutLink] window={number} "
    world = "dim=-1 calls=2 worldNs=200 tickNs=40 tileNs=120"
    return "\n".join((
        p + "ticks=2 droppedWindows=0 overflowWorlds=0 worlds=4 worldNs=360 tickNs=80 tileNs=210 "
            "qBlock=8 qData=4 qTile=10",
        p + world,
        q + "worlds=2 pairs=2 requests=29 local=5,8,2,9 unknown=0,0,0,0 overflow=0,0,0,0",
        q + world,
        q + "dim=32 calls=2 worldNs=160 tickNs=40 tileNs=90",
        q + "source=-1 target=32 reads=0,0,2,1",
        q + "source=32 target=-1 reads=2,0,0,0",
    ))


class WorldLinksTest(unittest.TestCase):
    def test_roundtrip(self):
        results = verify(window() + "\n" + window(2), 2)
        self.assertEqual(len(results), 2)
        self.assertEqual(results[1][2], {(-1, 32): (0, 0, 2, 1), (32, -1): (2, 0, 0, 0)})
        self.assertEqual(sum(r[1][32]["worldNs"] for r in results), 320)

    def test_corruption(self):
        source = window()
        for old, new in (("target=32", "target=-1"), ("source=-1", "source=13"),
                         ("source=32 target=-1", "source=-1 target=32"),
                         ("qBlock=8", "qBlock=9"), ("qTile=10", "qTile=11"),
                         ("local=5,", "local=4,"), ("5,8,2,9", "5,8,2"),
                         ("unknown=0", "unknown=-1"), ("pairs=2", "pairs=1"),
                         ("requests=29", "requests=28"), ("requests=29", "requests=29 requests=29"),
                         ("calls=2", "calls=1"), ("worldNs=200", "worldNs=199"),
                         ("tickNs=80", "tickNs=79"), ("worldNs=160", "worldNs=135"),
                         ("overflowWorlds=0", "overflowWorlds=1"), ("droppedWindows=0", "droppedWindows=1"),
                         ("[Nut-Profile/INFO] [NutLink]", "[Server thread/INFO] [NutLink]"),
                         ("dim=32", "dim=2147483648")):
            with self.subTest(old=old), self.assertRaises((ValueError, RuntimeError)):
                verify(source.replace(old, new, 1), 1)
        for text in (source + "\n" + source, source.rsplit("\n", 1)[0], source + "\n" + window(3)):
            with self.assertRaises(RuntimeError):
                verify(text, 1)

    def test_link_control(self):
        header = {"unknown": (0,) * 4, "overflow": (0,) * 4}
        dims = {1100, 1101}
        first = {(1100, 1101): (2, 2, 2, 2), (1101, 1100): (1, 0, 2, 0)}
        second = {(1101, 1100): (1, 0, 2, 0)}
        records = [(header, dims, first), (header, dims, second)]
        text = "\n".join(f"NutProbe moves round={i} read=0 written={n} complete=0" for i, n in enumerate((0, 3, 4)))
        positive_control(records, text, 2, 2)
        for key, value in (("overflow", (1, 0, 0, 0)), ("unknown", (0, 1, 0, 0))):
            with self.assertRaises(RuntimeError):
                positive_control([(dict(header, **{key: value}), dims, first), records[1]], text, 2, 2)
        for edge, reads in (((1101, 1100), (1, 1, 1, 1)), ((1101, 1100), (1, 0, 1, 0)),
                            ((1101, 1102), (1, 0, 2, 0)), ((1101, 1100), (0, 0, 0, 0))):
            with self.assertRaises(RuntimeError):
                positive_control([records[0], (header, dims, {edge: reads})], text, 2, 2)
        for n, per, sample in ((2, 2, text.replace("written=3", "written=4")), (2, 3, text), (3, 2, text),
                               (4, 2, text), (2, 2, text.replace("read=0", "read=1", 1))):
            with self.assertRaises(RuntimeError):
                positive_control(records, sample, n, per)

    def test_transitive_and_unloaded_targets(self):
        self.assertEqual(group_ids([-7, 0, 18, 19, 20], [(18, 19), (0, -8), (19, -8), (0, -8)]),
                         {-7: -7, 0: -8, 18: -8, 19: -8, 20: 20})
        self.assertEqual(group_ids([42, 43], ()), {42: 42, 43: 43})

    def test_conditional_bounds(self):
        links = verify(window(), 1)
        # Fields used by bounds are serial and the original per-tick four-lane floor.
        replay = [dict(world=(360, 240, 200), tick=(80, 60, 55), tile=(210, 135, 120))]
        self.assertEqual(bounds(links, replay), (1, 2, dict(world=360, tick=80, tile=210)))
        partial = deepcopy(links)
        partial[0][2].pop((-1, 32))
        self.assertEqual(bounds(partial, replay, lookups=False), (2, 1, dict(world=200, tick=55, tile=120)))
        self.assertEqual(bounds(partial, replay, [(-1, 32)], False), bounds(links, replay))
        for name in ("overflow", "unknown"):
            incomplete = deepcopy(links)
            incomplete[0][0][name] = (0, 1, 0, 0)
            with self.assertRaises(RuntimeError):
                bounds(incomplete, replay)


if __name__ == "__main__":
    unittest.main()
