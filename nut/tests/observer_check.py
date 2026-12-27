"""Run release-jar rotation, concurrent handoff and real-time checks. No game is started."""
import argparse
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile

TOOLS = Path(__file__).resolve().parent / "tools"
SPEC = importlib.util.spec_from_file_location("reader", TOOLS.parents[1] / "rc14b/summarize_stalls.py")
reader = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(reader)


def need(ok, message):
    if not ok:
        raise RuntimeError(message)


def reports(path, network=False):
    events, tail = reader.read(path)
    periodic, partial = reader.read(path, samples=True)
    slow = reader.report(events, tail, network=network)
    hot = reader.sample_report(periodic, partial)
    need(not any(slow[k] for k in (*reader.ISSUES, "missingEnd", "tornTail")), "incomplete events")
    need(not partial and not hot["failures"], "incomplete periodic data")
    return events, periodic, slow, hot


def duration(path):
    _, _, slow, hot = reports(path, network=True)
    need(slow["samples"] == 6 and slow["runs"] == slow["completed"] == slow["ready"] == 1, "long tick")
    need(list(hot["phases"]) == ["serverEnd"] and hot["retained"] >= 1, "server END")
    case, = slow["slowest"]
    need(case["tick"] == 5000 and case["managers"] == case["packets"] == 1 and case["errors"] == 0, "counters")
    need(case["phase"] == case["networkPhase"] == "packet" and case["networkPeakMs"] >= 26000, "peak")
    need(case["packet"].endswith("$Message") and case["handler"].endswith("$Callback"), "class labels")
    for offset, sample in zip([400, 800, 2000, 5000, 12000, 24000], case["stacks"], strict=True):
        need(sample["ms"] >= offset and sample["phase"] == "packet" and sample["state"] == "TIMED_WAITING",
             "capture offset or phase")
        need(sample["packet"] == case["packet"] and sample["handler"] == case["handler"]
             and any("StallDuration#blockedCallback:" in frame for frame in sample["frames"]), "callback stack")
    print("PASS capture times (ms)", [round(s["ms"], 2) for s in case["stacks"]], flush=True)


def rotation(path, resumed):
    rows, periodic, slow, hot = reports(path)
    need(slow["runs"] == hot["runs"] == 1 + int(resumed), "retained processes")
    need(slow["samples"] in (slow["completed"] - 1, slow["completed"]), "pairs after wrap")
    latest = max(row["runMs"] for row in rows)
    tick = max(row["tick"] for row in rows if row["runMs"] == latest)
    need(tick == (161 if resumed else 10201) and max(row["tick"] for row in periodic
         if row["runMs"] == latest) == tick - 1, "newest records")
    if resumed:
        need(sum(row["runMs"] == latest for row in periodic) == 80, "periodic after resume")
        need(sum(row["runMs"] == latest and row["kind"] == "end" for row in rows) == 20, "events after resume")
    print("PASS retained events / samples", slow["completed"], hot["retained"], flush=True)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("jar", type=Path, help="trusted RC.2 server JAR, JDK 21 on PATH")
    args = cli.parse_args()
    jar = args.jar.resolve(strict=True)
    names = ("StallHandoffStress", "StallRotation", "StallDuration")
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        cp = os.pathsep.join((str(root), str(jar)))
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-Xlint:-options", "-proc:none",
                        "-cp", cp, "-d", root, *(TOOLS / (name + ".java") for name in names)],
                       check=True, cwd=root, timeout=60)

        def launch(name, marker, *params, flags=()):
            work = root / marker
            work.mkdir(exist_ok=True)
            (work / (".nut-" + marker + "-lab")).touch()
            subprocess.run(["java", "-XX:ActiveProcessorCount=1", "-Xmx96m", "-Dnut.stallWatch=true",
                            *flags, "-cp", cp, "io.github.crucible.nut." + name, *params],
                           cwd=work, check=True, timeout=90)
            return work / "logs/CrucibleNut"

        for options in (["-Xint"], ["-XX:ActiveProcessorCount=2"], ["-XX:TieredStopAtLevel=1"]):
            launch("StallHandoffStress", "stress", flags=options)
        for mode in ("fill", "resume"):
            rotation(launch("StallRotation", "ring", mode), mode == "resume")
        duration(launch("StallDuration", "duration", flags=["-Dnut.hotSampleSeconds=10"]))


if __name__ == "__main__":
    main()
