"""Read a local full-pack JFR on the same host and time zone as the lab, using JDK 21."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile


BUILD = Path(__file__).resolve().parents[2] / "build"
TOOL = Path(__file__).with_name("tools") / "HotStacks.java"


def bounds(text, skip):
    checkpoints = re.findall(r"NutProbe checkpoint ms=(\d+)", text)
    if len(checkpoints) != 1 or skip < 0:
        raise ValueError("A single final checkpoint and a nonnegative warmup are required")
    end = int(checkpoints[0])
    stamp = datetime.datetime.fromtimestamp(end / 1000)
    marker = r"NutProbe ready " if not skip else rf"NutProbe round={skip} "
    times = re.findall(r"^\[(\d\d):(\d\d):(\d\d)\][^\n]*?" + marker, text, re.M)
    if len(times) != 1:
        raise ValueError("Ambiguous warmup boundary")
    h, m, s = map(int, times[0])
    first = stamp.replace(hour=h, minute=m, second=s, microsecond=0)
    if first > stamp:
        first -= datetime.timedelta(days=1)
    # The log has seconds, not milliseconds. Exclude that partial second.
    start = int(first.timestamp() * 1000) + 1000
    if not 0 < end - start < 3600000:
        raise ValueError("No matching steady-state interval")
    return start, end


def analyze(folder, recording, skip, top, method):
    if (folder.parent != BUILD or not folder.name.startswith("nut-pack-") or folder.resolve() != folder
            or not recording.is_relative_to(BUILD) or recording.resolve() != recording
            or recording.suffix != ".jfr" or not recording.is_file()):
        raise ValueError("Only a local isolated lab and a recording under build are supported")
    marker = (folder / ".passed").read_bytes()
    if not marker.strip().isdigit() or marker != (folder / ".isolated").read_bytes():
        raise ValueError("Unverified lab")
    jar, = folder.glob("Crucible-*-server.jar")
    run = json.loads((folder / "writer-run.json").read_text("utf8"))
    if jar.resolve() != jar or hashlib.sha256(jar.read_bytes()).hexdigest() != run["jar"]:
        raise ValueError("Core identity mismatch")
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    start, end = bounds(text, skip)
    if not 1 <= top <= 200 or not re.fullmatch(r"[\w.$<>]*", method):
        raise ValueError("Expected 1..200 rows and an optional method name")
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="nut-hot-") as classes:
        subprocess.run(["javac", "-J-XX:ActiveProcessorCount=2", "-proc:none", "-d", classes, TOOL], check=True)
        subprocess.run(["java", "-XX:ActiveProcessorCount=2", "-Xmx384M", "-cp", classes, "HotStacks",
                        recording, str(start), str(end), str(top), method, folder, jar.name], check=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("lab", type=Path)
    cli.add_argument("recording", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--top", default=20, type=int)
    cli.add_argument("--method", default="", help="require a frame with this substring")
    args = cli.parse_args()
    analyze(args.lab.absolute(), args.recording.absolute(), args.skip, args.top, args.method)
