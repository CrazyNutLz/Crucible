import unittest

from report_profile import BY_TYPE, QUERIES, verify_queries


class QueryTest(unittest.TestCase):
    def setUp(self):
        self.head = dict.fromkeys(QUERIES, "10")
        self.row = dict.fromkeys(BY_TYPE, "5")
        self.row["samples"] = "2"

    def test_exact_or_unranked(self):
        verify_queries(self.head, [self.row])
        verify_queries(self.head, [self.row, self.row])
        verify_queries(self.head, [])

    def test_bad_totals(self):
        with self.assertRaises(RuntimeError):
            verify_queries(self.head, [self.row] * 3)
        for field in QUERIES:
            with self.assertRaises(RuntimeError):
                verify_queries({**self.head, field: "4"}, [self.row])

    def test_slot_hits_and_older_windows(self):
        head = dict(self.head, qLocal="10")
        row = dict(self.row, qLocal="10", qCross="35")
        verify_queries(head, [row])
        for h, r in ((head, self.row), (self.head, row), (head, dict(row, qLocal="11")),
                     (head, dict(row, qCross="36")), (dict(head, qLocal="-1"), row)):
            with self.assertRaises(RuntimeError):
                verify_queries(h, [r])

    def test_bad_cross(self):
        for count in ("26", "-1"):
            with self.assertRaises(RuntimeError):
                verify_queries(self.head, [dict(self.row, qCross=count)])

    def test_omitted(self):
        for field in BY_TYPE:
            row = self.row.copy()
            del row[field]
            with self.assertRaises(RuntimeError):
                verify_queries(self.head, [row])


if __name__ == "__main__":
    unittest.main()
