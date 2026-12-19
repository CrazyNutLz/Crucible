"""Reproducible, loopback-only GTNH 2.9.0 save/restart tests. No live server input."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import tempfile
import time
import zipfile

from lab import ROOT, SEED, FILES
from level_check import compare

PACK_HASH = "0ab3de26e4d0de80a2df286916570d9af31c3394cb1f44aee8b9aa1f2ead9831"
BUILD = ROOT / "build"


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def sha(path):
    with path.open("rb") as stream:
        h = hashlib.sha256()
        for b in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(b)
        return h.hexdigest()


def check_tree(path):
    require(path.is_dir() and path.absolute() == path.resolve(), "Use a real isolated directory")
    for root, dirs, files in os.walk(path):
        for name in dirs + files:
            p = Path(root) / name
            require(not p.is_symlink() and not (getattr(p.lstat(), "st_file_attributes", 0) & 1024), p)


def setup(args):
    require(sha(args.archive) == PACK_HASH, "Expected unmodified GTNH 2.9.0 Java 17-26 server zip")
    require((SEED / "Workload.java").is_file() and SEED.resolve() == SEED.absolute(), "Lab sample missing")
    require(BUILD.resolve() == BUILD and (SEED / "eula.txt").read_text().splitlines()[-1] == "eula=true",
            "Check the existing lab and its server-owner EULA setting")
    folder = Path(tempfile.mkdtemp(dir=BUILD, prefix="nut-pack-"))
    print(folder, flush=True)
    (folder / ".isolated").write_text(str(args.dimensions))
    with zipfile.ZipFile(args.archive) as z:
        for name in z.namelist():
            if name.startswith(("mods/", "config/", "serverutilities/", "libraries/", "forge-",
                                "minecraft_server.", "lwjgl3ify-forgePatches.jar")):
                z.extract(name, folder)
    for name in ("libraries", "falsepattern"):
        check_tree(SEED / name)
        shutil.copytree(SEED / name, folder / name, dirs_exist_ok=True)
    for name in ("crucible-java9args.txt", "eula.txt", "spigot.yml", "Crucible.yml", *FILES):
        src = SEED / name
        require(src.resolve() == src, src)
        shutil.copyfile(src, folder / name)
    for name in ("bStats", "PluginMetrics"):
        sub = folder / "plugins" / name
        sub.mkdir(parents=True)
        (sub / "config.yml").write_text("enabled: false\nopt-out: true\n")
    (folder / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port=35978\nlevel-name=World\nlevel-type=FLAT\nlevel-seed={args.seed}\n"
        "white-list=true\nonline-mode=true\nenable-rcon=false\nenable-query=false\nmax-players=1\n"
        "snooper-enabled=false\nview-distance=3\ngenerate-structures=false\npause-when-empty-seconds=-1\n")
    (folder / "whitelist.json").write_text("[]")
    bukkit, edits = re.subn(r"(?m)^  autosave: \d+", "  autosave: " + str(args.period),
                           (SEED / "bukkit.yml").read_text("utf8"))
    require(edits == 1, "autosave")
    (folder / "bukkit.yml").write_text(bukkit, encoding="utf8")
    if args.base:
        previous = args.base.resolve(strict=True)
        require(previous.parent == BUILD and previous.name.startswith("nut-pack-")
                and (previous / ".passed").read_text() == str(args.dimensions), "Not a completed test run")
        check_tree(previous / "World")
        shutil.copytree(previous / "World", folder / "World")
    else:
        source = SEED / "World/PERSONAL_DIM_1100/personalspace_metadata.cfg"
        require(source.resolve() == source, source)
        for dim in range(1100, 1100 + args.dimensions):
            sub = folder / "World" / ("PERSONAL_DIM_" + str(dim))
            sub.mkdir(parents=True)
            data = source.read_text().replace("I:dimId=1100", "I:dimId=" + str(dim))
            require("I:dimId=" + str(dim) in data, "missing test dimension")
            (sub / source.name).write_text(data)
    shutil.copyfile(args.jar, folder / args.jar.name)
    subprocess.run(["javac", "-proc:none", "--release", "8", "-Xlint:-options", "-cp", args.jar,
                    "-d", folder, ROOT / "nut/tests/InventoryProbe.java"], check=True)
    with zipfile.ZipFile(folder / "plugins/InventoryProbe.jar", "w") as archive:
        archive.writestr("plugin.yml", "name: InventoryProbe\nversion: '1'\nmain: nut.test.InventoryProbe\n")
        archive.write(folder / "nut/test/InventoryProbe.class", "nut/test/InventoryProbe.class")
    return folder


def launch(folder, args):
    flags = ["-Dnut.lab.root=" + str(folder), "-Dnut.lab.seed=" + str(not args.base).lower(),
             "-Dnut.lab.dimensions=" + str(args.dimensions), "-Dnut.gzipWorkers=" + str(args.workers),
             "-Dnut.sparseChunks=" + str(not args.stock_tables).lower(),
             "-Dnut.tickReport=" + str(args.period),
             "-Dnut.notifyIO=" + str(not args.poll_io).lower(),
             "-Dnut.lab.compact=" + str(args.compact).lower(),
             "-Dnut.packItemData=" + str(args.pack_items).lower()]
    cmd = ["java", "-XX:ActiveProcessorCount=4", "-Xms1G", "-Xmx9G", "-Duser.language=en",
           "-Dcrucible.skipLibraryVerification=true", *flags, "@crucible-java9args.txt", "-jar", args.jar.name, "nogui"]
    output = folder / "console.txt"
    def log():
        return output.read_text("utf8", errors="replace")
    def mods():
        return {f.relative_to(folder): sha(f) for f in (folder / "mods").rglob("*.jar")}
    before = mods()
    # IC2 extracts its own embedded linear algebra library on first boot.
    with zipfile.ZipFile(next((folder / "mods").glob("industrialcraft-2-*.jar"))) as ic2:
        expected = dict(before)
        expected[Path("mods/ic2/EJML-core-0.26.jar")] = hashlib.sha256(ic2.read("lib/EJML-core-0.26.jar")).hexdigest()
    print("jar", sha(args.jar), "mods", len(before), "flags", flags[1:], flush=True)
    with output.open("wb") as stream:
        proc = subprocess.Popen(cmd, cwd=folder, stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)
                                | getattr(subprocess, "BELOW_NORMAL_PRIORITY_CLASS", 0))
        print("pid", proc.pid, flush=True)
        def send(command):
            proc.stdin.write((command + "\n").encode())
            proc.stdin.flush()
        def wait_for(needle, seconds):
            until = time.monotonic() + seconds
            while time.monotonic() < until:
                s = log()
                if "NutProbe FAILED" in s or "Encountered an unexpected exception" in s or proc.poll() is not None:
                    break
                if needle in s:
                    return s
                time.sleep(.25)
            raise RuntimeError("Not observed: " + needle + " in " + str(output))
        try:
            wait_for("NutProbe ready", 600)
            sample = wait_for("NutProbe round=%d " % args.rounds, 120 + args.period * args.rounds / 5)
            # Inspect the automatic output separately. The later stop uses the
            # original per-world FML path and could otherwise hide a regression.
            time.sleep(2)
            saved = folder / "autosave"
            saved.mkdir()
            for f in (folder / "World").rglob("level.dat"):
                shutil.copyfile(f, saved / (f.parent.name + ".dat"))
            send("save-all")
            wait_for("CONSOLE: Save complete.", 120)
        finally:
            if proc.poll() is None:
                try:
                    send("stop")
                    proc.wait(180)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
                    raise
            after = mods()
            require(after == before or after == expected, "MOD hash mismatch")
    result = log()
    require(proc.returncode == 0 and "Stopping server" in result and "Unloading dimension" in result, output)
    for error in ("NutProbe FAILED", "Could not save ", "Failed to save ", "Failed to write ",
                  "Encountered an unexpected exception", "A fatal exception occurred", "Critical injection failure",
                  "Error handling file saving", "Exception in thread", "Exception ticking world"):
        require(error not in result, error + " in " + str(output))
    require("Forge Mod Loader has successfully loaded" in result and "Done (" in result, output)
    rows = [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in sample.splitlines() if "[NutSave] merged=true" in line]
    probes = re.findall(r"NutProbe round=\d+ events=(\d+) unique=(\d+)", sample)
    require(len(probes) == len(rows) == args.rounds, (len(probes), len(rows)))
    for row, (events, unique) in zip(rows, probes):
        require(row["complete"] == "true" and row["worlds"] == events == unique and row["attempts"] == "3"
                and int(events) >= args.dimensions + 1, (row, events, unique))
        if args.pack_items:
            require(int(row["itemDataHits"]) > 0 and row["itemDataInvalidations"] == "0", row)
    if args.workers:
        require(int(rows[-1]["gzipBlocksTotal"]) > 0, "parallel compression was not exercised")
        if args.pack_items and "gzipSharedWritesTotal" in rows[-1]:
            require(int(rows[-1]["gzipSharedWritesTotal"]) > 0, "shared blocks were not exercised")
    files = list((folder / "World").rglob("level.dat"))
    autosaves = list(saved.glob("*.dat"))
    require(len(files) >= args.dimensions + 1 and len(autosaves) >= args.dimensions + 1, "incomplete world metadata")
    reference = (args.base or folder) / "World/level.dat"
    compare(reference, files + autosaves)
    print("events", probes, "level.dat", len(files), "MOD hashes unchanged")
    for k in ("worldPassMs", "chunksMs", "levelMs", "fmlMs", "chunkProviderMs", "otherWorldMs", "configMs"):
        if k in rows[0]:
            print(k, statistics.median(float(row[k]) for row in rows[1:]))
    print("last", rows[-1])
    (folder / ".passed").write_text(str(args.dimensions))
    print("PASS", folder, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("archive", type=Path)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--dimensions", type=int, default=16)
    parser.add_argument("--seed", type=int, default=38927)
    parser.add_argument("--base", type=Path, help="copy the World of a successful earlier pack lab run")
    parser.add_argument("--workers", type=int, choices=range(5), default=0)
    parser.add_argument("--rounds", type=int, default=6)
    parser.add_argument("--period", type=int, default=120)
    parser.add_argument("--stock-tables", action="store_true")
    parser.add_argument("--poll-io", action="store_true")
    parser.add_argument("--pack-items", action="store_true")
    parser.add_argument("--compact", action="store_true", help="keep only each test marker's chunk loaded")
    args = parser.parse_args()
    require(0 <= args.dimensions <= 256 and args.rounds >= 3 and args.period >= 60, "invalid scenario")
    require(args.dimensions <= 32 or args.compact, "use --compact above 32 synthetic dimensions")
    args.jar = args.jar.resolve(strict=True)
    require(args.jar.is_relative_to(BUILD) and args.jar.name.endswith("-server.jar"), args.jar)
    launch(setup(args), args)
