"""Local-only comparison using a dedicated GTNH test fixture. Never launch the seed or a live server."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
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


def tested_profile(source, artifact):
    from archive_lab import BUILD, NUT, check_profile, sha

    lab = source.resolve(strict=True)
    if (lab.parent != BUILD or not lab.name.startswith("nut-pack-") or not (lab / ".passed").read_bytes()
            or (lab / ".passed").read_bytes() != (lab / ".isolated").read_bytes()):
        raise ValueError("use a stopped, successful lab")
    recorded = json.loads((lab / "writer-run.json").read_text("utf8"))
    tested = lab / artifact.name
    if (tested.resolve() != tested or not artifact.is_relative_to(BUILD)
            or sha(artifact.read_bytes()) != recorded["jar"] or sha(tested.read_bytes()) != recorded["jar"]):
        raise ValueError("the candidate must be the same tested JAR")
    flags = (NUT / "isolated-1.2.jvmargs").read_bytes()
    print("verified exact profile options", check_profile(flags, recorded))
    return [s.strip() for s in flags.decode("utf8").splitlines() if s.strip().startswith("-Dnut.")]


def mod_hashes(folder):
    return {f.relative_to(folder): hashlib.sha256(f.read_bytes()).digest()
            for f in (folder / "mods").rglob("*.jar")}


def test(jar, configs, mode, previous=None, settings=None):
    folder = Path(tempfile.mkdtemp(prefix="nut-" + mode + "-", dir=ROOT / "build"))
    print(folder, flush=True)
    setup(folder, jar, configs, previous)
    cmd = ["java", "-XX:ActiveProcessorCount=3", "-Xms512M", "-Xmx2304M",
           "-Dcrucible.skipLibraryVerification=true", "-Duser.language=en"]
    if mode == "off":
        cmd += ["-Dnut.mergeWorldConfigs=false", "-Dnut.sparseChunks=false", "-Dnut.rangeChecks=false",
                "-Dnut.notifyIO=false"]
    if settings is not None:
        if mode != "on":
            raise ValueError("only the optimized pass can take candidate options")
        cmd += settings
    elif mode == "on":
        cmd += ["-Dnut.gzipWorkers=2", "-Dnut.parallelChunks=true", "-Dnut.packItemData=true",
                "-Dnut.unloadDelayTicks=900", "-Dnut.unloadsPerTick=1", "-Dnut.unloadTimings=true",
                "-Dnut.packUnloadItemData=true"]
    cmd += ["@crucible-java9args.txt", "-jar", jar.name, "nogui"]
    before = mod_hashes(folder)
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
    after = mod_hashes(folder)
    if not before or any(after.get(name) != value for name, value in before.items()):
        raise RuntimeError("an original fixture MOD changed")
    print(mode, "original fixture MODs unchanged", len(before))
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
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("artifact", type=Path)
    cli.add_argument("configs", type=Path)
    cli.add_argument("mode", choices=["stock"], nargs="?")
    cli.add_argument("--readback", type=Path, help="read a copy with the provided older core")
    cli.add_argument("--profile-from", type=Path, help="use 1.2 settings only if matched by this completed pack lab")
    args = cli.parse_args()
    artifact = args.artifact.resolve(strict=True)
    configs = args.configs.resolve(strict=True)
    if args.mode == "stock":
        if args.readback or args.profile_from:
            cli.error("stock is a standalone run")
        test(artifact, configs, "stock")
    else:
        legacy = args.readback.resolve(strict=True) if args.readback else None
        settings = tested_profile(args.profile_from, artifact) if args.profile_from else None
        original, _ = test(artifact, configs, "off")
        merged, folder = test(artifact, configs, "on", settings=settings)
        if original != merged:
            raise RuntimeError("config contents differ between modes")
        if legacy:
            print("Reading back a separate copy of the optimized world with", legacy.name, flush=True)
            _, restored = test(legacy, configs, "stock", folder)
            if settings is not None:
                from small_rollback import verify
                verify(folder, restored)
