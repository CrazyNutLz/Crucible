import unittest

from move_check import verify


class MoveTest(unittest.TestCase):
    def make(self, enabled):
        text = []
        for i, (src, dst, complete) in enumerate(((0, 0, 0), (12, 1, 0), (12, 12, 2))):
            used = src + dst if enabled else 0
            text.append(f"NutProbe moves round={i} read={src} written={dst} complete={complete}"
                        f" invalid=0 firstError=none chestOwners={used}")
        return "\n".join(text)

    def test_move_observation(self):
        for enabled in (False, True):
            text = self.make(enabled)
            verify(text, 2, 6, 2, enabled)
            with self.assertRaises(ValueError):
                verify(text, 2, 6, 2, not enabled)
            for before, after in (("read=12", "read=13"), ("written=1 ", "written=14 "),
                                  ("complete=2", "complete=1"), ("complete=0", "complete=1"),
                                  ("invalid=0", "invalid=1"), ("firstError=none", "firstError=direction"),
                                  ("round=1", "round=2"), ("chestOwners=0", "chestOwners=1")):
                with self.assertRaises(ValueError):
                    verify(text.replace(before, after, 1), 2, 6, 2, enabled)


if __name__ == "__main__":
    unittest.main()
