"""Local-only comparison using a dedicated GTNH test fixture. Never launch the seed or a live server."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SEED = ROOT.parent / "PersonalDimensionProfiler/build/lab"
FILES = ("cauldron.yml", "tileentities.yml", "entities.yml")
COUNT = 5


def setup(folder, jar, configs, previous=None):
    if SEED.resolve() != SEED.absolute() or not (SEED / "Workload.java").is_file():
        raise ValueError("isolated seed missing")
    for name in ("config", "World", "mods", "falsepattern", "libraries"):
        source = previous if previous is not None and name == "World" else SEED
        shutil.copytree(source / name, folder / name, ignore=shutil.ignore_patterns("NutMSPT.*", "LabFixture.jar"))
    for pattern in ("forge-*-universal.jar", "minecraft_server*.jar", "lwjgl3ify-forgePatches.jar",
                    "crucible-java9args.txt", "Crucible.yml", "bukkit.yml", "spigot.yml", "eula.txt"):
        for f in SEED.glob(pattern):
            shutil.copyfile(f, folder / f.name)
    for name in FILES:
        shutil.copyfile(configs / name, folder / name)
    shutil.copyfile(jar, folder / jar.name)
    cfg = (SEED / "server.properties").read_text().replace("server-port=35972", "server-port=35974")
    cfg = cfg.replace("snooper-enabled=true", "snooper-enabled=false")
    for setting in ("server-ip=127.0.0.1", "server-port=35974", "white-list=true", "enable-rcon=false", "enable-query=false"):
        if setting not in cfg.splitlines():
            raise ValueError(setting)
    (folder / "server.properties").write_text(cfg)
    (folder / "config/NutMSPT.properties").write_text("pushUrl=\npublicUrl=\nliveSeconds=0\n")
    bukkit = folder / "bukkit.yml"
    data, n = re.subn(r"(?m)^  autosave: \d+", "  autosave: 90", bukkit.read_text("utf8"))
    assert n == 1
    bukkit.write_text(data, encoding="utf8")
    for name, value in [("bStats", "enabled: false"), ("PluginMetrics", "opt-out: true")]:
        sub = folder / "plugins" / name
        sub.mkdir(parents=True)
        (sub / "config.yml").write_text(value + "\n")
    subprocess.run(["javac", "-proc:none", "--release", "8", "-Xlint:-options", "-cp", jar, "-d", folder,
                    ROOT / "nut/tests/SaveProbe.java"], check=True)
    with zipfile.ZipFile(folder / "plugins/SaveProbe.jar", "w") as archive:
        archive.writestr("plugin.yml", "name: SaveProbe\nversion: '1'\nmain: nut.test.SaveProbe\n")
        archive.write(folder / "nut/test/SaveProbe.class", "nut/test/SaveProbe.class")


def test(jar, configs, mode, previous=None):
    folder = Path(tempfile.mkdtemp(prefix="nut-" + mode + "-", dir=ROOT / "build"))
    print(folder, flush=True)
    setup(folder, jar, configs, previous)
    cmd = ["java", "-XX:ActiveProcessorCount=3", "-Xms512M", "-Xmx2304M",
           "-Dcrucible.skipLibraryVerification=true", "-Duser.language=en"]
    if mode == "off":
        cmd += ["-Dnut.mergeWorldConfigs=false", "-Dnut.sparseChunks=false", "-Dnut.rangeChecks=false",
                "-Dnut.notifyIO=false"]
    if mode == "on":
        cmd += ["-Dnut.gzipWorkers=2", "-Dnut.parallelChunks=true", "-Dnut.packItemData=true",
                "-Dnut.unloadDelayTicks=900", "-Dnut.unloadsPerTick=1", "-Dnut.unloadTimings=true",
                "-Dnut.packUnloadItemData=true"]
    cmd += ["@crucible-java9args.txt", "-jar", jar.name, "nogui"]
    output = folder / "console.txt"
    def log():
        return output.read_text("utf8", errors="replace")
    with output.open("wb") as stream:
        proc = subprocess.Popen(cmd, cwd=folder, stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)
                                | getattr(subprocess, "BELOW_NORMAL_PRIORITY_CLASS", 0))
        try:
            until = time.monotonic() + 155
            while time.monotonic() < until and proc.poll() is None:
                if log().count("saveProbe events=") >= COUNT:
                    break
                time.sleep(.2)
            result = log()
            assert "[PDP] ready server=true entities=true blocks=true detail=true" in result
            assert result.count("saveProbe events=19 unique=19") == COUNT
            hashes = {name: hashlib.sha256((folder / name).read_bytes()).hexdigest() for name in FILES}
            proc.stdin.write(b"save-all\n")
            proc.stdin.flush()
            time.sleep(2)
        finally:
            if proc.poll() is None:
                proc.stdin.write(b"stop\n")
                proc.stdin.flush()
                try:
                    proc.wait(60)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
                    raise
    assert proc.returncode == 0 and "Unloading dimension 1100" in log()
    assert "CONSOLE: Save complete." in log() and "Could not save " not in log()
    if mode != "stock":
        rows = [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in result.splitlines() if "[NutSave] merged=" in line]
        assert len(rows) == COUNT and result.count("[NutSave] playersMs=") == COUNT
        for row in rows:
            assert row["complete"] == "true" and row["worlds"] == "19" and row["requests"] == "57", row
            assert row["attempts"] == ("3" if mode == "on" else "57"), row
            if mode == "on":
                assert int(row["itemDataHits"]) > 0 and row["itemDataInvalidations"] == "0", row
        shutdown = log().split("Stopping server")[-1]
        assert "[NutSave] merged=false complete=true worlds=19" in shutdown and "attempts=57" in shutdown
        for field in ("chunksMs", "eventsMs", "configMs", "worldPassMs"):
            print(mode, field, "median (excluding warmup)", statistics.median(float(r[field]) for r in rows[1:]))
    print(mode, "PASS", hashes, flush=True)
    return hashes, folder


if __name__ == "__main__":
    artifact, configs = [Path(arg).resolve(strict=True) for arg in sys.argv[1:3]]
    if sys.argv[3:] == ["stock"]:
        test(artifact, configs, "stock")
    else:
        original, _ = test(artifact, configs, "off")
        merged, folder = test(artifact, configs, "on")
        if original != merged:
            raise RuntimeError("config contents differ between modes")
        if sys.argv[3:]:
            if len(sys.argv) != 5 or sys.argv[3] != "--readback":
                raise ValueError("use --readback PATH_TO_OLD_CORE")
            legacy = Path(sys.argv[4]).resolve(strict=True)
            print("Reading back a separate copy of the optimized world with", legacy.name, flush=True)
            test(legacy, configs, "stock", folder)
