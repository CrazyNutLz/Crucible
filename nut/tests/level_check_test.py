"""The disabled-dimension exception only applies to an unchanged previous file."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import call, patch

from level_check import compare_snapshots


class SnapshotPolicyTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name) / "before"
        self.lab = Path(temp.name) / "after"
        self.seed = self.base / "World/DIM173/level.dat"
        self.old = self.lab / "autosave/DIM173.dat"
        self.new = self.lab / "autosave/World.dat"
        self.pre = self.base / "World/level.dat"
        self.end = self.lab / "World/level.dat"
        for file in (self.seed, self.old, self.new, self.pre, self.end):
            file.parent.mkdir(exist_ok=True, parents=True)
            file.write_bytes(b"previous unmodified file")
        self.off = [{"DIM173"}, {"DIM173"}]

    def verify(self, policy):
        compare_snapshots(self.lab, self.base, [self.end], [self.new, self.old], policy)

    @patch("level_check.compare")
    def test_only_identical_old_file_left_for_previous_jvm(self, compare):
        self.verify(self.off)
        self.assertEqual(compare.call_args_list, [call(self.pre, [self.end, self.new], self.end),
                                                  call(self.pre, [self.old])])

    @patch("level_check.compare")
    def test_changed_old_file_is_failure(self, compare):
        self.old.write_bytes(b"different")
        with self.assertRaisesRegex(ValueError, "changed disabled snapshot"):
            self.verify(self.off)
        with self.assertRaisesRegex(ValueError, "Missing per-round"):
            self.verify([])
        compare.assert_not_called()

    @patch("level_check.compare")
    def test_partial_disable_and_overworld_never_exempt(self, compare):
        self.verify([{"World", "DIM173"}, {"World"}])
        compare.assert_called_once_with(self.pre, [self.end, self.new, self.old], self.end)

    @patch("level_check.compare")
    def test_no_seed_no_exemption(self, compare):
        self.seed.unlink()
        self.verify(self.off)
        compare.assert_called_once_with(self.pre, [self.end, self.new, self.old], self.end)
