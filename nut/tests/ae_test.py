import unittest
from types import SimpleNamespace
from unittest.mock import patch
from pathlib import Path

import ae_check


class MeCheckpointTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(build_ae=True, ae_lines=2, ae_items=16384, dimensions=2, rounds=3)
        self.text = "\n".join((
            "NutProbe ae round=0 grids=0 delivered=0 finished=0 charge=0.0",
            "NutProbe ae supplied=4",
            "NutProbe ae round=1 grids=4 delivered=1024 finished=0 charge=5000000.0",
            "NutProbe ae round=2 grids=4 delivered=65530 finished=4 charge=4000000.0",
            "NutProbe ae round=3 grids=4 delivered=65530 finished=4 charge=3999100.0"))

    def test_supply_and_readback(self):
        _, expected = ae_check.observations(self.text, self.args)
        self.assertEqual(expected, 65530)
        self.args.build_ae = False
        with self.assertRaises(RuntimeError):
            ae_check.observations(self.text, self.args)
        cold = self.text.replace("NutProbe ae supplied=4", "")
        with self.assertRaises(RuntimeError):
            ae_check.observations(cold, self.args)
        cold = cold.replace("1024 finished=0", "65530 finished=4")
        cold = cold.replace("delivered=0 finished=0 charge=0.0", "delivered=65530 finished=4 charge=6000000.0")
        ae_check.observations(cold, self.args)

    def test_load_observed_before_first_sample(self):
        row = "NutProbe aeLoaded index=0 clock=100 energy=99.0,98.5"
        args = SimpleNamespace(dimensions=1, ae_lines=2, ae_items=16384)
        with patch("ae_check.registry"), patch("ae_check.snapshot"), \
                patch("ae_check.check_chunk", return_value=[99.0, 98.5]):
            ae_check.readback(Path("unused"), args, {"charge": 195.0}, row)
            for log in ("", row + "\n" + row, row.replace("99.0,98.5", "98.5,99.0"),
                        row.replace("99.0", "nan"), row.replace("aeLoaded", "aeStored")):
                with self.assertRaises(RuntimeError):
                    ae_check.readback(Path("unused"), args, {"charge": 195.0}, log)
            with self.assertRaises(RuntimeError):
                ae_check.readback(Path("unused"), args, {"charge": 198.0}, row)

    def test_invalid_supply(self):
        for old, new in (("supplied=4", "supplied=3"), ("round=1", "round=2"), ("grids=4", "grids=2"),
                         ("65530", "65531"), ("65530", "65529"), ("3999100.0", "4E6"),
                         ("5000000.0", "inf"), ("3999100.0", "nan"), ("finished=4", "finished=3")):
            with self.subTest(old=old, new=new), self.assertRaises(RuntimeError):
                ae_check.observations(self.text.replace(old, new), self.args)


if __name__ == "__main__":
    unittest.main()
