from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import matrix_tickets as m


class TestTickets(unittest.TestCase):
    def setUp(self):
        self.entries = []
        for i in range(96):
            age = 10800 if 32 <= i < 64 else m.AGES[i % 8]
            t = m.opportunity(age)
            out = 64 if 32 <= i < 64 else 512
            self.entries.append(dict(slot=i, age=age, opened=401+i, placed=401+i+age,
                                     firstTicket=t, idleAtTicket=age+t, firstActive=t+1, firstReset=t+1,
                                     chunkGone=-1, worldGone=-1, lines=8, issued=out, made=out, tick=14006))

    def batches(self):
        result = []
        for n in range(9):
            count = sum(bool(v["lines"]) for v in self.entries if m.replay(v["slot"]) == (n == 8))
            issued = count * 64 * (1 if n == 8 else n+1)
            for offset in (0, 190, 600, 1195):
                made = issued - count * (0 if offset == 1195 else 32 if offset == 600 else 64)
                result.append(dict(round=n, plants=count, issued=issued, made=made,
                                   offset=offset, tick=2801+n*1200+offset))
        return result

    def test_window_alignment(self):
        self.assertEqual([m.opportunity(i) for i in (1199, 1200, 1399, 1400, 1599, 10800)], [1, 200, 1, 200, 1, 200])
        groups = m.summary(m.parse(self.entries, self.batches()))
        self.assertEqual(len(groups), 9)
        self.assertEqual(sum(g["made"] for g in groups), 34816)
        self.assertEqual((groups[-1]["acquired"], groups[-1]["by168"], groups[-1]["atExpected"]), (32, 0, 32))
        for i in range(32, 64):
            self.assertEqual(25401+i-32 - (25201+i), 168)
            self.assertEqual(self.entries[i]["placed"] % 400, (25201+i) % 400)

    def test_lost_chunk_or_dimension_is_visible(self):
        for i in (38, 41):
            self.entries[i].update(firstTicket=-1, idleAtTicket=-1, firstActive=-1, firstReset=-1,
                                   chunkGone=142, lines=0, made=0, issued=0)
        self.entries[38]["worldGone"] = 170
        x = m.summary(m.parse(self.entries, self.batches()))[-1]
        self.assertEqual((x["acquired"], x["worldGone"], x["chunkGone"], x["lines"]), (30, 1, 2, 240))

    def test_first_observed_absence_is_not_an_inferred_chunk_time(self):
        for i, (gone, left) in enumerate([(-1, 100), (200, -1), (240, 241), (-1, -1)], 32):
            self.entries[i].update(firstTicket=-1, idleAtTicket=-1, firstActive=-1, firstReset=-1,
                                   chunkGone=gone, worldGone=left, lines=0, made=0, issued=0)
        x = m.summary(m.parse(self.entries, self.batches()))[-1]
        self.assertEqual((x["absentBefore"], x["absentAt"], x["absentAfter"], x["stillObserved"]), (1, 1, 1, 1))
        self.assertEqual((x["minAbsent"], x["maxAbsent"]), (100, 240))
        self.assertEqual((x["minAbsentTick"], x["maxAbsentTick"]), (11333, 11475))
        self.assertEqual((x["noTicket"], x["chunkGone"], x["worldGone"]), (4, 2, 2))
        self.assertEqual((x["activeNext"], x["resetNext"]), (28, 28))
        for tick in (100, 101):
            self.entries[32]["chunkGone"] = tick
            with self.assertRaises(ValueError):
                m.row_values(self.entries[32], 32)

    def test_save_then_release_boundary(self):
        rows = [dict(placed=390, firstTicket=-1, chunkGone=-1, worldGone=12),
                dict(placed=390, firstTicket=11, chunkGone=-1, worldGone=-1),
                dict(placed=390, firstTicket=-1, chunkGone=10, worldGone=12),
                dict(placed=390, firstTicket=-1, chunkGone=-1, worldGone=11),
                dict(placed=400, firstTicket=2, chunkGone=-1, worldGone=-1),
                dict(placed=401, firstTicket=1, chunkGone=-1, worldGone=-1)]
        self.assertEqual(m.save_alignment(rows), [dict(tick=400, waiting=2, absentTwoLater=1)])

    def test_release_reopen_and_loss_clocks(self):
        self.entries[3]["worldGone"] = 57
        missing = m.inactive_ticks(self.entries, 14031)
        self.assertEqual([14031 - missing[i] for i in (0, 3, 95, 96, 255)], [13651, 1480, 13651, 116, 275])
        for key, v in (("slot", 1), ("opened", 405), ("worldGone", 13000)):
            corrupted = list(self.entries)
            corrupted[3] = dict(corrupted[3], **{key: v})
            with self.assertRaises(ValueError):
                m.inactive_ticks(corrupted, 14031)

    def test_one_rotation_control_must_match_compressed_seed(self):
        with tempfile.TemporaryDirectory() as td, patch.object(m.clocks, "TARGETS", (1100, 1101)), patch.object(m, "N", 1):
            seed, stopped = [Path(td).resolve() / x for x in ("seed", "stopped")]
            for dim in m.clocks.TARGETS:
                a, b = [p / f"PERSONAL_DIM_{dim}" for p in (seed, stopped)]
                a.mkdir(parents=True)
                b.mkdir(parents=True)
                (a / "level.dat").write_bytes(b"original")
                (b / "level.dat").write_bytes(b"new")
                (b / "level.dat_old").write_bytes(b"original" if dim == 1101 else b"intermediate")
            current, prior = m.rotations(seed, stopped)
            self.assertEqual([p.read_bytes() for p in current], [b"new", b"intermediate", b"new"])
            self.assertEqual(prior, [b / "level.dat_old"])
            prior[0].write_bytes(b"Original")
            with self.assertRaisesRegex(ValueError, "previous level changed"):
                m.rotations(seed, stopped)

    def test_reject_wrong_production_or_gate(self):
        for key, value in (("slot", 0), ("age", 0), ("placed", 123), ("worldGone", 200),
                           ("made", 63), ("firstReset", 150), ("firstActive", -1), ("tick", 14007)):
            a = dict(self.entries[33])
            a[key] = value
            with self.assertRaises(ValueError, msg=key):
                m.row_values(a, 33)
        for i, k in [(0, "round"), (1, "offset"), (2, "plants"), (3, "made"), (35, "issued")]:
            b = self.batches()
            b[i][k] += 1
            with self.assertRaises(ValueError):
                m.parse(self.entries, b)
