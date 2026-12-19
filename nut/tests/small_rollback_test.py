"""An expected core version change cannot conceal altered IDs or reordered entries."""
import unittest
from small_rollback import check_registry


def fixture(version):
    return {b"FML": {b"ModList": [{b"ModId": b"a", b"ModVersion": b"1"},
                                  {b"ModId": b"Crucible", b"ModVersion": version},
                                  {b"ModId": b"b", b"ModVersion": b"2"}], b"aliases": [1]},
            b"Forge": {b"DefaultFluidList": [b"water", b"steam"]}}


class SmallRollbackTest(unittest.TestCase):
    def test_exact_core_version(self):
        old = fixture(b"old")
        old[b"Forge"][b"DefaultFluidList"].reverse()
        self.assertEqual(check_registry(old, b"old"), check_registry(fixture(b"new"), b"new"))
        with self.assertRaises(ValueError):
            check_registry(old, b"new")
        mods = old[b"FML"][b"ModList"]
        mods.append(mods[1])
        with self.assertRaises(ValueError):
            check_registry(old, b"old")
        del mods[1::2]
        with self.assertRaises(ValueError):
            check_registry(old, b"old")

    def test_reject_other_changes(self):
        baseline = check_registry(fixture(b"new"), b"new")
        for change in range(5):
            item = fixture(b"old")
            mods = item[b"FML"][b"ModList"]
            if change == 0:
                mods[0][b"ModVersion"] = b"2"
            elif change == 1:
                mods.reverse()
            elif change == 2:
                mods[0], mods[1] = mods[1], mods[0]
            elif change == 3:
                item[b"FML"][b"aliases"][0] += 1
            else:
                item[b"Forge"][b"DefaultFluidList"].append(b"steam")
            self.assertNotEqual(baseline, check_registry(item, b"old"))


if __name__ == "__main__":
    unittest.main()
