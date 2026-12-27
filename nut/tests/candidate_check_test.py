"""Negative controls for the synthetic RC upgrade, backup readback and Pilot rollback."""
import copy
import unittest

import candidate_check as c


class FixtureTest(unittest.TestCase):
    def test_rotated_level(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory

        with TemporaryDirectory() as temp:
            here = Path(temp).resolve()
            (here / "level.dat").write_bytes(b"prior")
            old = here / "level.dat_old"
            self.assertTrue(c.prior_generation(old, b"prior"))
            self.assertFalse(c.prior_generation(old, b"prior!"))
            self.assertFalse(c.prior_generation(here / "level.dat", b"prior"))
            self.assertFalse(c.prior_generation(here / "another" / old.name, b"prior"))

    def test_closed_batch_totals(self):
        self.assertEqual([c.inventory(i) for i in range(4)], [37120, 53504, 67840, 82176])
        for step in range(3):
            for world, count in c.layout(step).items():
                delta = 0 if world in c.AUX or count == 64 else 8
                self.assertEqual(c.layout(step + 1)[world], count + delta)
        with self.assertRaises(ValueError):
            c.layout(4)

    def test_live_metadata(self):
        before = b"header\nD:owner=1\n  I:rainTime=100\nI:thunderTime=200\nS:worldTime=43\nB:raining=false\nB:thundering=true\n"
        info = {b"rainTime": 100, b"thunderTime": 200, b"DayTime": 43, b"raining": 0, b"thundering": 1}
        original = c.read_personal(before, info)
        updated = before.replace(b"43", b"44").replace(b"false", b"true")
        changed = copy.copy(info)
        changed.update({b"DayTime": 44, b"raining": 1})
        self.assertEqual(original, c.read_personal(updated, changed))
        self.assertNotEqual(original, c.read_personal(updated.replace(b"owner=1", b"owner=2"), changed))
        self.assertIn(b"D:owner=1", c.read_personal(before.replace(b"\n", b"\r\n"), info))
        for corrupt in (before.replace(b"43", b"44"), before + b"S:worldTime=43\n",
                        before.replace(b"100", b"101"), before.replace(b"B:raining", b"B:unknown"), updated):
            with self.assertRaises(ValueError):
                c.read_personal(corrupt, info)

    def test_save_charge(self):
        row = "NutProbe aeStored index=0 clock=42 energy=3,2,4,1,5,8,6,7\n"
        self.assertEqual(c.observed_saves(row * 2)[0, 42][0], 3.0)
        for damaged in ("NaN", "-1", "2", "0", "16000001", "1,1"):
            with self.assertRaises(ValueError):
                c.observed_saves(row + row.replace("=3,", "=" + damaged + ","))

    def test_steady_charge_on_stop(self):
        def sample(t):
            return [13000000 - 160 * i - t * 87.34375 for i in range(8)]

        snapshots = {(3, t): sample(t) for t in (100, 500, 900)}
        cells = sample(1234)
        c.check_stop_charge(snapshots, 3, 1233, cells)
        broken = {**snapshots, (3, 100): sample(99)}
        for data, t, values in [(snapshots, 1232, cells), (snapshots, 900, sample(901)),
                                (snapshots, 1300, sample(1301)), (broken, 1233, cells),
                                (snapshots, 1233, cells[:-1]), (snapshots, 1233, cells[::-1]),
                                (snapshots, 1233, [cells[0] + 0.03125] + cells[1:])]:
            with self.assertRaises(ValueError):
                c.check_stop_charge(data, 3, t, values)
        with self.assertRaises(ValueError):
            c.check_stop_charge(snapshots, 1, 1233, cells)

    def test_final_readings(self):
        readings = [f"NutProbe aeStopping index={d} clock={50 + d} energy=1,2,3,4,5,6,7,8"
                    for d in range(16)]
        lines = ["Stopping server", *readings, "Saving worlds"]
        self.assertEqual(c.final_readings("\n".join(lines))[15], (65, list(range(1, 9))))
        for broken in (lines[1:], lines[:-1], [readings[0], *lines], [*lines, readings[-1]]):
            with self.assertRaises(ValueError):
                c.final_readings("\n".join(broken))
        with self.assertRaisesRegex(RuntimeError, "missing ME save events"):
            c.final_readings("\n".join([*lines[:3], *lines[4:]]))
        with self.assertRaisesRegex(RuntimeError, "bad saved ME event"):
            c.final_readings("\n".join([*lines[:3], *lines[2:]]))

    def test_radio_windows(self):
        def trace(step):
            def portion(tick):
                if step > 1 or tick > 6000:
                    return 0, 6144000, 528
                if tick > 4000:
                    return 0, 4096000, 2048528
                if tick > 2390:
                    return 0, 0, 6144528
                return 6144528, 0, 0
            rows = []
            for j, t in enumerate([390, *range(700, 7200, 400)]):
                a, b, d = portion(t)
                rows.append(f"NutMatrix wireless round={j} pending={a} delivered={b} global={d} tick={t}")
            return "\n".join(rows)

        for step in (1, 2, 3):
            self.assertEqual(len(c.transfers(trace(step), step, 7200)), 18)
        for damaged in (trace(1).replace("=6144528", "=0", 1), trace(1).replace("=528", "=527"),
                        trace(2), trace(1).replace("tick=4300", "tick=3900"),
                        trace(1).replace("delivered=4096000 global=2048528", "delivered=6144000 global=528")):
            with self.assertRaises(ValueError):
                c.transfers(damaged, 1, 7200)

    def test_sided_delivery(self):
        text = ("Service=LaunchWrapper Env=SERVER\nNutMatrix dispatchProfile=rc2 tick=0\n"
                "NutMatrix embedded first=55 next=0 ticks=2 disconnect=1 tick=766\n")
        a = c.dedicated_dispatch(text, 2)
        self.assertEqual(a, c.dedicated_dispatch(text.replace("rc2", "rc3"), 2, candidate="rc3"))
        for wrong in ("rc1", "rc3", "experiment"):
            with self.assertRaises(ValueError):
                c.dedicated_dispatch(text, 2, candidate=wrong)
        self.assertEqual(a, c.dedicated_dispatch(text.replace("rc2", "rc1-be5ea55"), 3))
        for corrupt in (text.replace("SERVER", "CLIENT"), text * 2, text.replace("rc2", "rc1-be5ea55"),
                        text.replace("55 next=0", "50 next=5"), text.replace("766", "767"),
                        text.replace("disconnect=1", "disconnect=2"), text.replace("ticks=2", "ticks=1")):
            with self.assertRaises(ValueError):
                c.dedicated_dispatch(corrupt, 2)

    def test_anchor_transition(self):
        rows = []
        for tick in [390, *range(700, 7200, 400)]:
            qty = 37120 if tick < 1900 else 53504
            forced = 2637 if 700 <= tick <= 1100 else 2322
            supply = 16384 if tick > 390 else 0
            rows.append(f"NutMatrix audit table=ActiveChunkMap forced={forced} items={qty} initial=37120 "
                        f"input={supply} minSaves={tick // 400} maxSaves={tick // 400} tick={tick}")
        text = "\n".join(rows)
        self.assertEqual(len(c.audited(text, 1, 7200)), 18)
        restart = text.replace("items=53504", "items=67840").replace("37120", "53504").replace("16384", "14336")
        self.assertEqual(len(c.audited(restart, 2, 7200, True)), 18)
        rollback = restart.replace("items=67840", "items=82176").replace("53504", "67840")
        mark = "NutMatrix dispatchProfile=rc1-be5ea55 tick=0\n"
        self.assertEqual(len(c.audited(mark + rollback, 3, 7200, True)), 18)
        for bad in (rollback, mark * 2 + rollback, mark + restart, mark.replace("rc1", "rc2") + rollback):
            with self.assertRaises(ValueError):
                c.audited(bad, 3, 7200, True)
        with self.assertRaises(ValueError):
            c.audited(restart, 2, 7200)
        with self.assertRaises(ValueError):
            c.audited(text, 1, 7200, True)
        for damage in (text.replace("2637", "2322"), text.replace("53504", "53503"),
                       text.replace("ActiveChunkMap", "TLongShortHashMap"),
                       text.replace("minSaves=17", "minSaves=0"), text + "\n" + rows[-1]):
            with self.assertRaises(ValueError):
                c.audited(damage, 1, 7200)


if __name__ == "__main__":
    unittest.main()
