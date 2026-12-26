import importlib.util
from pathlib import Path
import tempfile
import unittest

_script = Path(__file__).resolve().parents[1] / "rc14/summarize_ticks.py"
spec = importlib.util.spec_from_file_location("read_rc14_history", _script)
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)
HEADER = ",".join(reader.HEADER) + "\n"


def sample(i, at, duration, save_count, save_ms, mean):
    gaps = 100 - int(i == 1)
    peak = max(12, save_ms)
    return (f"{at},{duration},{i},100,{gaps},{gaps * 50},20.0000,{mean},9,11,{peak},250,"
            f"{save_count},{save_count},0,{save_count},{save_ms},{save_ms},1048576,2097152,"
            f"4194304,{i},{i * 4},0\n")


class NumericRing(unittest.TestCase):
    def test_rollover_restart_and_save_weights(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td).resolve()
            a = sample(1, 5000, 5000, 0, 0, 5)
            b = sample(2, 10000, 10000, 1, 200, 7)
            c = sample(3, 15000, 15000, 2, 500, 16)
            d = sample(1, 20000, 5000, 0, 0, 6)
            (root / "ticks-7.csv").write_text(HEADER + a + b, "ascii")
            (root / "ticks-0.csv").write_text(HEADER + c + d, "ascii")
            (root / "unrelated.csv").write_bytes(b"ignore")
            before = {f.name: f.read_bytes() for f in root.iterdir()}
            groups = list(reader.segments(reader.load(root)))
            self.assertEqual([3, 1], list(map(len, groups)))
            row = reader.summary(groups[0])
            self.assertEqual(20, row["tps"])
            self.assertEqual(400, row["saveMeanMs"])
            self.assertAlmostEqual(1600 / 297, row["ordinaryMs"])
            self.assertEqual(8, row["gcMsDelta"])
            self.assertIsNone(reader.summary(groups[1])["gcMsDelta"])
            self.assertIsNone(reader.summary(groups[1])["saveMeanMs"])
            self.assertEqual(before, {f.name: f.read_bytes() for f in root.iterdir()})

    def test_gaps(self):
        a = sample(1, 5000, 5000, 0, 0, 5)
        for b in [sample(3, 10000, 10000, 0, 0, 6), sample(2, 20000, 20000, 0, 0, 6),
                  sample(2, 10000, 4500, 0, 0, 6)]:
            self.assertEqual(2, len(list(reader.segments(reader.parse((HEADER + b + a).encode())))))
        with self.assertRaises(ValueError):
            list(reader.segments(reader.parse((HEADER + a * 2).encode())))

    def test_corrupt_rows(self):
        line = sample(1, 5000, 5000, 0, 0, 5)
        for broken in (line[:-1], line + "0,0\n", line.replace("20.0000", "19.8"),
                       line.replace("20.0000", "nan"), line.replace(",9,11,", ",15,11,"),
                       line.replace("1048576", "10485760"), line.replace(",99,", ",100,")):
            with self.assertRaises(ValueError):
                reader.parse((HEADER + broken).encode())
        for data in (b"\n", b"unexpected header\n", b"x" * 2097152 + b"\n"):
            with self.assertRaises(ValueError):
                reader.parse(data)


if __name__ == "__main__":
    unittest.main()
