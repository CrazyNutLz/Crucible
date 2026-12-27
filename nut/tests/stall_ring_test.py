import importlib.util
import io
import json
import os
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("stalls", Path(__file__).resolve().parents[1] / "rc14b/summarize_stalls.py")
st = importlib.util.module_from_spec(spec)
spec.loader.exec_module(st)


def line(kind="end", **extra):
    fields = {k: "-" if k in st.TEXT else 0 for k in st.COLUMNS}
    fields.update(epochMs=1798349820000, runMs=1798349800000, kind=kind, phaseNs=-1, networkNs=-1)
    if kind != "ready":
        fields.update(id=45, tick=46, elapsedNs=900000000, phase="packet", phaseNs=500000000,
                      handler="a.Test", packet="C$Action")
    if kind == "end":
        fields.update(networkPhase="packet", networkNs=500000000, managers=1, packets=3, packetNs=700000000,
                      queueNs=100000000, worldsNs=100000000)
    else:
        fields.update({k: -1 for k in st.COUNTS + tuple(st.COSTS)})
        if kind == "stack":
            fields.update(state="BLOCKED", lock="a.Monitor", elapsedNs=600000000, phaseNs=220000000,
                          frames="java.lang.Thread#sleep0:-2|g.Class#onUpdate:99")
    fields.update(extra)
    return ",".join(str(fields[k]) for k in st.COLUMNS)


class StallRing(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root = Path(d.name)

    def slot(self, index, *rows, tail=""):
        path = self.root / f"stalls-{index}.csv"
        path.write_bytes(("\n".join((st.HEADER, *rows)) + "\n" + tail).encode("ascii"))
        return path

    def check_read(self, status):
        buf, err = io.StringIO(), io.StringIO()
        with redirect_stdout(buf), redirect_stderr(err):
            code = st.main([str(self.root), "--json"])
        self.assertEqual(code, status, err.getvalue())
        if status < 2:
            return json.loads(buf.getvalue())

    def test_unordered_rotations_and_restarts(self):
        self.slot(3, line("ready"), line("stack"))
        self.slot(0, line(), line("end", id=46, tick=47, elapsedNs=1300000000, packetNs=1100000000))
        self.slot(1, line("ready", runMs=1798349880000), line("end", runMs=1798349880000))
        q = self.check_read(0)
        self.assertEqual((q["runs"], q["completed"], q["samples"]), (2, 3, 1))
        self.assertEqual((q["network250"], q["network1000"]), (3, 1))
        worst = q["slowest"][0]
        self.assertEqual((worst["networkMs"], worst["networkPeakMs"]), (1200, 500))
        self.assertEqual(q["slowest"][1]["stacks"][0]["lock"], "a.Monitor")
        self.assertEqual(q["observedMs"]["packet"], 2500)

    def test_network_order_is_independent_of_saves(self):
        self.slot(0, line(), line(id=46, tick=47, elapsedNs=4100000000, phase="save", phaseNs=4000000000,
                                  saveNs=4000000000, queueNs=100000000, packetNs=0, worldsNs=0, packet="-",
                                  handler="-", networkPhase="queue", networkNs=90000000),
                  line("stack", id=47, tick=48, elapsedNs=1300000000))
        q = self.check_read(1)
        self.assertEqual(q["slowest"][0]["phasesMs"], {"save": 4000, "queue": 100})
        buf = io.StringIO()
        with redirect_stdout(buf):
            self.assertEqual(st.main([str(self.root), "--network", "--json"]), 1)
        z = json.loads(buf.getvalue())
        self.assertEqual(z["rankedBy"], "networkMs")
        self.assertEqual((z["completed"], z["missingEnd"], z["network250"]), (2, 1, 1))
        self.assertEqual([r["tick"] for r in z["slowest"]], [46])
        self.assertEqual(z["slowest"][0]["phasesMs"], {"packet": 700, "queue": 100, "worlds": 100})

    def test_missing_end_and_moving_sample(self):
        self.slot(0, line("stack", phase="-", phaseNs=-1, packet="-", handler="-"), tail="broken")
        q = self.check_read(1)
        self.assertEqual((q["missingEnd"], q["tornTail"], q["completed"]), (1, 1, 0))
        self.assertIsNone(q["slowest"][0]["networkMs"])
        self.assertEqual(q["observedMs"], {})

    def test_enclosing_command_is_visible_after_deep_registry_frames(self):
        frames = ["a.Class#serialize:137"] * 11 + ["org.bukkit.command.defaults.SaveCommand#execute:30"]
        self.slot(0, line("stack", phase="players", packet="-", handler="-", frames="|".join(frames)),
                  line(phase="players", playersNs=500000000, elapsedNs=1400000000))
        buf = io.StringIO()
        with redirect_stdout(buf):
            self.assertEqual(st.main([str(self.root)]), 0)
        self.assertIn("phase=players step=500.00ms", buf.getvalue())
        self.assertIn("dedicated console commands", buf.getvalue())
        self.assertIn(frames[-1], buf.getvalue())

    def test_lost_counters_are_per_process(self):
        self.slot(2, line("end", writeFailures=1, sampleFailures=1),
                  line("end", id=88, tick=89, dropped=1, writeFailures=3, sampleFailures=1))
        q = self.check_read(1)
        self.assertEqual((q["dropped"], q["writeFailures"], q["sampleFailures"]), (1, 3, 1))

    def test_corruption(self):
        self.check_read(2)
        for text in (line(phase="unexpected"), line(elapsedNs=250), line(phaseNs=-1), line(networkNs=600000000),
                     line(packet="bad\tvalue"), line("stack", frames="Class#x:01|bad,input"),
                     line("stack", state="user"), line("stack", lock="a/f"), line("stack", phaseNs=600000001),
                     line("ready", packets=1), line("stack", frames="|".join(["a#s:1"] * 25)),
                     line("end", networkPhase="queue", networkNs=800000000), line(tick=2**31),
                     line("end", dropped=-1), line("end", id=2**63), line("end", epochMs=2**63-1)):
            with self.subTest(text=text):
                self.slot(0, text)
                self.check_read(2)
        for rows in ((line(), line()), (line(), line("stack", tick=7)), (line("ready"), line("ready")),
                     (line("stack"), line("stack")), (line(), line("stack", elapsedNs=1300000000))):
            self.slot(0, *rows)
            self.check_read(2)
        self.slot(0, line()).write_bytes(b"unexpected\n")
        self.check_read(2)
        self.slot(0, line()).write_bytes(b"\0" * (st.LIMIT + 1))
        self.check_read(2)

    def test_periodic(self):
        def sample(**extra):
            fields = dict(epochMs=1798349820000, runMs=1798349800000, id=1, tick=1,
                          phase="worlds", elapsedNs=30000000, state="RUNNABLE", lock="-", captureNs=120000,
                          chances=4, other=2, moving=1, failures=0, frames="X#m:42|X#m:43|Y#worker:6")
            fields.update(extra)
            return ",".join(str(fields[k]) for k in st.SAMPLES)
        a = sample()
        b = sample(id=9, tick=10, chances=5, state="BLOCKED", lock="a.b.Lock")
        c = sample(id=20, tick=21, chances=6, phase="serverEnd", captureNs=24000000)
        self.slot(1, line("ready"))
        out = self.root / "samples-7.csv"
        out.write_text("\n".join([",".join(st.SAMPLES), c, a, b, ""]), encoding="ascii", newline="\n")
        rows, torn = st.read(self.root, samples=True)
        result = st.sample_report(rows, torn)
        self.assertEqual(result["retained"], 3)
        self.assertEqual(result["costlyRetained"], 1)
        costly = st.parse_sample(c)
        split = [dict(costly, runMs=costly["runMs"] + i) for i in range(3)]
        self.assertEqual(st.sample_report(split)["runsWithThreeCostly"], 0)
        joined = [dict(costly, id=20 + i, tick=21 + i, chances=6 + i) for i in range(3)]
        self.assertEqual(st.sample_report(joined)["runsWithThreeCostly"], 1)
        self.assertEqual(result["phases"]["worlds"]["inclusive"], {"X#m": 2, "Y#worker": 2})
        self.assertEqual(result["phases"]["serverEnd"]["head"], {"X#m": 1})
        self.assertEqual(result["phases"]["worlds"]["states"], {"RUNNABLE": 1, "BLOCKED": 1})
        self.assertEqual(self.check_read(0)["completed"], 0)
        buf = io.StringIO()
        with redirect_stdout(buf):
            self.assertEqual(st.main([str(self.root), "--samples", "--json"]), 0)
        self.assertEqual(json.loads(buf.getvalue()), result)
        with self.assertRaises(ValueError):
            st.sample_report(rows + [rows[0]])
        with self.assertRaises(ValueError):
            st.sample_report([st.parse_sample(a), st.parse_sample(sample(id=8, chances=5, moving=2))])
        for value in (sample(phase="packet"), sample(elapsedNs=250000000), sample(captureNs=-1),
                      sample(chances=3), sample(lock="bad lock"), sample(frames="bad trace"), sample(state="oops")):
            with self.subTest(value=value), self.assertRaises(ValueError):
                st.parse_sample(value)

    def test_redirect_and_outside_files(self):
        self.slot(1, line("ready"))
        (self.root / "ticks-0.csv").write_text("ignored")
        self.assertEqual(self.check_read(0)["completed"], 0)
        alias = self.root / "stalls-2.csv"
        try:
            os.link(self.root / "ticks-0.csv", alias)
        except OSError as exc:
            self.skipTest(str(exc))
        self.check_read(2)


if __name__ == "__main__":
    unittest.main()
