"""Resume a cold fixture at the exact progress and remaining charge stored in Anvil."""
import unittest

from region_check import check_resumed_ticks


class ResumeTest(unittest.TestCase):
    def setUp(self):
        # The second furnace is one tick from finishing. Both already hold a stone.
        self.steps = [10, 127]
        self.checks = [(2, 0, 2, 2, 2524, 0), (2, 0, 1, 3, 2516, 1),
                       (2, 0, 1, 3, 2052, 117), (2, 0, 0, 4, 2048, 118)]

    def test_partial_and_complete(self):
        check_resumed_ticks(self.steps, self.checks)
        check_resumed_ticks(self.steps, [tuple(map(str, row)) for row in self.checks[::3]])

    def test_reject_early_completion_and_missing_samples(self):
        for bad in ([], self.checks[1:], self.checks[:-1], self.checks + self.checks[-1:],
                    self.checks[:2] + [(2, 0, 0, 4, 2048, 117)]):
            with self.subTest(rows=bad), self.assertRaises(ValueError):
                check_resumed_ticks(self.steps, bad)

    def test_reject_changed_state_even_with_valid_final_output(self):
        for row in range(len(self.checks) - 1):
            for column in range(6):
                bad = [list(r) for r in self.checks]
                bad[row][column] += 1
                with self.subTest(row=row, column=column), self.assertRaises(ValueError):
                    check_resumed_ticks(self.steps, bad)
        for wrong in ([], [0, 127], [10, 128], [11, 127]):
            with self.subTest(steps=wrong), self.assertRaises(ValueError):
                check_resumed_ticks(wrong, self.checks)


if __name__ == "__main__":
    unittest.main()
