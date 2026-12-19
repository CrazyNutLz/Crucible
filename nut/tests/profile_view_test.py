"""Profile rendering must not copy log text, paths or executable sample content."""
import base64
import hashlib
import json
import re
import unittest

from profile_view import number, ranked, render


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
