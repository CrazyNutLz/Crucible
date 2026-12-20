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
