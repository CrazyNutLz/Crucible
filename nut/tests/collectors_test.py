from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import report_collectors as gc


def inputs(choice):
    record = dict(priority="BELOW_NORMAL_PRIORITY_CLASS",
                  jvm=["-XX:ActiveProcessorCount=4", "-Xms1G", "-Xmx9G", "-Duser.language=en"],
                  flags=["-Dnut.lab.tickSeries=true", gc.OPTIONS[choice]])
    return record, "[2026-12-20T13:00:00.012+0800][0.012s][info][gc] Using " + gc.NAMES[choice] + "\n"


class CollectorTest(unittest.TestCase):
    def test_validate(self):
        for key in gc.OPTIONS:
            record, log = inputs(key)
            gc.validate(key, record, log)
            for changed in ("", log + log, log.replace("Using", "Using other")):
                with self.assertRaises(ValueError):
                    gc.validate(key, record, changed)
            for bad in (dict(priority="NORMAL_PRIORITY_CLASS"), dict(jvm=[]), dict(flags=[]),
                        dict(flags=record["flags"] + [gc.OPTIONS[key]]),
                        dict(flags=record["flags"] + ["-XX:ParallelGCThreads=8"])):
                with self.assertRaises(ValueError):
                    gc.validate(key, dict(record, **bad), log)

    def test_exclusive_seal(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td).resolve()
            lab = root / "nut-pack-unit"
            lab.mkdir()
            (lab / ".isolated").touch()
            java = root / "bin/java"
            java.parent.mkdir()
            java.write_bytes(b"tool")
            (root / "release").write_text("runtime")
            record, text = inputs("g1")
            (lab / "writer-run.json").write_text(json.dumps(record))
            (lab / "gc-lab.log").write_text(text)
            (lab / "crucible-java9args.txt").write_text("test")
            (lab / "console.txt").write_text("completed")
            gc.seal(lab, java, "g1")
            gc.verify(lab, "g1")
            with self.assertRaises(FileExistsError):
                gc.seal(lab, java, "g1")
            with self.assertRaises(ValueError):
                gc.verify(lab, "parallel")
            for name in gc.SOURCES:
                path = lab / name
                original = path.read_bytes()
                path.write_bytes(original + b"bad")
                with self.assertRaises(ValueError):
                    gc.verify(lab, "g1")
                path.write_bytes(original)

    def test_compare(self):
        a, b = Path("a"), Path("b")
        with self.assertRaises(ValueError):
            gc.compare([a], [a])
        key = (("jdk", "args"), ("core", {"flag": True}), "id", {}, ["-Dkeep"], (1,), (2, 1), ())
        rows = dict(ordinaryMs=1, over50=0)
        for i in range(len(key)):
            other = list(deepcopy(key))
            other[i] = None
            with patch.object(gc, "measure", side_effect=[(key, rows), (tuple(other), rows)]):
                with self.assertRaises(ValueError):
                    gc.compare([a], [b])


if __name__ == "__main__":
    unittest.main()
