import unittest

from move_check import verify


class MoveTest(unittest.TestCase):
    def make(self, enabled, redirected):
        text = []
        for i, (removed, dst, complete) in enumerate(((0, 0, 0), (12, 1, 0), (12, 12, 2))):
            src = 0 if redirected else removed
            used = src + dst if enabled else 0
            text.append(f"NutProbe industrial round={i} delivered={dst} stock={12 - removed}")
            text.append(f"NutProbe moves round={i} read={src} written={dst} complete={complete}"
                        f" invalid=0 firstError=none chestOwners={used} pullRedirect={str(redirected).lower()}"
                        f" observed=2 removed={removed}")
        return "\n".join(text)

    def test_move_observation(self):
        for enabled in (False, True):
            for redirect in (False, True):
                text = self.make(enabled, redirect)
                verify(text, 2, 6, 2, enabled, redirect)
                with self.assertRaises(ValueError):
                    verify(text, 2, 6, 2, not enabled, redirect)
                with self.assertRaises(ValueError):
                    verify(text, 2, 6, 2, enabled, not redirect)
                for before, after in (("read=0", "read=1"), ("written=1 ", "written=14 "),
                                      ("complete=2", "complete=1"), ("complete=0", "complete=1"),
                                      ("invalid=0", "invalid=1"), ("firstError=none", "firstError=direction"),
                                      ("round=1", "round=2"), ("chestOwners=0", "chestOwners=1"),
                                      ("removed=12", "removed=11"), ("observed=2", "observed=1"),
                                      ("delivered=1 ", "delivered=2 "), ("stock=0", "stock=1"),
                                      ("round=1 read=0 ", "round=1 read=1 ") if redirect
                                      else ("round=1 read=12 ", "round=1 read=0 ")):
                    with self.assertRaises(ValueError):
                        verify(text.replace(before, after, 1), 2, 6, 2, enabled, redirect)


if __name__ == "__main__":
    unittest.main()
