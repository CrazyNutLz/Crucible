import unittest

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
