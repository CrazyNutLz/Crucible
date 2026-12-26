import gzip
import importlib.util
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import candidate_online

_script = Path(__file__).resolve().parents[1] / "rc14/inspect_clocks.py"
spec = importlib.util.spec_from_file_location("nut_rc_clocks", _script)
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)


def text(v):
    return struct.pack(">H", len(v)) + v


def group(name, content):
    return b"\x0a" + text(name) + content + b"\0"


def fixture(clock=50):
    fields = {b"DayTime": clock, b"rainTime": 50, b"thunderTime": 75, b"raining": 0, b"thundering": 1}
    payload = bytearray()
    config = ["time {"]
    for name, val in fields.items():
        kind, label = reader.FIELDS[name]
        value = str(val) if kind != 1 else str(bool(val)).lower()
        config.append(f"    {label}={value}")
        payload += bytes([kind]) + text(name) + val.to_bytes({1: 1, 3: 4, 4: 8}[kind], "big", signed=True)
    nested = b"\x09" + text(b"ItemData") + b"\x0a\0\0\0\x01\x08" + text(b"K") + text(b"a") + b"\0"
    nbt = group(b"", group(b"FML", nested) + group(b"Data", payload))
    config.extend(["}", "world {", "    I:dimId=1100", "}"])
    return "\n".join(config).encode(), gzip.compress(nbt)


class ClockAudit(unittest.TestCase):
    def test_consistency(self):
        cfg, blob = fixture()
        self.assertEqual((1, {}, {}), reader.inspect([(1100, cfg, blob)]))
        later = fixture(155)[1]
        self.assertEqual((1, {"DayTime": 1}, {1100: 105}), reader.inspect([(1100, cfg, later)]))
        mixed = cfg.replace(b"raining=false", b"raining=true")
        self.assertEqual((1, {"raining": 1}, {1100: 0}), reader.inspect([(1100, mixed, blob)]))
        cfg2 = cfg.replace(b"1100", b"1101").replace(b"\n", b"\r\n")
        self.assertEqual((2, {"DayTime": 1}, {1101: 105}), reader.inspect([(1100, cfg, blob), (1101, cfg2, later)]))

    def test_bad_metadata(self):
        cfg, blob = fixture()
        for damaged in (cfg.replace(b"1100", b"1101"), cfg.replace(b"worldTime", b"lost"),
                        cfg.replace(b"false", b"False"), cfg + cfg):
            with self.assertRaises(ValueError):
                reader.inspect([(1100, damaged, blob)])
        for bad in (blob[:-2], blob + blob, gzip.compress(b"\x0a\0\0\x09\0\x01a\x01\xff\xff\xff\xff")):
            with self.assertRaises(ValueError):
                reader.inspect([(1100, cfg, bad)])
        with self.assertRaises(ValueError):
            reader.inspect([(1100, cfg, blob)] * 2)
        with self.assertRaises(ValueError):
            reader.inspect([])

    def test_layout_and_missing_zip_entry(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            folder = root / "World/PERSONAL_DIM_1100"
            folder.mkdir(parents=True)
            cfg, blob = fixture()
            (folder / reader.CONFIG).write_bytes(cfg)
            (folder / "level.dat").write_bytes(blob)
            self.assertEqual((1, {}, {}), reader.inspect(reader.folders(root / "World")))
            target = root / "lab.zip"
            with zipfile.ZipFile(target, "x") as z:
                z.writestr("World/PERSONAL_DIM_1100/" + reader.CONFIG, cfg)
                z.writestr("World/other", b"unused")
            with self.assertRaises(ValueError):
                reader.inspect(reader.archives(target))
            with zipfile.ZipFile(target, "a") as z:
                z.writestr("World/PERSONAL_DIM_1100/level.dat", blob)
            before = target.read_bytes()
            self.assertEqual((1, {}, {}), reader.inspect(reader.archives(target)))
            self.assertEqual(before, target.read_bytes())

    def test_conflicting_dimension_paths(self):
        self.assertEqual(-1100, reader.dimension_id("PERSONAL_DIM_-1100"))
        self.assertEqual(0, reader.dimension_id("PERSONAL_DIM_0"))
        for name in ("01100", "-0", "2147483648", "-2147483649", "+1100", "1100 "):
            with self.assertRaises(ValueError):
                reader.dimension_id("PERSONAL_DIM_" + name)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp).resolve() / "mixed.zip"
            cfg, level = fixture()
            with zipfile.ZipFile(path, "x") as z:
                z.writestr("World/PERSONAL_DIM_1100/" + reader.CONFIG, cfg)
                z.writestr("World/PERSONAL_DIM_01100/level.dat", level)
            with self.assertRaises(ValueError):
                reader.inspect(reader.archives(path))

    def test_actual_vs_predicted(self):
        events = {(0, 100): [200000.] * 8, (0, 500): [200000. - 400 * 87.34375] * 8}
        cells = [200000. - 201 * 87.34375] * 8
        self.assertEqual(0, candidate_online.check_grid_clock(events, {}, 0, 300, cells))
        samples = {(0, 300): cells}
        self.assertEqual(8, candidate_online.check_grid_clock(events, samples, 0, 300, cells))
        for when in (299, 301):
            with self.assertRaises(ValueError):
                candidate_online.check_grid_clock(events, samples, 0, when, cells)
        for mode in ({}, samples):
            with self.assertRaises(ValueError):
                candidate_online.check_grid_clock(events, mode, 0, 300, cells[:7] + [cells[-1] + 1])

    def test_duplicate_scheduler_observation(self):
        line = "NutProbe aeScheduler index=0 clock=23 energy=1,2,3,4,5,6,7,8\n"
        self.assertEqual(8, candidate_online.scheduler_samples(line)[0, 23][-1])
        with self.assertRaises(ValueError):
            candidate_online.scheduler_samples(line * 2)


if __name__ == "__main__":
    unittest.main()
