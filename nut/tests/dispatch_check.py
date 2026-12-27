"""Exercise actual deobfuscated NetworkSystem and NetworkManager, without launching a game."""
import argparse
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("ring", ROOT / "nut/rc14b/summarize_stalls.py")
ring = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ring)


def need(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def check(path):
    rows, torn = ring.read(path)
    result = ring.report(rows, torn)
    need(not any(result[k] for k in (*ring.ISSUES, "missingEnd", "tornTail")), "incomplete evidence")
    steps = {4: ("packet", "#processPacket:"), 5: ("handler", "#onNetworkTick:"),
             6: ("lock", "#networkTick:"), 7: ("disconnect", "#onDisconnect:")}
    by_tick = {row["tick"]: row for row in result["slowest"]}
    for tick, (phase, method) in steps.items():
        item = by_tick[tick]
        need(item["phase"] == item["networkPhase"] == phase and item["networkPeakMs"] >= 600, "peak")
        need(item["packets"] == int(tick == 4) and item["managers"] == 1, "dispatch count")
        need(any(sample["phase"] == phase and sample["state"] == ("BLOCKED" if tick == 6 else "TIMED_WAITING")
                 and any(method in f for f in sample["frames"]) for sample in item["stacks"]), "stack")
    need(by_tick[4]["packet"].endswith("$Message") and by_tick[4]["handler"].endswith("$Handler"), "label")
    need(not any("neverRecord" in value for row in rows for value in row.values() if isinstance(value, str)),
         "payload leak")
    print("PASS: four actual dispatch stages mapped, retained samples", result["samples"])


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("dev", type=Path, help="compiled deobfuscated cauldron.jar")
    cli.add_argument("libraries", type=Path)
    args = cli.parse_args()
    libs = args.libraries.resolve(strict=True)
    deps = [args.dev.resolve(strict=True), libs / "net/minecraft/server/1.7.10/server-1.7.10.jar",
            next(libs.rglob("guava-17.0.jar")), *[p for p in sorted(libs.rglob("*.jar")) if "guava" not in p.name]]
    for enabled in (False, True):
        with tempfile.TemporaryDirectory() as folder:
            tmp = Path(folder)
            (tmp / ".nut-dispatch").touch()
            cp = os.pathsep.join(map(str, [tmp, *dict.fromkeys(deps)]))
            subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-proc:none", "-cp", cp, "-d", tmp,
                            ROOT / "nut/tests/tools/StallDispatch.java"], check=True, cwd=tmp, timeout=60)
            subprocess.run(["java", "-XX:ActiveProcessorCount=2", "-Xmx384m", "-Dnut.stallWatch=" + str(enabled).lower(),
                            "-cp", cp, "io.github.crucible.nut.StallDispatch"], cwd=tmp, timeout=60, check=True)
            path = tmp / "logs/CrucibleNut"
            if enabled:
                check(path)
            else:
                need(not list(path.glob("stalls-*.csv")), "disabled output")


if __name__ == "__main__":
    main()
