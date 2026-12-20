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

    def test_four_inputs(self):
        from itertools import permutations
        from copy import deepcopy
        expected = dict(zip(ae_check.KINDS, range(13000, 12996, -1)))
        for order in permutations(expected):
            cell = {b"it": 4, b"ic": sum(expected.values())}
            for i, key in enumerate(order):
                cell[b"@%d" % i] = expected[key]
                cell[b"#%d" % i] = {b"Craft": 0, b"Cnt": expected[key], b"id": key,
                                     b"Count": 0, b"Damage": 0, b"Req": 0}
            self.assertEqual(ae_check.contents(cell, 13000, 4), cell)
            for k, v in ((b"it", 3), (b"ic", 52000), (b"@3", 1), (b"@4", 1), (b"#0", cell[b"#1"])):
                with self.assertRaises(RuntimeError):
                    ae_check.contents(cell | {k: v}, 13000, 4)
            swapped = deepcopy(cell)
            a, b = swapped[b"#0"], swapped[b"#1"]
            a[b"Cnt"], b[b"Cnt"] = b[b"Cnt"], a[b"Cnt"]
            swapped[b"@0"], swapped[b"@1"] = a[b"Cnt"], b[b"Cnt"]
            with self.assertRaises(RuntimeError):
                ae_check.contents(swapped, 13000, 4)

    def test_shared_layout(self):
        for count in (1, 4):
            sites = ae_check.locations(84, count)
            self.assertEqual(len(sites), (count + 2) * 84)
            for i in range(84):
                local = set(ae_check.network(i, count))
                for x, y, z in local:
                    self.assertTrue(0 <= x < 16 and 0 <= z < 16 and 180 <= y < 200)
                    for dx, dy, dz in ((1, 0, 0), (0, 1, 0), (0, 0, 1)):
                        self.assertNotIn((x + dx, y + dy, z + dz), sites - local)
            for i in range(84):
                _, drive, *ports = ae_check.network(i, count)
                self.assertEqual(len(ports), count)
                for pos in ports:
                    self.assertEqual(sum(abs(a - b) for a, b in zip(drive, pos)), 1)

    def test_shared_progress(self):
        self.args.ae_ports = 4
        totals = [sum(16384 - 4 * g - p for g in range(4)) for p in range(4)]
        terminal = f"grids=4 delivered={sum(totals)} finished=16"
        detail = "ports=4 items=" + ",".join(map(str, totals))
        text = "\n".join((
            "NutProbe ae round=0 grids=0 delivered=0 finished=0 charge=0.0 ports=4 items=0,0,0,0",
            "NutProbe ae supplied=4",
            "NutProbe ae round=1 grids=4 delivered=1024 finished=0 charge=5000000.0 ports=4 items=256,256,256,256",
            f"NutProbe ae round=2 {terminal} charge=4000000.0 {detail}",
            f"NutProbe ae round=3 {terminal} charge=3999100.0 {detail}"))
        self.assertEqual(ae_check.observations(text, self.args)[1], sum(totals))
        for old, new in (("ports=4", "ports=1"), ("finished=16", "finished=4"),
                         ("256,256", "250,250"), (str(totals[1]), str(totals[2])), ("items=", "dropped=")):
            with self.assertRaises(RuntimeError):
                ae_check.observations(text.replace(old, new), self.args)
        self.args.ae_ports = 1
        with self.assertRaises(RuntimeError):
            ae_check.observations(text, self.args)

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
        args = SimpleNamespace(dimensions=1, ae_lines=2, ae_items=16384, ae_standard=False)
        with patch("ae_check.registry", return_value=SimpleNamespace(capacity=16000000)), patch("ae_check.snapshot"), \
                patch("ae_check.check_chunk", return_value=[99.0, 98.5]):
            ae_check.readback(Path("unused"), args, {"charge": 195.0}, row)
            for log in ("", row + "\n" + row, row.replace("99.0,98.5", "98.5,99.0"),
                        row.replace("99.0", "nan"), row.replace("aeLoaded", "aeStored")):
                with self.assertRaises(RuntimeError):
                    ae_check.readback(Path("unused"), args, {"charge": 195.0}, log)
            with self.assertRaises(RuntimeError):
                ae_check.readback(Path("unused"), args, {"charge": 198.0}, row)

    def test_finite_cell_registry(self):
        names = [b"\x01appliedenergistics2:tile." + name for name in
                 (b"BlockDenseEnergyCell", b"BlockEnergyCell", b"BlockDrive", b"BlockIOPort", b"BlockCreativeEnergyCell")]
        names.append(b"\x02appliedenergistics2:item.ItemAdvancedStorageCell.256k")
        entries = [{b"K": key, b"V": i + 10} for i, key in enumerate(names)]
        for standard, capacity in ((False, 16000000), (True, 2000000)):
            ids = ae_check.resolve_ids(entries, standard)
            self.assertEqual(ids.blocks, (10 + int(standard), 12, 13))
            self.assertEqual(ids.item, 15)
            self.assertEqual(ids.capacity, capacity)
            self.assertEqual(ids.power_tile, names[int(standard)].split(b".")[-1])
            row = "NutProbe aeStored index=0 clock=100 energy="
            self.assertEqual(ae_check.states(row + str(capacity), 1, 1, capacity)[0], (100, [capacity]))
            for value in (0, -0.5, capacity + 0.5, "inf", "nan"):
                with self.assertRaises(RuntimeError):
                    ae_check.states(row + str(value), 1, 1, capacity)
            with self.assertRaises(RuntimeError):
                ae_check.resolve_ids(entries + [entries[int(standard)]], standard)
            with self.assertRaises(RuntimeError):
                ae_check.resolve_ids(entries[2:], standard)

    def test_invalid_supply(self):
        for old, new in (("supplied=4", "supplied=3"), ("round=1", "round=2"), ("grids=4", "grids=2"),
                         ("65530", "65531"), ("65530", "65529"), ("3999100.0", "4E6"),
                         ("5000000.0", "inf"), ("3999100.0", "nan"), ("finished=4", "finished=3")):
            with self.subTest(old=old, new=new), self.assertRaises(RuntimeError):
                ae_check.observations(self.text.replace(old, new), self.args)


if __name__ == "__main__":
    unittest.main()
