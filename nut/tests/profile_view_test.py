"""Profile rendering must not copy log text, paths or executable sample content."""
import base64
import hashlib
import json
import re
import unittest

from profile_view import CORE, QUERIES, number, ranked, render


class ViewTest(unittest.TestCase):
    def test_isolated_script(self):
        value = [{"marker": "</script><img src=x>&", "dim": -1}]
        html = render(value)
        block, = re.findall(r'<script type="application/json" id="sample">(.*?)</script>', html, re.S)
        self.assertEqual(value, json.loads(block))
        self.assertFalse(any(c in block for c in "<>&"))
        code, = re.findall(r"<script>(.*?)</script>", html, re.S)
        digest = base64.b64encode(hashlib.sha256(code.encode("utf8")).digest()).decode("ascii")
        self.assertIn("script-src 'sha256-" + digest + "'", html)
        self.assertIn("default-src 'none'", html)
        self.assertNotIn(".innerHTML", code)
        self.assertNotIn("fetch(", code)

    def test_version_gate(self):
        for version in ("1.2.0", "1.3.0"):
            self.assertEqual(CORE.fullmatch(f"Crucible-1.7.10-nut-{version}-dev-123abcd-server.jar")[1], "123abcd")
        for version in ("1.4.0", "1.3", "1.3.0-test", "1.1.1"):
            self.assertIsNone(CORE.fullmatch(f"Crucible-1.7.10-nut-{version}-dev-123abcd-server.jar"))

    def test_server_handler(self):
        row = dict(calls="8", totalNs="920", peakNs="225", method="grid.Scheduler.tick", phase="END")
        out = ranked(row, "server")
        self.assertEqual((out["count"], out["total"], out["type"]), (8, 920, "grid.Scheduler.tick"))
        with self.assertRaises(RuntimeError):
            ranked(dict(row, phase="WORLD"), "server")

    def test_queries(self):
        values = {k: "3" for k in QUERIES}
        row = dict(samples="4", sampledNs="1000", peakNs="320", meta="261",
                   type="example.Fixture", at="-1,0,66,2", qCross="2", qNoise="unused", **values)
        self.assertEqual(ranked(row, "machine")["queries"], {k: int(v) for k, v in {**values, "qCross": "2"}.items()})
        self.assertNotIn("queries", ranked(row, "pos"))
        self.assertEqual(ranked(dict(row, qLocal="7"), "machine")["queries"]["qLocal"], 7)
        with self.assertRaises(RuntimeError):
            ranked(dict(row, qBlock="-1"), "machine")
        del row["qCross"]
        with self.assertRaises(RuntimeError):
            ranked(row, "machine")

    def test_ranked(self):
        row = dict(samples="4", sampledNs="1000", peakNs="320", meta="-1",
                   type="example.Fixture$Nested", at="-1,-100,66,2", unused="local path")
        machine = ranked(row, "machine")
        self.assertNotIn("unused", machine)
        self.assertNotIn("at", machine)
        self.assertEqual(ranked(row, "pos")["at"], [-1, -100, 66, 2])
        for bad in (dict(samples="0"), dict(peakNs="240"), dict(peakNs="1001"),
                    dict(type="file:/local"), dict(type="<script>()"), dict(at="1,2,3")):
            with self.assertRaises((ValueError, RuntimeError)):
                ranked({**row, **bad}, "pos")
        for invalid in ("-10", "0.5", str(2**53)):
            with self.assertRaises((ValueError, RuntimeError)):
                number(invalid)


if __name__ == "__main__":
    unittest.main()
