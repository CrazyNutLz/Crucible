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


def bounds(text, skip, until=None):
    checkpoints = re.findall(r"NutProbe checkpoint ms=(\d+)", text)
    if len(checkpoints) != 1 or skip < 0:
        raise ValueError("A single final checkpoint and a nonnegative warmup are required")
    end = int(checkpoints[0])
    stamp = datetime.datetime.fromtimestamp(end / 1000)

    def marker_ms(index):
        marker = r"NutProbe ready " if not index else rf"NutProbe round={index} "
        times = re.findall(r"^\[(\d\d):(\d\d):(\d\d)\][^\n]*?" + marker, text, re.M)
        if len(times) != 1:
            raise ValueError("Missing or repeated sample boundary")
        h, m, s = map(int, times[0])
        point = stamp.replace(hour=h, minute=m, second=s, microsecond=0)
        if point > stamp:
            point -= datetime.timedelta(days=1)
        return int(point.timestamp() * 1000)

    # Discard both partial log seconds. Without --until the checkpoint has ms precision.
    start = marker_ms(skip) + 1000
    if not 0 < end - start < 3600000:
        raise ValueError("No matching steady-state interval")
    if until is not None:
        if until <= skip:
            raise ValueError("Last included round must be after warmup")
        stop = marker_ms(until)
        if not start < stop <= end:
            raise ValueError("No complete seconds in requested sample range")
        end = stop
    return start, end


def check_filters(top, method, allocated):
    if not 1 <= top <= 200 or not re.fullmatch(r"[\w.$<>]*", method):
        raise ValueError("Expected 1..200 rows and an optional method name")
    if allocated and not re.fullmatch(r"(?:[\w.$]+|\[+(?:[ZBCDFIJS]|L[\w.$]+;))", allocated):
        raise ValueError("Expected an exact JFR allocation type, including array descriptors")


def analyze(folder, recording, skip, top, method, until=None, allocated=""):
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
    start, end = bounds(text, skip, until)
    check_filters(top, method, allocated)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="nut-hot-") as classes:
        subprocess.run(["javac", "-J-XX:ActiveProcessorCount=2", "-proc:none", "-d", classes, TOOL], check=True)
        subprocess.run(["java", "-XX:ActiveProcessorCount=2", "-Xmx384M", "-cp", classes, "HotStacks",
                        recording, str(start), str(end), str(top), method, folder, jar.name, allocated], check=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("lab", type=Path)
    cli.add_argument("recording", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--until", type=int, help="last included lab round, omitting its partial final second")
    cli.add_argument("--top", default=20, type=int)
    cli.add_argument("--method", default="", help="require a frame with this substring")
    cli.add_argument("--allocated", default="", help="restrict detailed output to this exact JFR allocation type")
    args = cli.parse_args()
    analyze(args.lab.absolute(), args.recording.absolute(), args.skip, args.top, args.method, args.until, args.allocated)
