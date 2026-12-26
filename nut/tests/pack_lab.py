"""Reproducible, loopback-only GTNH 2.9.0 save/restart tests. No live server input."""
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

from lab import ROOT, SEED, FILES
from lab_kit import LabKit
from level_check import compare, metadata, parse_items, unpack, unpack_bytes
import region_check
import ticket_check
import wireless_check
import report_profile
import report_parallel
import industrial_check
import industrial_layout
import ae_check

PACK_HASH = "0ab3de26e4d0de80a2df286916570d9af31c3394cb1f44aee8b9aa1f2ead9831"
BUILD = ROOT / "build"
READ_CASES = ("read", "listenerRead", "saveRead")
NO_STALL = ("overlap", "savefail", *READ_CASES)


def check_shared_activity(sample, args, counters):
    jobs, writes, files = (int(counters[1][k]) - int(counters[0][k]) for k in
                           ("gzipSharedJobsTotal", "gzipSharedWritesTotal", "gzipFilesTotal"))
    expected_jobs = 2 * args.rounds + ((args.rounds + 7) // 8 if args.carry_registry else args.rounds)
    windows = args.rounds
    if args.stall_ms and args.unload_scenario == "auto" and args.unload_delay_ticks:
        intervals = re.findall(r"NutProbe stallQueuedMs=\d+(.*?)NutProbe stallFinishedMs=", sample, re.S)
        require(len(intervals) == 1, "missing or repeated controlled writer stall")
        crossed = len(re.findall(r"NutProbe round=\d+ events=\d+ unique=\d+", intervals[0]))
        if crossed:
            # Hodgepodge WorldDataSaver.pendingData is keyed by destination.
            # Only saves seen during the measured queue stall may coalesce.
            # Retain the job requirement for EVERY logical pass. For completed
            # files, allow at most the initial three private lists per pass
            # and one separate unload. Final disk/backup checks are unchanged.
            require(crossed < windows, "unbounded coalescing interval")
            windows -= crossed
            require(3 * files - 3 * (args.rounds + 1) <= writes <= 3 * files,
                    ("shared file coverage", files, writes))
            print("verified shared file coverage at stalled writer", files, "crossed saves", crossed)
    minimum = max(3 * windows * (args.dimensions - 1), 1)
    require(jobs >= expected_jobs and writes >= minimum and files > 0, ("shared work", jobs, writes, files))
    print("verified shared jobs, writes and reuses", jobs, writes, writes - jobs)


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
    (folder / ".machines").write_text(str(args.machines))
    if args.industrial_lines:
        (folder / ".industrial").write_text(str(args.industrial_lines))
        (folder / ".industrial-batch").write_text(str(args.industrial_batch))
        if args.supply_chests:
            (folder / ".supply-chests").touch()
        if args.fork_industry:
            (folder / ".fork-industry").touch()
        if args.large_industry:
            (folder / ".large-industry").touch()
        if args.span_industry:
            (folder / ".span-industry").touch()
        if args.ticket_industry:
            (folder / ".ticket-industry").touch()
        if args.wireless_links:
            (folder / ".wireless-links").write_text(str(args.wireless_links))
    if args.ae_lines:
        (folder / ".ae-lines").write_text(str(args.ae_lines))
        (folder / ".ae-items").write_text(str(args.ae_items))
        if args.ae_ports != 1:
            (folder / ".ae-ports").write_text(str(args.ae_ports))
        if args.ae_standard:
            (folder / ".ae-standard").touch()
    (folder / ".products").write_text(str(args.products))
    if args.in_flight:
        (folder / ".inflight").touch()
    if args.refilled:
        (folder / ".refilled").touch()
    if not args.base or (args.base / ".unique").is_file():
        (folder / ".unique").touch()
    args.kit = LabKit(BUILD, folder, args.lab_kit) if args.lab_kit else None
    with zipfile.ZipFile(args.archive) as z:
        if args.kit:
            check_tree(SEED / "libraries")
            args.kit.install(z, SEED / "libraries")
        for name in z.namelist():
            if args.kit and name in args.kit.files:
                continue
            if name.startswith(("mods/", "config/", "serverutilities/", "libraries/", "forge-",
                                "minecraft_server.", "lwjgl3ify-forgePatches.jar")):
                z.extract(name, folder)
    for name in (("falsepattern",) if args.kit else ("libraries", "falsepattern")):
        check_tree(SEED / name)
        shutil.copytree(SEED / name, folder / name, dirs_exist_ok=True)
    for name in ("crucible-java9args.txt", "eula.txt", "spigot.yml", "Crucible.yml", *FILES):
        src = SEED / name
        require(src.resolve() == src, src)
        shutil.copyfile(src, folder / name)
    if args.machines or args.industrial_lines:
        # No players. In the ticket case only the admin anchor gets bootstrap
        # activation. GT machines, cables and hoppers must use the active set.
        config = folder / "tileentities.yml"
        data = config.read_text("utf8")
        keys = ["gregtech-api-metatileentity-BaseMetaTileEntity"]
        if args.industrial_lines:
            keys += ["gregtech-api-metatileentity-BaseMetaPipeEntity", "net-minecraft-tileentity-TileEntityHopper",
                     "mods-railcraft-common-blocks-machine-alpha-TileAnchorAdmin"]
        for key in keys:
            require(key not in data and data.count("  default:\n") == 1, "unexpected test tile config")
            bypass = not args.ticket_industry or key.endswith("-TileAnchorAdmin")
            data = data.replace("  default:\n", f"  default:\n    {key}:\n"
                                f"      tick-no-players: {str(bypass).lower()}\n      tick-interval: 1\n")
        config.write_text(data, encoding="utf8")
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
        ae_layout = previous / ".ae-lines"
        need_ae = args.ae_lines if not args.build_ae else 0
        require((int(ae_layout.read_text()) if ae_layout.is_file() else 0) == need_ae
                and (previous / ".ae-standard").is_file() == bool(need_ae and args.ae_standard)
                and ae_check.ports(previous) == (args.ae_ports if need_ae else 1)
                and (not need_ae or int((previous / ".ae-items").read_text()) == args.ae_items),
                "different AE workload")
        industrial = previous / ".industrial"
        require((int(industrial.read_text()) if industrial.is_file() else 0) == (0 if args.seed_industry else args.industrial_lines),
                "different industrial workload")
        require((previous / ".span-industry").is_file() == (args.span_industry and not args.seed_industry),
                "different industrial chunk layout")
        require((previous / ".fork-industry").is_file() == (args.fork_industry and not args.seed_industry),
                "different cable branch layout")
        require((previous / ".supply-chests").is_file() == (args.supply_chests and not args.seed_industry),
                "different supply chest layout")
        require((previous / ".ticket-industry").is_file() == (args.ticket_industry and not args.seed_industry),
                "different industrial activation policy")
        require((previous / ".large-industry").is_file() == (args.large_industry and not args.seed_industry),
                "different industrial scale")
        wireless = previous / ".wireless-links"
        require((int(wireless.read_text()) if wireless.is_file() else 0) == (0 if args.seed_industry else args.wireless_links),
                "different wireless layout")
        if args.industrial_lines and not args.seed_industry:
            stored_batch = previous / ".industrial-batch"
            require((int(stored_batch.read_text()) if stored_batch.is_file() else 4) == args.industrial_batch,
                    "different industrial batch")
        expected = previous / ".machines"
        previous_count = int(expected.read_text()) if expected.is_file() else 0
        require(previous_count == (0 if args.sustain else args.machines), "different GT workload")
        check_tree(previous / "World")
        if args.unload_scenario in READ_CASES:
            for x, z in ((0, 0), (0, -1)):
                file = previous / "World" / "DIM1" / "region" / f"r.{x >> 5}.{z >> 5}.mca"
                require(file.is_file() and any((a, b) == (x, z) for a, b, _ in region_check.chunks(file)),
                        "read requires both End chunks (0,0) and (0,-1)")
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
                    "-d", folder, ROOT / "nut/tests/InventoryProbe.java", ROOT / "nut/tests/MachineProbe.java",
                    ROOT / "nut/tests/UnloadProbe.java", ROOT / "nut/tests/CycleProbe.java",
                    ROOT / "nut/tests/IndustrialProbe.java", ROOT / "nut/tests/PacketProbe.java",
                    ROOT / "nut/tests/AeProbe.java", ROOT / "nut/tests/MoveProbe.java"], check=True)
    with zipfile.ZipFile(folder / "plugins/InventoryProbe.jar", "w") as archive:
        archive.writestr("plugin.yml", "name: InventoryProbe\nversion: '1'\nmain: nut.test.InventoryProbe\n"
                         + ("commands:\n  nutnext:\n    description: Run isolated second batch\n" if args.in_flight else "")
                         + ("commands:\n  nutcycle:\n    description: Exercise empty private worlds\n" if args.cycle_worlds else ""))
        for path in (folder / "nut/test").glob("*.class"):
            archive.write(path, path.relative_to(folder))
    return folder


def snapshot(folder, sample, args):
    """Wait for the actual marker worlds' autosave, not a fixed grace period.

    Copy to a separate directory before manual save or shutdown can mask stale
    metadata. File timestamps measure observation only, never fsync durability.
    """
    start = time.monotonic()
    drained, = re.findall(r"NutProbe drainMs=([\d.]+)", sample)
    print("post-sample final flush ms", drained)
    line, = [line for line in sample.splitlines() if "NutProbe checkpoint " in line]
    after_tick = int(re.search(r"checkpoint ms=(\d+)", line).group(1))
    clocks = dict(re.findall(r" (World|PERSONAL_DIM_\d+)=(\d+)", line))
    require(len(clocks) == args.dimensions + 1 and "World" in clocks, "missing marker world clocks")
    saved = folder / "autosave"
    saved.mkdir()
    live = folder / "World"
    _, items = parse_items(unpack(live / "level.dat"))
    last_write = 0
    for name, ticks in clocks.items():
        file = live / name / "level.dat" if name != "World" else live / "level.dat"
        # Never poll a rotating file on Windows. The plugin drains the writer
        # after the final measured tick and before signaling this snapshot.
        data = file.read_bytes()
        stamp = file.stat().st_mtime_ns
        root = metadata(unpack_bytes(data), items)
        # This CraftWorld.getFullTime() calls World.getWorldTime().
        # PersonalSpace offsets daylight separately from total ticks.
        current = root[b"Data"][b"DayTime"]
        require(current == int(ticks), f"missed checkpoint in {name}: {current}, wanted {ticks}")
        (saved / (name + ".dat")).write_bytes(data)
        last_write = max(last_write, stamp)
    for f in live.rglob("level.dat"):
        if f.parent.name not in clocks:
            shutil.copyfile(f, saved / (f.parent.name + ".dat"))
    print("checkpoint", len(clocks), "world clocks match, inspection seconds", round(time.monotonic() - start, 3),
          "latest marker mtime after probe ms", max(0, last_write // 1000000 - after_tick))
    return saved


def verify_end(folder, sample):
    """Run after exit only. The End must retain its last unload checkpoint and an intact backup."""
    days = re.findall(r"NutProbe unloadSave=DIM1 waitMs=[\d.]+ day=(\d+)", sample)
    if not days:
        return
    root = folder / "World"
    original = unpack(root / "level.dat")
    _, items = parse_items(original)
    registry = metadata(original, items)[b"FML"]
    for path in [root / "DIM1/level.dat", root / "DIM1/level.dat_old"]:
        if path.name.endswith("_old") and not path.exists():
            require("NutProbe armedEnd " not in sample, "missing End backup after bulk save")
            continue
        data = metadata(unpack(path), items)
        require(data[b"FML"] == registry and data[b"Data"][b"LevelName"] == b"DIM1", path)
        if path.name == "level.dat":
            require(data[b"Data"][b"DayTime"] == int(days[-1]), "stale End metadata")
        elif "NutProbe saveRead day=" in sample:
            # The save callback queued a read. Both completed saves must
            # survive rotation if there was no other autosave in between.
            first, = re.findall(r"NutProbe saveRead day=(\d+)", sample)
            between = sample.split("NutProbe saveRead day=", 1)[1].split("NutProbe unloadSave=DIM1", 1)[0]
            require("[NutSave] merged=true" not in between, "ambiguous End backup after intermediate autosave")
            require(data[b"Data"][b"DayTime"] == int(first) and int(first) < int(days[-1]),
                    "missing first save made before the read callback")
            print("verified End backup before save listener read", first)
    print("verified End unload DayTime", days[-1], "backup", (root / "DIM1/level.dat_old").is_file())


def verify_end_chest(folder, result, scenario):
    edits = [(int(x), int(z), int(n)) for x, z, n in re.findall(
        r"NutProbe endChest x=(-?\d+) z=(-?\d+) count=(\d+)", result)]
    x, z, amount = edits[-1]
    require(edits == ([(x, z, 37)] if scenario == "stop" else [(x, z, 37), (x, z, 38)]), "unmatched End edits")
    region = folder / "World" / "DIM1" / "region" / f"r.{x >> 9}.{z >> 9}.mca"
    chunk, = (tag for cx, cz, tag in region_check.chunks(region) if (cx, cz) == (x >> 4, z >> 4))
    chest, = (te for te in chunk[b"TileEntities"] if (te[b"x"], te[b"y"], te[b"z"]) == (x, 200, z))
    item, = chest[b"Items"]
    require(chest[b"id"] == b"Chest" and (item[b"Slot"], item[b"id"], item[b"Count"], item[b"Damage"])
            == (11, 388, amount, 0), "End inventory mismatch")
    print("verified End chest edits", edits)


def verify_cycles(folder, result, args):
    """Validate actual unload bytes before a later save or shutdown can hide an error."""
    raw = unpack(folder / "autosave/World.dat")
    _, items = parse_items(raw)
    registry = metadata(raw, items)[b"FML"]
    for lap in (1, 2):
        begin = result.index(f"NutProbe cycleStart lap={lap} ")
        end = result.index(f"NutProbe cycleSnapshot lap={lap} ", begin)
        histories = []
        clocks = dict(re.findall(r"NutProbe unloadSave=(PERSONAL_DIM_\d+) waitMs=[\d.]+ day=(-?\d+)", result[begin:end]))
        for i in range(args.cycle_worlds):
            name = f"PERSONAL_DIM_{1100 + i}"
            saved = folder / f"cycle-{lap}" / name
            require((saved / "uid.dat").read_bytes() == (folder / "World" / name / "uid.dat").read_bytes(), name)
            for filename in ("level.dat", "level.dat_old"):
                histories.append(saved / filename)
                tag = metadata(unpack(saved / filename), items)
                require(tag[b"FML"] == registry and tag[b"Data"][b"LevelName"] == name.encode("ascii"), saved)
                if filename == "level.dat":
                    require(tag[b"Data"][b"DayTime"] == int(clocks[name]), f"stale unload clock in {saved}")
            marker, = (chunk for x, z, chunk in region_check.chunks(saved / "r.0.0.mca") if x == z == 0)
            tiles = marker[b"TileEntities"]
            region_check.check_chest(tiles, i + 1, (folder / ".unique").is_file(), lap & 1)
            if args.machines:
                region_check.check_machines(tiles, args.machines, args.products, False, args.refilled)
        if args.pack_lists:
            compare(folder / "autosave/World.dat", histories, folder / "World/level.dat")
        print("verified pre-hotload snapshots, lap", lap, "worlds", args.cycle_worlds, "machines",
              args.machines * args.cycle_worlds, "including backups, clocks and inventory edits")


def start_tick_recording(proc, folder):
    """The live Popen here belongs to the freshly created, standalone child only."""
    recorder = shutil.which("jcmd")
    java = shutil.which("java")
    require(recorder and java and Path(java).resolve().parent == Path(recorder).resolve().parent,
            "select java and jcmd from the same JDK")
    dest = folder / "ordinary.jfr"
    config = folder / "ordinary.jfc"
    require(folder.resolve() == folder and folder.parent == BUILD and folder.name.startswith("nut-pack-")
            and (folder / ".isolated").is_file() and not (folder / ".passed").exists()
            and not dest.exists() and not config.exists(), "record only the current fresh lab")
    with config.open("x", encoding="utf8") as settings:
        settings.write("""<configuration version="2.0" label="Isolated tick samples">
  <event name="jdk.JVMInformation"><setting name="enabled">true</setting>
    <setting name="period">beginChunk</setting></event>
  <event name="jdk.DataLoss"><setting name="enabled">true</setting></event>
  <event name="jdk.ExecutionSample"><setting name="enabled">true</setting>
    <setting name="period">2 ms</setting></event>
  <event name="jdk.NativeMethodSample"><setting name="enabled">true</setting>
    <setting name="period">10 ms</setting></event>
  <event name="jdk.ObjectAllocationSample"><setting name="enabled">true</setting>
    <setting name="throttle">200/s</setting><setting name="stackTrace">true</setting></event>
</configuration>
""")
    require(proc.poll() is None, "lab JVM has exited")
    result = subprocess.run([recorder, str(proc.pid), "JFR.start", "name=NutLab", "settings=" + str(config),
                             "filename=" + str(dest), "maxsize=96m", "dumponexit=true"],
                            cwd=folder, capture_output=True, timeout=30, check=True)
    require(b"Started recording" in result.stdout, "JFR did not acknowledge start")
    print("tick sampling enabled for the current isolated run", flush=True)


def launch(folder, args):
    flags = ["-Dnut.lab.root=" + str(folder), "-Dnut.lab.seed=" + str(not args.base).lower(),
             "-Dnut.lab.dimensions=" + str(args.dimensions), "-Dnut.gzipWorkers=" + str(args.workers),
             "-Dnut.lab.machines=" + str(args.machines), "-Dnut.lab.rounds=" + str(args.rounds),
             "-Dnut.lab.inflight=" + str(args.in_flight).lower(), "-Dnut.lab.resume=" + str(args.resume).lower(),
             "-Dnut.lab.products=" + str(args.products),
             "-Dnut.lab.stallMs=" + str(args.stall_ms), "-Dnut.unloadDelayTicks=" + str(args.unload_delay_ticks),
             "-Dnut.unloadTimings=true",
             "-Dnut.unloadsPerTick=" + str(args.unloads_per_tick),
             "-Dnut.packUnloadItemData=" + str(args.pack_unload_items).lower(),
             "-Dnut.lab.unloadScenario=" + args.unload_scenario,
             "-Dnut.lab.cycleWorlds=" + str(args.cycle_worlds),
             "-Dnut.lab.cycleSnapshots=" + str(args.cycle_snapshots).lower(),
             "-Dnut.lab.cpuReport=" + str(args.cpu_report).lower(),
             "-Dnut.lab.watchIO=" + str(args.watch_io).lower(),
             "-Dnut.joinForgeUnloads=" + str(args.join_forge_unloads).lower(),
             "-Dnut.lab.duplicateForge=" + str(args.duplicate_forge).lower(),
             "-Dnut.lab.priority=" + str(args.probe_priority).lower(),
             "-Dnut.lab.flush=" + str(args.flush_probe).lower(),
             "-Dnut.lab.alternate=" + str(args.alternate_priority).lower(),
             "-Dnut.lab.pulse=" + str(args.pulse_priority).lower(),
             "-Dnut.lab.sustain=" + str(args.sustain).lower(), "-Dnut.lab.refilled=" + str(args.refilled).lower(),
             "-Dnut.parallelChunks=" + str(args.parallel_chunks).lower(),
             "-Dnut.lab.unique=" + str((folder / ".unique").is_file()).lower(),
             "-Dnut.sparseChunks=" + str(not args.stock_tables).lower(),
             "-Dnut.rangeChecks=" + str(not args.stock_tables).lower(),
             "-Dnut.tickReport=" + str(args.period),
             "-Dnut.notifyIO=" + str(not args.poll_io).lower(),
             "-Dnut.lab.compact=" + str(args.compact).lower(),
             "-Dnut.packItemData=" + str(args.pack_items).lower()]
    if args.ae_lines:
        flags.extend(["-Dnut.lab.aeLines=" + str(args.ae_lines), "-Dnut.lab.aeItems=" + str(args.ae_items),
                      "-Dnut.lab.buildAe=" + str(args.build_ae).lower()])
        if args.ae_standard:
            flags.append("-Dnut.lab.aeStandard=true")
        if args.ae_ports != 1:
            flags.append("-Dnut.lab.aePorts=" + str(args.ae_ports))
    if args.industrial_lines:
        flags.append("-Dnut.lab.industrialLines=" + str(args.industrial_lines))
        flags.append("-Dnut.lab.industrialBatch=" + str(args.industrial_batch))
        if args.supply_chests:
            flags.append("-Dnut.lab.supplyChests=true")
        if args.fork_industry:
            flags.append("-Dnut.lab.forkIndustry=true")
        if args.span_industry:
            flags.append("-Dnut.lab.spanIndustry=true")
        if args.ticket_industry:
            flags.append("-Dnut.lab.ticketIndustry=true")
        if args.wireless_links:
            flags.append("-Dnut.lab.wirelessLinks=" + str(args.wireless_links))
        flags.append("-Dnut.lab.partialBlast=" + str(args.partial_blast).lower())
        flags.append("-Dnut.lab.buildIndustry=" + str(args.build_industry).lower())
    if args.packet_workers is not None:
        flags.extend(["-Dnut.lab.packetProbe=true", "-Dnut.packetWorkers=" + str(args.packet_workers)])
        if args.packet_singles or args.packet_single_probe:
            flags.append("-Dnut.lab.singleProbe=true")
        if args.packet_singles:
            flags.append("-Dnut.packetSingles=true")
        if args.packet_buffers:
            flags.append("-Dnut.packetBuffers=true")
        if args.packet_inputs:
            flags.append("-Dnut.packetInputs=true")
    if args.listener_stride:
        flags.append("-Dnut.listenerStride=" + str(args.listener_stride))
    if args.profile_parallel:
        flags.append("-Dnut.profileParallel=true")
    if args.profile_links:
        flags.append("-Dnut.profileLinks=true")
    if args.verify_links:
        flags.append("-Dnut.lab.verifyLinks=true")
    if args.profile_server_events:
        flags.append("-Dnut.profileServerEvents=true")
    if args.profile_peaks:
        flags.append("-Dnut.profilePeaks=true")
    if args.profile_queries:
        flags.append("-Dnut.profileQueries=true")
    if args.profile_tile_checks:
        flags.append("-Dnut.profileTileChecks=true")
    if args.profile_phases:
        flags.append("-Dnut.profilePhases=true")
    if args.profile_stride:
        flags.extend(["-Dnut.profileTicks=" + str(args.period), "-Dnut.profileStride=" + str(args.profile_stride),
                      "-Dnut.profileGT=true"])
    if args.pack_lists:
        flags.append("-Dnut.packSaveLists=true")
    if args.stream_lists:
        flags.append("-Dnut.streamSaveLists=true")
    if args.pack_unload_lists:
        flags.append("-Dnut.packUnloadLists=true")
    if args.shared_list_blocks:
        flags.append("-Dnut.sharedListBlocks=true")
    if args.carry_registry:
        flags.append("-Dnut.carryRegistry=true")
    if args.worker_timings:
        flags.append("-Dnut.workerTimings=true")
    if args.compact_gzip_buffers:
        flags.append("-Dnut.compactGzipBuffers=true")
    if args.coalesce_gzip_writes:
        flags.append("-Dnut.coalesceGzipWrites=true")
    if args.shared_checksums:
        flags.append("-Dnut.sharedChecksums=true")
    if args.reuse_chunk_bytes:
        flags.append("-Dnut.reuseChunkBytes=true")
    if args.reuse_deflaters:
        flags.append("-Dnut.reuseDeflaters=true")
    if args.pace_expired_unloads:
        flags.append("-Dnut.paceExpiredUnloads=true")
    if args.region_timings:
        flags.append("-Dnut.regionTimings=true")
    if args.bulk_region_headers:
        flags.append("-Dnut.bulkRegionHeaders=true")
    if args.stage_regions:
        flags.append("-Dnut.stageRegionWrites=true")
    if args.stage_failure:
        flags.append("-Dnut.lab.stageFailure=true")
    if args.guard_region_cache:
        flags.append("-Dnut.guardRegionCache=true")
    if args.reserve_tile_tags:
        flags.append("-Dnut.reserveTileTags=true")
    if args.direct_tag_write:
        flags.append("-Dnut.directTagWrite=true")
    if args.save_energy_cells:
        flags.append("-Dnut.saveEnergyCells=true")
    if args.chunk_slots:
        flags.append("-Dnut.chunkSlots=true")
    if args.hopper_owners:
        flags.append("-Dnut.hopperOwners=true")
    if args.watch_moves:
        flags.append("-Dnut.lab.watchMoves=true")
    if args.small_entity_queries:
        flags.append("-Dnut.smallEntityQueries=true")
    if args.compact_index:
        flags.append("-Dnut.compactChunkIndex=true")
    if args.world_listeners:
        flags.append("-Dnut.worldListeners=true")
    if args.tick_series:
        flags.append("-Dnut.lab.tickSeries=true")
    if args.tick_pacing:
        flags.append("-Dnut.lab.tickPacing=true")
    if args.tick_trial:
        flags.extend(["-Dnut.lab.trial=" + args.tick_trial, "-Dnut.lab.trialSeed=" + str(args.trial_seed)])
        if args.trial_allocations:
            flags.append("-Dnut.lab.trialAllocations=true")
    if args.fast_intervals:
        flags.append("-Dnut.fastIntervals=true")
    if args.single_ticket:
        flags.append("-Dnut.singleTicketLookup=true")
    if args.compare_empty_tickets:
        flags.append("-Dnut.compareEmptyTickets=true")
    if args.direct_registry:
        flags.append("-Dnut.directRegistryCheck=true")
    if args.cpu_report:
        flags.append("-Xlog:gc=info:file=gc-lab.log:time,uptime,level,tags")
    if args.lab_collector:
        from report_collectors import OPTIONS
        flags.append(OPTIONS[args.lab_collector])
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
    priority = "NORMAL_PRIORITY_CLASS" if args.normal_process else "BELOW_NORMAL_PRIORITY_CLASS"
    jar_hash = sha(args.jar)
    if args.watch_io:
        # Keep settings local and exclude the absolute lab root. Permit a
        # comparison only when the base, process and other flags agree.
        mods_key = json.dumps(sorted((p.as_posix(), h) for p, h in before.items())).encode()
        record = {"jar": jar_hash, "mods": hashlib.sha256(mods_key).hexdigest(), "metrics": 2,
                  "base": args.base.name if args.base else None, "priority": priority,
                  "jvm": cmd[1:6], "flags": flags[1:]}
        if args.record_ticks:
            record["recording"] = "ordinary.jfr"
        (folder / "writer-run.json").write_text(json.dumps(record, indent=2), encoding="utf8")
    print("jar", jar_hash, "mods", len(before), "lab process", priority, "flags", flags[1:], flush=True)
    with output.open("wb") as stream:
        proc = subprocess.Popen(cmd, cwd=folder, stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)
                                | getattr(subprocess, priority, 0))
        print("pid", proc.pid, flush=True)
        def send(command):
            proc.stdin.write((command + "\n").encode())
            proc.stdin.flush()
        def wait_for(needle, seconds, interval=.25):
            until = time.monotonic() + seconds
            while time.monotonic() < until:
                s = log()
                if "NutProbe FAILED" in s:
                    raise RuntimeError(next(line for line in s.splitlines() if "NutProbe FAILED" in line))
                if "Encountered an unexpected exception" in s or proc.poll() is not None:
                    break
                if needle in s:
                    return s
                time.sleep(interval)
            raise RuntimeError("Not observed: " + needle + " in " + str(output))
        try:
            wait_for("NutProbe ready", 600)
            if args.record_ticks:
                start_tick_recording(proc, folder)
            if args.unload_scenario == "stop":
                point = "NutProbe explicitForgeQueued" if args.duplicate_forge else "[NutUnload] dim=1 action=defer"
                sample = wait_for(point, 120 + args.period / 5)
                require("NutProbe stallQueuedMs=" in sample and "NutProbe stallFinishedMs=" not in sample, "late stop")
            else:
                sample = wait_for("NutProbe round=%d " % args.rounds, 120 + args.period * args.rounds / 5)
                # Inspect the automatic output separately. The later stop uses the
                # original per-world FML path and could otherwise hide a regression.
                saved = snapshot(folder, sample, args)
                if args.ae_lines:
                    ae_check.capture(folder, args.dimensions)
                if args.wireless_links:
                    pairs = args.wireless_links * args.dimensions // 2
                    size = wireless_check.validate_map(folder / "World", pairs)
                    print("verified exact automatic wireless balances", pairs, "map bytes", size)
                if args.compare_empty_tickets:
                    ticket_check.verify(folder / "World", args.dimensions, args.industrial_lines)
                if args.cycle_worlds:
                    send("nutcycle")
                    wait_for("NutProbe cycleComplete worlds=%d" % args.cycle_worlds, 190)
                send("save-all")
                wait_for("CONSOLE: Save complete.", 120)
                if args.in_flight:
                    send("nutnext")
                    wait_for("NutProbe processing=" + str(args.dimensions * args.machines), 10, .025)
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
    if args.kit:
        args.kit.finish()
        print("verified independent kit returned", len(args.kit.files), "files")
    if args.record_ticks:
        require((folder / "ordinary.jfr").stat().st_size > 0, "missing local diagnostic")
    audit = result
    if args.stage_failure:
        expected = "Refusing unload after staged Anvil failure in dimension 1100"
        caught = re.findall(r"NutProbe rejectedStage retained=true other=true [^\n]*stageFailed=(\d+)", sample)
        require(caught == ["1"] and result.count(expected) == 1
                and sample.index("NutProbe regions point=drained") < sample.index(expected)
                < sample.index("NutProbe rejectedStage"), "missing staged failure guard")
        require(not list(folder.glob("World/**/nut-stage-fault-*.tmp")), "scratch test file left behind")
        audit = result.replace(expected, "", 1)
        print("verified post-drain scratch write failure, retained dimension and independent guard")
    if args.unload_scenario == "savefail":
        expected = "Failed to save world DIM1 while unloading it."
        require(result.count(expected) == 1 and "Failed to check session lock for world " in result
                and "NutProbe rejectedSave retained=true" in sample, "unverified save failure")
        audit = result.replace(expected, "", 1)
        print("verified rejection of isolated session lock read, retained world and retried")
    for error in ("NutProbe FAILED", "Could not save ", "Failed to save ", "Failed to write ",
                  "Encountered an unexpected exception", "A fatal exception occurred", "Critical injection failure",
                  "[File IO Thread/ERROR]", "[File IO Thread/FATAL]", "[File IO Thread/INFO] [STDERR]",
                  "java.nio.file.AccessDeniedException", "java.nio.file.FileSystemException",
                  "Error handling file saving", "Exception in thread", "Exception ticking world",
                  "Cannot safely open Anvil region", "Anvil length changed before first write",
                  "Staged Anvil", "Guarded Anvil", "Refusing stale Anvil buffer",
                  "Refusing unload after staged Anvil failure", "Refusing unload after guarded Anvil failure"):
        require(error not in audit, error + " in " + str(output))
    require("Forge Mod Loader has successfully loaded" in result and "Done (" in result, output)
    if args.base:
        region_check.verify_preserved(args.base, folder)
    if args.packet_workers is not None:
        packet, = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in result.splitlines()
                   if "NutProbe packet chunks=" in line]
        require(int(packet["packetWorkers"]) == args.packet_workers and int(packet["chunks"]) == 8
                and packet["packetErrors"] == "0", packet)
        for key in ("packetHits", "packetChanged"):
            require(int(packet[key]) == int(bool(args.packet_workers)), (key, packet))
        print("verified in-memory ChunkAPI bulk packet", packet)
        if args.packet_inputs:
            repeated, = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in result.splitlines()
                         if "NutProbe repeated bytes=" in line]
            require(repeated["bytes"] == packet["bytes"] and int(repeated["packetWorkers"]) == args.packet_workers
                    and int(repeated["original"]) > 0 and int(repeated["edited"]) > 0
                    and repeated["packetSubmitted"] == "4" and repeated["packetHits"] == "2"
                    and repeated["packetChanged"] == "2" and repeated["packetErrors"] == "0"
                    and repeated["packetInputReuse"] == "2" and repeated["packetInputBusy"] == "0"
                    and int(repeated["packetInputBytes"]) == 2 * int(repeated["bytes"]), repeated)
            packet = repeated
            print("verified reused packet inputs", repeated)
        if args.packet_single_probe or args.packet_singles:
            single, = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in result.splitlines()
                       if "NutProbe single mask=" in line]
            require(int(single["packetWorkers"]) == args.packet_workers and single["packetErrors"] == "0"
                    and 0 < int(single["mask"]) <= 65535 and 65536 <= int(single["bytes"]) <= 1048576
                    and int(single["original"]) > 0 and int(single["edited"]) > 0, single)
            for key in ("packetHits", "packetChanged"):
                require(int(single[key]) == int(packet[key]) + int(args.packet_singles), (key, single))
            print("verified in-memory ChunkAPI single packet", single)
    if args.profile_stride:
        report_profile.verify(result, args.period, args.profile_stride, args.dimensions, args.machines, args.rounds,
                              args.profile_phases, args.profile_tile_checks, args.profile_queries)
        if args.profile_server_events:
            report_profile.verify_server(result, args.rounds)
        if args.profile_peaks:
            import report_peaks
            report_peaks.verify(result, args.period, args.rounds)
            gc = folder / "gc-lab.log"
            require(gc.resolve() == gc and gc.is_file(), "missing GC observations")
            pauses = report_peaks.pauses(gc.read_text("utf8"))
            record["gcDigest"] = sha(gc)
            record["peakConsoleDigest"] = sha(output)
            (folder / "writer-run.json").write_text(json.dumps(record, indent=2), encoding="utf8")
            print("verified peak windows", args.rounds, "and local GC pause records", len(pauses))
        if args.listener_stride:
            report_profile.verify_listeners(result, args.listener_stride, args.rounds)
        if args.profile_parallel:
            replay = report_parallel.analyze(result, expected=args.rounds)
            print("verified scheduling replay", len(replay), "windows", sum(r["ticks"] for r in replay), "ticks")
        if args.profile_links:
            import report_links
            groups = report_links.verify(result, args.rounds)
            if args.verify_links:
                report_links.positive_control(groups, result, args.dimensions,
                                              args.industrial_lines * args.industrial_batch)
                print("verified paired world reads", args.dimensions * args.industrial_lines * args.industrial_batch)
            record["linkConsoleDigest"] = sha(output)
            (folder / "writer-run.json").write_text(json.dumps(record, indent=2), encoding="utf8")
            print("verified directional read windows", len(groups))
        else:
            require("[NutLink] window=" not in result, "unexpected link records")
    else:
        require("[NutProfile] window=" not in result, "profiler should be disabled")
    verify_end(folder, sample)
    if args.watch_io:
        waits = re.findall(r"NutProbe writer round=(\d+) status=(idle|nextSave) checks=(\d+) ms=([\d.]+)", sample)
        require([int(i) for i, *rest in waits] == list(range(1, args.rounds))
                and all(int(n) > 0 and float(ms) >= 0 for _, _, n, ms in waits), "missing writer samples")
        print("first observed idle after last save event (round, status, tick samples, ms)", waits)
    if args.region_timings:
        regions = [dict(re.findall(r"(\w+)=(\w+)", line)) for line in sample.splitlines()
                   if "NutProbe regions point=" in line]
        require([r["point"] for r in regions] == ["ready", "drained"], "missing region counters")
        counters = ("opens", "bulk", "created", "partial", "openNs", "peakNs")
        a, b = [{key: int(r[key]) for key in counters} for r in regions]
        for r in (a, b):
            require(r["opens"] > 0 and not r["partial"] and r["peakNs"] > 0
                    and r["bulk"] == (r["opens"] if args.bulk_region_headers else 0)
                    and r["created"] <= r["opens"] and r["peakNs"] <= r["openNs"], r)
        require(all(a[key] <= b[key] for key in counters), "region counters went backwards")
        print("verified region opens up to ready", a, "sample changes", {k: b[k] - a[k] for k in counters[:-1]})
        if args.stage_regions:
            keys = ("stageAppends", "stageReuses", "stageFailed")
            before, after = ({k: int(r[k]) for k in keys} for r in regions)
            diff = {k: after[k] - before[k] for k in keys}
            require(min(diff.values()) >= 0 and not after["stageFailed"] and sum(diff.values()) > 0, diff)
            print("verified staged writes", diff)
        else:
            require(all("stageFailed" not in r for r in regions), "unrequested staged writes")
        if args.guard_region_cache:
            keys = ("guardedWrites", "reboundWrites", "guardFailures")
            diff = {k: int(regions[1][k]) - int(regions[0][k]) for k in keys}
            require(0 <= diff["reboundWrites"] <= diff["guardedWrites"] and diff["guardedWrites"] > 0
                    and int(regions[1]["guardFailures"]) == 0, diff)
            print("verified region cache guards", diff)
        else:
            require(all("guardedWrites" not in r for r in regions), "unexpected cache guard")
    if args.cpu_report:
        totals = dict(re.findall(r"NutProbe cpu thread=([\w-]+) ms=([\d.]+)", sample))
        usage = [dict(re.findall(r"(\w+)=([\w-]+)", line)) for line in sample.splitlines()
                 if "NutProbe resources point=" in line]
        for thread in ("Server_thread", "File_IO_Thread"):
            a, b = [m for m in usage if m["thread"] == thread]
            require(a["point"] == "ready" and b["point"] == "drained" and a["tid"] == b["tid"]
                    and all(int(b[k]) >= int(a[k]) >= 0 for k in ("bytes", "cpuNs")), (a, b))
            print("interval", thread, "allocated MiB", round((int(b["bytes"]) - int(a["bytes"])) / 1048576, 2),
                  "CPU ms", (int(b["cpuNs"]) - int(a["cpuNs"])) / 1e6)
        require("File_IO_Thread" in totals and "Server_thread" in totals, "isolated CPU counters unavailable")
        workers = [float(t) for name, t in totals.items() if name.startswith("Nut-Gzip-")]
        require(len(workers) <= args.workers, "unexpected worker count")
        counters = [dict(re.findall(r"(\w+)=([\w-]+)", line)) for line in sample.splitlines()
                    if "NutProbe compression point=" in line]
        require([c["point"] for c in counters] == ["ready", "drained"]
                and all(int(c["gzipWorkers"]) == args.workers for c in counters), "missing worker counters")
        delta = {key: int(counters[1][key]) - int(counters[0][key])
                 for key in ("gzipBlocksTotal", "zlibBlocksTotal", "gzipFallbacksTotal", "zlibFallbacksTotal")}
        require(all(count >= 0 for count in delta.values()), "compressor counter reversed")
        completed = delta["gzipBlocksTotal"] + delta["zlibBlocksTotal"]
        require((completed > 0) == bool(args.workers), "no matching completed worker tasks in measured interval")
        if args.shared_list_blocks:
            check_shared_activity(sample, args, counters)
        if args.coalesce_gzip_writes:
            fields = ("gzipGatherFilesTotal", "gzipGatherBusyTotal", "gzipAvoidedWritesTotal", "gzipFilesTotal")
            merged = {k: int(counters[1][k]) - int(counters[0][k]) for k in fields}
            require(min(merged.values()) >= 0 and merged["gzipGatherFilesTotal"] > 0
                    and merged["gzipGatherFilesTotal"] + merged["gzipGatherBusyTotal"] <= merged["gzipFilesTotal"]
                    and merged["gzipAvoidedWritesTotal"] > merged["gzipGatherFilesTotal"], merged)
            print("verified gathered file writes", merged)
        else:
            require("gzipGatherFilesTotal" not in counters[1], "unexpected gathered writes")
        if args.shared_checksums:
            combined = int(counters[1]["gzipCrcBytesTotal"]) - int(counters[0]["gzipCrcBytesTotal"])
            require(combined > 0, "no prepared checksum was used")
            print("verified shared CRC bytes", combined)
        if args.reuse_chunk_bytes:
            buffers = {key: int(counters[1][key]) - int(counters[0][key])
                       for key in ("zlibReuseTotal", "zlibReturnTotal", "zlibUnjoinedTotal", "zlibChunksTotal")}
            require(all(n >= 0 for n in buffers.values())
                    and buffers["zlibReturnTotal"] + buffers["zlibUnjoinedTotal"] <= buffers["zlibChunksTotal"],
                    buffers)
            if args.sustain:
                require(buffers["zlibReuseTotal"] > 0, "expected joined chunk snapshots to be reused")
            print("verified buffer leases", buffers)
        if args.worker_timings:
            from report_workers import activity
            peak, elapsed = activity(counters[0], counters[1], args.workers)
            print("verified compression activity", peak, elapsed)
        print("worker blocks between ready and final drain", delta)
        if args.workers and not any(t > 0 for t in workers):
            print("live worker CPU time unavailable or below clock resolution")
        pauses = [float(n) for n in re.findall(r"Pause .*? ([\d.]+)ms", (folder / "gc-lab.log").read_text("utf8"))]
        print("live thread CPU ms at final checkpoint", totals, "whole JVM GC pauses", len(pauses),
              "max ms", max(pauses, default=0))
    if args.cycle_worlds:
        laps = re.findall(r"NutProbe cycleReleased lap=(\d+) ticks=(\d+) maxGapMs=([\d.]+) wallMs=([\d.]+)", result)
        require([lap[0] for lap in laps] == ["1", "2"], "incomplete unload cycle")
        peaks = list(map(int, re.findall(r"NutProbe cycleReleased lap=\d+ [^\n]*maxRemoved=(\d+)", result)))
        require(len(peaks) == 2 and all(0 < n <= args.cycle_worlds for n in peaks), "missing removal counts")
        if args.pace_expired_unloads:
            require(max(peaks) <= args.unloads_per_tick, ("unload budget exceeded", peaks))
            if args.unload_delay_ticks * args.unloads_per_tick + args.unloads_per_tick < args.cycle_worlds:
                require(" action=pace ticks=" in result, "did not reach the deadline while full")
        print("verified maximum removals per tick", peaks)
        for i in range(1100, 1100 + args.cycle_worlds):
            require(result.count("NutProbe unloadSave=PERSONAL_DIM_%d " % i) == 2, "wrong unload event count")
        if args.pack_unload_items and args.cycle_worlds > 1:
            hits = re.findall(r"\[NutUnload\] dim=\d+ itemDataHits=(\d+) itemDataInvalidations=(\d+)", result)
            expected_hits = [(str(i), "0") for i in range(args.cycle_worlds)] * 2
            require(hits == expected_hits, "expected one validated registry per group, got " + str(hits[:12]))
            print("verified independent unload registry groups", len(hits), "writes,", 2 * (args.cycle_worlds - 1), "hits")
            list_hits = re.findall(r"\[NutUnload\] dim=\d+ itemDataHits=\d+[^\n]*?modListHits=(\d+) "
                                   r"fluidListHits=(\d+) listChanges=(\d+)", result)
            if args.pack_unload_lists:
                require(list_hits == [(i, i, "0") for i, _ in expected_hits], "incomplete unload list reuse")
                print("verified independent unload list groups", len(list_hits))
            else:
                require(not list_hits, "unexpected unload list hits")
        if args.machines:
            require(result.count("NutProbe cycleGT GT machines=%d " % (args.cycle_worlds * args.machines)) == 2,
                    "missing hotloaded GT machines")
        if args.cycle_snapshots:
            verify_cycles(folder, result, args)
        print("verified two unload / hotload cycles (lap, ticks, peak ms, total ms)", laps)
    if args.unload_scenario in ("reactivate", "veto", "stop", "savefail"):
        verify_end_chest(folder, result, args.unload_scenario)
    if args.duplicate_forge or (args.unload_scenario == "forge" and args.join_forge_unloads):
        prefix = "[NutUnload] dim=1 action="
        require(result.count(prefix + "joinForge ") == 1 and result.count("NutProbe explicitForgeQueued") == 1
                and result.index(prefix + "defer ") < result.index(prefix + "joinForge ticks=1 ")
                < result.index("NutProbe explicitForgeQueued") < result.index("NutProbe stallFinishedMs="),
                "Forge duplicate did not join the waiting world")
        require(result.count("Unloading dimension 1\n") == 1, "wrong final End removal count")
        print("verified duplicate Forge request at tick 1 and exactly one End removal")
    elif args.join_forge_unloads:
        require("[NutUnload] dim=1 action=joinForge " not in sample, "unrelated Forge request joined")
    if args.unload_scenario == "stop":
        require(result.index("Stopping server") < result.index("NutProbe stallFinishedMs=")
                < result.index("Unloading dimension 1\n") and result.count("Unloading dimension 1\n") == 1,
                "shutdown skipped drain or duplicated unload")
        require("NutProbe endUnload " not in result and "merged=false complete=true" in result, "wrong shutdown path")
        worlds, = re.findall(r"\[NutSave\] merged=false complete=true worlds=(\d+)", result)
        files = list((folder / "World").rglob("level.dat"))
        require(len(files) >= int(worlds) and folder / "World/DIM1/level.dat" in files, "incomplete shutdown")
        compare((args.base or folder) / "World/level.dat", files)
        region_check.verify(folder)
        print("PASS pending stop, MOD hashes unchanged", folder)
        return
    if args.stall_ms or args.unload_scenario in NO_STALL:
        elapsed = "0"
        if args.stall_ms:
            elapsed, = re.findall(r"NutProbe stallFinishedMs=([\d.]+)", sample)
        wait, = re.findall(r"NutProbe unloadSave=DIM1 waitMs=([\d.]+)", sample)
        (ticks, gap, wall), = re.findall(r"NutProbe stallResult ticks=(\d+) maxGapMs=([\d.]+) wallMs=([\d.]+)", sample)
        require(float(elapsed) >= args.stall_ms - 5 and sample.count("NutProbe stallResult") == 1, "incomplete delay")
        require("Unloading dimension 1\n" in sample and sample.count("NutProbe endUnload ") == 1, "missing End unload")
        require(sample.index("NutProbe round=1 ") < sample.index("NutProbe armedEnd ")
                < sample.index("NutProbe stallQueuedMs=") < sample.index("NutProbe round=2 "), "unmatched trigger")
        dim = "[NutUnload] dim=1 action="
        print("End stall ms", elapsed, "ticks during wait", ticks, "longest gap ms", gap, "unload ms", wait, "wall ms", wall)
        if args.unload_scenario in NO_STALL:
            require("completed=true chunks=0" in sample and "NutProbe stallFinishedMs=" not in sample, "synthetic delay")
            if args.unload_scenario == "read":
                require(sample.index("NutProbe asyncQueued ") < sample.index(dim + "reading")
                        < sample.index("NutProbe asyncPublished ") < sample.index(dim + "cancel ")
                        < sample.index("NutProbe releasedEnd") < sample.index("NutProbe endUnload "),
                        "read did not protect the world through publication")
            elif args.unload_scenario in ("listenerRead", "saveRead"):
                stage = "NutProbe " + args.unload_scenario
                require(sample.count(stage) == 1
                        and sample.index(stage) < sample.index("NutProbe asyncQueued ")
                        < sample.index(dim + "declined") < sample.index("NutProbe asyncPublished ")
                        < sample.index("NutProbe releasedEnd") < sample.index("NutProbe endUnload ")
                        < sample.index("Unloading dimension 1\n"), "lost read submitted during unload event")
        elif args.unload_scenario == "forgeFirst":
            require(sample.index("NutProbe explicitForgeQueued") < sample.index("NutProbe endUnload ")
                    < sample.index("NutProbe stallFinishedMs=") < sample.index("Unloading dimension 1\n")
                    and int(ticks) == 0 and "completed=false chunks=0" in sample
                    and float(wait) >= args.stall_ms - 100 and dim not in sample,
                    "standalone Forge request was changed")
        elif args.unload_scenario == "forge" and not args.join_forge_unloads:
            require(sample.index(dim + "defer") < sample.index("NutProbe explicitForgeQueued")
                    < sample.index("NutProbe endUnload ") < sample.index("NutProbe stallFinishedMs=")
                    < sample.index("Unloading dimension 1\n"), "incorrect explicit Forge unload order")
            require(int(ticks) == 1 and "completed=false chunks=0" in sample and float(wait) >= args.stall_ms - 1000
                    and sample.count(dim) == 1 and sample.count("Unloading dimension 1\n") == 1,
                    "stale scheduled request or early Forge removal")
        elif args.unload_scenario == "direct":
            require("NutProbe directEnd removed=true" in sample and int(ticks) == 1
                    and "completed=false chunks=0" in sample and float(wait) >= args.stall_ms - 1000, "direct unload changed")
        elif args.unload_delay_ticks == 0:
            require(int(ticks) == 0 and float(wait) >= args.stall_ms - 100, "did not reproduce blocking unload")
        elif args.unload_scenario == "limit":
            require(dim + "limit ticks=" + str(args.unload_delay_ticks) + " " in sample
                    and "completed=false chunks=0" in sample and float(wait) > 0, "deadline did not block safely")
        else:
            require(int(ticks) > 0 and "completed=true chunks=0" in sample, "unload began with pending writes")
            require(float(gap) < args.stall_ms / 2 and float(wait) < args.stall_ms / 2, "large stall persisted")
            require(dim + "defer" in sample and dim + "unload" in sample, "missing scheduling events")
            if args.unload_scenario in ("reactivate", "veto"):
                require("NutProbe reloadedEnd " in sample and sample.index("NutProbe releasedEnd")
                        < sample.index("NutProbe endUnload "), "reactivation not exercised")
                if args.unload_scenario == "reactivate":
                    require(dim + "cancel" in sample and "NutProbe reloadedEnd busy=true" in sample, "stale request")
                else:
                    require(dim + "declined" in sample and sample.count("NutProbe vetoedEnd") == 1, "veto lost")
    if args.flush_probe:
        elapsed = re.findall(r"NutProbe flushMs=([\d.]+) boost=(\w+)", sample)
        require(len(elapsed) == (args.rounds - 1 if args.alternate_priority else 1), elapsed)
        if args.pulse_priority:
            require("NutProbe pulse priority=5" in sample and "NutProbe pulse priority=1" in sample, "no priority samples")
        if args.pulse_priority:
            print("explicit flush ms, priority changed every second", [value for value, _ in elapsed])
        else:
            print("explicit flush ms, temporarily boosted", elapsed)
    rows = [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in sample.splitlines() if "[NutSave] merged=true" in line]
    probes = re.findall(r"NutProbe round=\d+ events=(\d+) unique=(\d+)", sample)
    require(len(probes) == len(rows) == args.rounds, (len(probes), len(rows)))
    if args.tick_series:
        from report_series import verify as verify_series
        series = verify_series(sample, args.period, args.rounds)
        print("verified exact tick samples", args.period * args.rounds)
        if args.tick_pacing:
            from report_pacing import verify as verify_pacing
            verify_pacing(sample, series)
            print("verified consecutive tick intervals", args.period * args.rounds - 1)
    if args.tick_trial:
        from report_trial import verify
        trials = verify(sample, args.tick_trial, args.trial_seed, args.period, args.rounds, args.trial_allocations)
        if args.tick_series:
            from report_series import check_trial
            check_trial(series, trials, args.trial_seed)
    if args.machines:
        checks = re.findall(r"NutProbe GT machines=(\d+) id=\d+ inputs=(\d+) running=(\d+) outputs=(\d+) EU=(\d+) timer0=(\d+)", sample)
        total = str(args.machines * args.dimensions)
        outputs = str(args.machines * args.dimensions * args.products)
        require(len(checks) == args.rounds + 1 and checks[-1][:4] == (total, "0", "0", outputs), checks)
        if args.sustain:
            require(checks[0][1] == total and int(checks[0][4]) == int(total) * 2048, "missing initial charge")
            for index, row in enumerate(checks[1:], 1):
                require(row[1:4] == ("0", "0", str(int(total) * index))
                        and int(row[4]) == int(total) * 1536, (index, row))
        elif args.resume:
            region_check.verify_resume(args.base, args.dimensions, args.machines, checks)
        elif args.base:
            require(checks[0][:5] == checks[-1][:5], "inventory or energy drift after restart")
            require(checks[0][4] == (args.base / ".energy").read_text(), "lost energy on restart")
        else:
            require(checks[0][1] == total and int(checks[-1][4]) < int(checks[0][4]), "no GT work")
        (folder / ".energy").write_text(checks[-1][4])
        print("GT counts (machines, inputs, running, outputs, EU, timer)", checks)
    disabled = [set() for _ in rows]
    for index, name in re.findall(r"NutProbe noAutoSave round=(\d+) world=(\S+)", sample):
        disabled[int(index) - 1].add(name)
    if any(disabled):
        print("worlds with automatic saving disabled in these windows", disabled)
    for index, (row, (events, unique)) in enumerate(zip(rows, probes)):
        require(row["complete"] == "true" and row["worlds"] == events == unique and row["attempts"] == "3"
                and int(events) >= args.dimensions + 1, (row, events, unique))
        if args.compare_empty_tickets:
            empty, hits, occupied = (int(row[k]) for k in ("emptyTicketChecks", "emptyTicketHits", "occupiedTicketWrites"))
            require(occupied == (args.dimensions if args.industrial_lines else 0)
                    and empty + occupied == int(events) - len(disabled[index]) and 0 <= hits <= empty, row)
            if index:
                require(hits > 0, "no verified empty ticket files")
        else:
            require("emptyTicketHits" not in row, "unexpected empty ticket comparison")
        if args.pack_lists:
            require(int(row["modListHits"]) == int(row["fluidListHits"]) and row["listChanges"] == "0"
                    and int(row["modListHits"]) == int(events) - len(disabled[index]) - 1, row)
            if args.stream_lists:
                require(int(row["fluidValuePasses"]) == int(row["fluidListHits"])
                        and 0 < int(row["streamedLists"]) <= 2 * int(row["modListHits"]), row)
        if args.pack_items:
            require(int(row["itemDataHits"]) > 0 and row["itemDataInvalidations"] == "0", row)
            expected_age = index % 8 if args.carry_registry else 0
            require(int(row.get("itemDataAge", "0")) == expected_age, ("registry age", index, row))
            if args.carry_registry:
                require(int(row["itemDataHits"]) == int(events) - len(disabled[index]) - (expected_age == 0),
                        ("unchecked first world", row))
            if args.direct_registry:
                require(int(row["directRegistryChecks"]) == 2 * int(row["itemDataHits"]), row)
    if args.workers:
        require(int(rows[-1]["gzipBlocksTotal"]) > 0, "parallel compression was not exercised")
        if args.pack_items and "gzipSharedWritesTotal" in rows[-1]:
            require(int(rows[-1]["gzipSharedWritesTotal"]) > 0, "shared blocks were not exercised")
    if args.parallel_chunks and args.machines >= 256:
        require(int(rows[-1]["zlibChunksTotal"]) > 0, "parallel chunk path was not exercised")
    if args.compare_empty_tickets:
        ticket_check.verify(folder / "World", args.dimensions, args.industrial_lines)
    files = list((folder / "World").rglob("level.dat"))
    autosaves = list(saved.glob("*.dat"))
    require(len(files) >= args.dimensions + 1 and len(autosaves) >= args.dimensions + 1, "incomplete world metadata")
    reference = (args.base or folder) / "World/level.dat"
    if args.pack_lists:
        # A world may fire a Bukkit save event while its provider's canSave
        # is false. Require an untouched file to be byte-identical to the
        # stopped seed. Do not waive any checks on newly written data.
        unchanged = []
        for f in autosaves:
            if all(f.stem in names for names in disabled) and args.base and f.stem != "World":
                seed = args.base / "World" / f.stem / "level.dat"
                if seed.is_file():
                    require(f.read_bytes() == seed.read_bytes(), "changed disabled snapshot " + f.name)
                    unchanged.append(f)
        compare(reference, files + [f for f in autosaves if f not in unchanged], folder / "World/level.dat")
        if unchanged:
            compare(reference, unchanged)
            print("verified exact previous bytes for disabled snapshots", [f.stem for f in unchanged])
    else:
        compare(reference, files + autosaves)
    region_check.verify(folder)
    if args.industrial_lines:
        if args.ticket_industry:
            checks = re.findall(r"NutProbe ticketIndustry round=(\d+) chunks=(\d+) policyClasses=(\d+)", result)
            require(checks == [(str(n), str(args.dimensions * 3), "0" if n == 0 else "3")
                               for n in range(args.rounds + 1)], "incomplete chunk ticket observations")
            print("verified active industrial chunks", args.dimensions * 3, "checkpoints", len(checks))
        industrial_check.verify(result, folder, args)
        if args.watch_moves:
            import move_check
            machines = args.dimensions * args.industrial_lines * (2 if args.fork_industry else 1)
            # GTNH 2.9.0's Hodgepodge redirects the pull helper before start.
            # Require both its observed signature and the 1.2 event contract.
            moves = move_check.verify(result, machines, args.industrial_batch, args.rounds, args.hopper_owners,
                                      redirected=True)
            print("verified chest transfer events", moves)
    if args.ae_lines:
        ae_check.verify(result, folder, args)
    if args.lab_collector:
        from report_collectors import seal
        seal(folder, Path(shutil.which("java")).resolve(strict=True), args.lab_collector)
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
    parser.add_argument("--lab-kit", help="reuse verified test copies of unchanged JARs and libraries, one fresh lab at a time")
    parser.add_argument("--dimensions", type=int, default=16)
    parser.add_argument("--cycle-worlds", type=int, default=0, help="empty and hotload N private worlds twice after sampling")
    parser.add_argument("--cycle-snapshots", action="store_true", help="capture unload output before hotload, validation only")
    parser.add_argument("--cpu-report", action="store_true", help="sample live JVM threads after the last flush and log GC")
    parser.add_argument("--watch-io", action="store_true", help="observe idle queue on ticks without flushing")
    parser.add_argument("--record-ticks", action="store_true", help="local-only JFR after readiness, use --cpu-report --watch-io")
    parser.add_argument("--normal-process", action="store_true", help="use normal priority for this isolated Windows JVM")
    parser.add_argument("--machines", type=int, default=0, help="GT LV electric furnaces per synthetic private world")
    parser.add_argument("--in-flight", action="store_true", help="stop during a second furnace recipe, then retest with --base")
    parser.add_argument("--sustain", action="store_true", help="refill each furnace after every verified batch")
    parser.add_argument("--flush-probe", action="store_true", help="time a synchronous flush after the first autosave")
    parser.add_argument("--stall-ms", type=int, default=0, help="lab only, delay one queued callback at last End chunk")
    parser.add_argument("--unload-delay-ticks", type=int, default=0, help="maximum deferral of empty automatic unload")
    parser.add_argument("--pace-expired-unloads", action="store_true", help="respect the empty-world budget past the IO deadline")
    parser.add_argument("--unloads-per-tick", type=int, default=1, help="target for eligible automatic unloads, 0 unlimited")
    parser.add_argument("--unload-scenario", default="auto",
                        choices=("auto", "reactivate", "veto", "limit", "stop", "direct", "forge", "forgeFirst", *NO_STALL))
    parser.add_argument("--probe-priority", action="store_true", help="test normal writer priority during that flush only")
    parser.add_argument("--alternate-priority", action="store_true", help="alternate diagnostic priority on successive flushes")
    parser.add_argument("--pulse-priority", action="store_true", help="alternate priority each second during a diagnostic flush")
    parser.add_argument("--seed", type=int, default=38927)
    parser.add_argument("--base", type=Path, help="copy the World of a successful earlier pack lab run")
    parser.add_argument("--workers", type=int, choices=range(5), default=0)
    parser.add_argument("--rounds", type=int, default=6)
    parser.add_argument("--period", type=int, default=120)
    parser.add_argument("--stock-tables", action="store_true")
    parser.add_argument("--poll-io", action="store_true")
    parser.add_argument("--pack-items", action="store_true")
    parser.add_argument("--seed-industry", action="store_true", help="build new lines on a passed marker-only base")
    parser.add_argument("--ticket-industry", action="store_true", help="use actual Railcraft tickets for industry admission")
    parser.add_argument("--span-industry", action="store_true", help="place GT power lines across both signed X chunk boundaries")
    parser.add_argument("--industrial-batch", type=int, default=4, help="items per line, metered steam every 600 ticks")
    parser.add_argument("--wireless-links", type=int, default=0, help="independent wireless links per pair of industrial dimensions")
    parser.add_argument("--ae-ports", type=int, choices=(1, 4), default=1, help="independent inputs per ME drive")
    parser.add_argument("--ae-standard", action="store_true", help="use finite standard ME energy cells instead of dense")
    parser.add_argument("--ae-lines", type=int, default=0, help="independent ME drive/port networks per world")
    parser.add_argument("--ae-items", type=int, default=16384, help="first network's stone count, subsequent grids decrease by one")
    parser.add_argument("--seed-ae", action="store_true", help="add new ME grids to a stopped fixture without them")
    parser.add_argument("--fork-industry", action="store_true", help="two real LV furnaces sharing the last tin cable")
    parser.add_argument("--supply-chests", action="store_true", help="stock one ordinary source chest above each input hopper")
    parser.add_argument("--large-industry", action="store_true", help="explicit 1025..1920 powered lines on a compact seed")
    parser.add_argument("--industrial-lines", type=int, default=0, help="real steam, cable, hopper and blast lines per world")
    parser.add_argument("--packet-single-probe", action="store_true", help="also check a real S21 on an industrial chunk")
    parser.add_argument("--packet-singles", action="store_true", help="enable S21 worker snapshots and the S21 check")
    parser.add_argument("--packet-inputs", action="store_true", help="reuse exact-length isolated packet snapshots")
    parser.add_argument("--packet-buffers", action="store_true", help="reuse worker-local packet deflaters and buffers")
    parser.add_argument("--packet-workers", type=int, choices=(0, 1, 2), help="in-memory GTNH bulk packet test")
    parser.add_argument("--listener-stride", type=int, default=0, help="sample admitted FML world tick handlers")
    parser.add_argument("--profile-parallel", action="store_true", help="replay time costs with per-tick barriers")
    parser.add_argument("--profile-peaks", action="store_true", help="keep four ordinary peaks and a save per window for local GC analysis")
    parser.add_argument("--profile-server-events", action="store_true", help="time server START/END and all outer ASM callbacks")
    parser.add_argument("--verify-links", action="store_true", help="check the link counters against deliberate reads on chest pushes")
    parser.add_argument("--profile-links", action="store_true", help="count direct inter-world calls for offline grouping")
    parser.add_argument("--profile-queries", action="store_true", help="count world reads and per-machine chunk lookups")
    parser.add_argument("--profile-tile-checks", action="store_true", help="count and sample tile eligibility tests")
    parser.add_argument("--profile-phases", action="store_true", help="time Forge, world, entities and tracker per dimension")
    parser.add_argument("--profile-stride", type=int, default=0, help="sample one tile per power-of-two group")
    parser.add_argument("--stream-lists", action="store_true", help="compare static string references during collection")
    parser.add_argument("--pack-lists", action="store_true", help="check packed mod and fluid list wire bytes")
    parser.add_argument("--pack-unload-lists", action="store_true", help="reuse matched group lists during empty-world saves")
    parser.add_argument("--shared-list-blocks", action="store_true", help="precompress sealed lists as shared DEFLATE blocks")
    parser.add_argument("--worker-timings", action="store_true", help="observe compression interval overlap and waits")
    parser.add_argument("--coalesce-gzip-writes", action="store_true", help="combine completed gzip fragments for file output")
    parser.add_argument("--compact-gzip-buffers", action="store_true", help="smaller private list gap buffers")
    parser.add_argument("--shared-checksums", action="store_true", help="combine CRC of immutable shared payloads")
    parser.add_argument("--reuse-chunk-bytes", action="store_true", help="reuse fully joined Anvil snapshots")
    parser.add_argument("--reuse-deflaters", action="store_true", help="reuse bounded private compression workspaces")
    parser.add_argument("--region-timings", action="store_true", help="time region opens at ready and drain")
    parser.add_argument("--bulk-region-headers", action="store_true", help="read both Anvil header tables together")
    parser.add_argument("--compare-empty-tickets", action="store_true", help="compare exact empty Forge files in silent saves")
    parser.add_argument("--guard-region-cache", action="store_true", help="keep evicted outputs on live region handles")
    parser.add_argument("--stage-regions", action="store_true", help="stage new sectors before changing Anvil locations")
    parser.add_argument("--stage-failure", action="store_true", help="inject a short write to a scratch file after drain")
    parser.add_argument("--reserve-tile-tags", action="store_true", help="pre-size exact GT machine NBT maps")
    parser.add_argument("--direct-tag-write", action="store_true", help="iterate plain NBT map entries once")
    parser.add_argument("--compact-index", action="store_true", help="retire empty Thermos buckets and test replacements")
    parser.add_argument("--world-listeners", action="store_true", help="split typed world listener calls")
    parser.add_argument("--chunk-slots", action="store_true", help="trial a 4x4 coordinate-indexed chunk cache")
    parser.add_argument("--watch-moves", action="store_true", help="audit hopper move events in a stocked fixture")
    parser.add_argument("--hopper-owners", action="store_true", help="use the just-resolved owner of an exact chest")
    parser.add_argument("--small-entity-queries", action="store_true", help="defer one-block hopper result arrays")
    parser.add_argument("--lab-collector", choices=("g1", "parallel"),
                        help="isolated JVM comparison only, explicit GC flag with verified log")
    parser.add_argument("--tick-pacing", action="store_true", help="measure start gaps including time outside tick bodies")
    parser.add_argument("--tick-series", action="store_true", help="ordered tick durations in the local lab log")
    parser.add_argument("--trial-allocations", action="store_true", help="ordinary tick allocation counters by trial arm")
    parser.add_argument("--tick-trial", choices=("control", "worldListeners", "chunkSlots",
                                                "smallEntityQueries", "hopperOwners", "sparseChunks"),
                        help="interleave two implementations on ordinary ticks, diagnostic only")
    parser.add_argument("--trial-seed", type=int, default=1, help="opposite signs reverse assignments")
    parser.add_argument("--save-energy-cells", action="store_true", help="include loaded finite AE2 energy cells in full saves")
    parser.add_argument("--fast-intervals", action="store_true", help="avoid division by one without skipping clock reads")
    parser.add_argument("--single-ticket", action="store_true", help="one weak-map lookup per persistent ticket query")
    parser.add_argument("--carry-registry", action="store_true", help="check first-world revalidation across silent saves")
    parser.add_argument("--direct-registry", action="store_true", help="verify vanilla slot order, still check names and IDs")
    parser.add_argument("--join-forge-unloads", action="store_true", help="join a later Forge request to an existing wait")
    parser.add_argument("--duplicate-forge", action="store_true", help="also request the waiting dimension through Forge")
    parser.add_argument("--pack-unload-items", action="store_true", help="reuse verified ItemData in one group of requests")
    parser.add_argument("--parallel-chunks", action="store_true")
    parser.add_argument("--compact", action="store_true", help="keep only each test marker's chunk loaded")
    args = parser.parse_args()
    require(0 <= args.cycle_worlds <= args.dimensions and (not args.cycle_worlds or (
        args.compact and not args.in_flight and not args.sustain and not args.stall_ms)), "invalid cycle scenario")
    require(not args.cycle_snapshots or args.cycle_worlds and args.base, "cycle snapshots require a previous fixture")
    require(0 <= args.stall_ms <= 45000 and 0 <= args.unload_delay_ticks <= 1200, "invalid delay")
    require(0 <= args.unloads_per_tick <= 256, "invalid automatic unload limit")
    require(not args.pace_expired_unloads or args.unloads_per_tick and args.unload_delay_ticks,
            "deadline pacing needs both an active scheduler and an unload budget")
    require(not args.listener_stride or (args.profile_phases and 1 <= args.listener_stride <= 65536
            and not (args.listener_stride & (args.listener_stride - 1))), "invalid listener sampling")
    require(not (args.packet_buffers or args.packet_singles or args.packet_inputs) or args.packet_workers,
            "packet buffer reuse and single snapshots need at least one packet worker")
    require(not (args.packet_single_probe or args.packet_singles)
            or args.packet_workers is not None and args.industrial_lines and args.base and args.period >= 100,
            "S21 probe needs packet workers (0 for reference), an industrial base and at least 100 ticks")
    require(not args.verify_links or args.profile_links and args.watch_moves and args.ticket_industry
            and args.dimensions in range(2, 17, 2) and not args.fork_industry and not args.ae_lines
            and not args.wireless_links, "paired read control requires an even number of simple ticketed test worlds")
    require(not args.profile_links or args.profile_queries and args.profile_parallel,
            "world links need query counts and scheduling replay")
    require(not args.profile_parallel or args.profile_phases, "scheduling replay needs per-phase costs")
    require(not args.profile_phases or args.profile_stride, "phase reporting needs an active profiler")
    require(not args.profile_server_events or args.profile_phases, "server events require phase timing")
    require(not args.profile_peaks or args.profile_server_events and args.cpu_report and args.watch_io,
            "tick peaks require server events, CPU counters and writer observations")
    require(not args.profile_queries or args.profile_stride, "query counts need an active profiler")
    require(not args.profile_tile_checks or args.profile_stride, "tile checks need an active profiler")
    require(not args.profile_stride or (1 <= args.profile_stride <= 65536
            and not (args.profile_stride & (args.profile_stride - 1)) and 100 <= args.period <= 12000),
            "invalid profile interval or stride")
    require(not args.stream_lists or args.pack_lists, "streaming validation needs packed lists")
    require(not args.carry_registry or (args.pack_items and args.pack_lists), "carry test requires full wire verification")
    require(not args.direct_registry or args.pack_items, "direct check requires packed ItemData")
    require(not args.pack_unload_lists or (args.pack_unload_items and args.pack_lists and args.cycle_worlds > 1),
            "unload list coverage needs grouped unloads and both packing options")
    require(not args.region_timings or args.cpu_report, "region timings need CPU report")
    require(not args.guard_region_cache or args.region_timings, "cache guard tests require --region-timings")
    require(not args.stage_regions or (args.region_timings and args.bulk_region_headers),
            "staged region test requires --region-timings --bulk-region-headers")
    require(not args.compare_empty_tickets or args.unload_scenario != "stop", "need complete checks")
    require(not args.stage_failure or (args.stage_regions and args.dimensions and not args.cycle_worlds
            and not args.in_flight and not args.industrial_lines and args.unload_scenario in ("auto", "overlap")
            and not args.stall_ms), "staged failure needs an independent staged run with personal dimensions")
    require(not (args.chunk_slots or args.tick_trial == "chunkSlots") or args.compact_index, "chunk slots need compact index")
    require(not args.lab_collector or args.tick_series and args.industrial_lines and args.base and args.seed_industry
            and not args.normal_process and not args.tick_trial and not args.watch_moves
            and not args.record_ticks and not args.profile_stride,
            "collector study requires fresh industrial workload at reduced priority with only tick series")
    require(not args.tick_pacing or args.tick_series, "pacing requires a tick series")
    require(not args.tick_series or args.watch_io and args.cpu_report and 100 <= args.period <= 12000,
            "tick series needs CPU, writer and tick counters")
    require(not args.trial_allocations or args.tick_trial, "allocation accounting needs an isolated tick trial")
    require(not args.tick_trial or args.watch_io and args.cpu_report and 100 <= args.period <= 12000
            and 0 < abs(args.trial_seed) <= 2147483647 and not args.record_ticks and not args.profile_stride
            and not (args.tick_trial == "sparseChunks" and not args.stock_tables)
            and not (args.tick_trial == "worldListeners" and args.world_listeners)
            and not (args.tick_trial == "hopperOwners" and args.hopper_owners)
            and not (args.tick_trial == "smallEntityQueries" and args.small_entity_queries)
            and not (args.tick_trial == "chunkSlots" and args.chunk_slots), "invalid tick trial")
    require(not args.record_ticks or args.cpu_report and args.watch_io, "recording needs CPU and I/O metadata")
    require(not args.worker_timings or args.cpu_report and args.workers, "worker timings need CPU report and workers")
    require(not (args.shared_checksums or args.compact_gzip_buffers) or args.shared_list_blocks,
            "shared metadata tests require shared list blocks")
    require(not args.coalesce_gzip_writes or (args.workers and args.cpu_report), "file gather needs workers and telemetry")
    require(not args.reuse_chunk_bytes or (args.parallel_chunks and args.cpu_report),
            "Anvil snapshot reuse needs chunk compression and CPU counters")
    require(not args.reuse_deflaters or args.workers, "compression pool requires workers")
    require(not args.shared_list_blocks or (args.workers and args.pack_lists and args.pack_items and args.cpu_report),
            "shared blocks require both packed list paths, workers and CPU telemetry")
    require(not args.pack_unload_items or args.pack_items and args.unload_delay_ticks, "enable pack-items and unload scheduling")
    require(not args.join_forge_unloads or args.unload_delay_ticks, "Forge joining needs an existing delay")
    require(not args.duplicate_forge or (args.join_forge_unloads
            and args.unload_scenario in ("reactivate", "veto", "limit", "stop")), "invalid duplicate scenario")
    require(not args.stall_ms or not args.flush_probe, "independent probes only")
    require(not args.watch_io or (not args.stall_ms and not args.flush_probe
            and args.unload_scenario in ("auto", "overlap")), "writer sampling needs unmodified file queue timing")
    if args.unload_scenario in NO_STALL:
        require(not args.stall_ms and not args.flush_probe, "no artificial delay in this scenario")
    elif args.unload_scenario != "auto":
        require(args.unload_delay_ticks and args.stall_ms, "missing scheduling or test delay")
    if args.unload_scenario in READ_CASES:
        require(args.base and args.unload_delay_ticks, "read needs a previous End region and scheduling")
    if args.unload_scenario == "savefail":
        require(os.name == "nt" and args.base and args.unload_delay_ticks, "use a disposable Windows lab copy")
    require(args.unload_scenario != "stop" or (not args.machines and not args.in_flight and not args.cpu_report),
            "stop uses the inventory fixture without a final snapshot")
    require(not args.parallel_chunks or args.workers > 0, "parallel chunks needs workers")
    require(not (args.probe_priority or args.alternate_priority) or args.flush_probe, "priority test requires --flush-probe")
    require(not args.pulse_priority or (args.flush_probe and args.workers and not args.probe_priority), "invalid pulse probe")
    require(0 <= args.dimensions <= 256 and args.rounds >= 3 and args.period >= 60, "invalid scenario")
    require(args.dimensions <= 32 or args.compact, "use --compact above 32 synthetic dimensions")
    require(0 <= args.machines <= 2048 and args.machines * args.dimensions <= 8192, "invalid GT load")
    require(not args.large_industry or args.industrial_lines and args.span_industry and args.base
            and args.cpu_report and args.watch_io, "large line test requires a base, signed chunks and resource observations")
    require(not args.ticket_industry or args.span_industry and args.period >= 100,
            "industrial tickets need signed chunk layout and time for anchor setup")
    require(not args.span_industry or args.industrial_lines >= 3, "spanning requires at least three lines")
    require(not args.seed_industry or args.industrial_lines and args.base, "seed industry needs a marker-only base")
    args.build_industry = bool(args.industrial_lines and (args.seed_industry or not args.base))
    duration = args.period * args.rounds
    require(not args.seed_ae or args.ae_lines and args.base, "seed AE requires an empty ME layout in a base")
    args.build_ae = bool(args.ae_lines and (args.seed_ae or not args.base))
    require(args.ae_items == 16384 or args.ae_lines, "AE items require networks")
    require(not args.ae_standard or args.ae_lines, "standard cells require networks")
    require(args.ae_ports == 1 or args.ae_lines and not args.ae_standard and args.ae_items <= 300000
            and args.ae_lines * args.dimensions <= 128 and duration <= 10000,
            "shared ME drives need dense cells, at most 128 grids, 300000 items/port and 10000 ticks")
    if args.ae_lines:
        require(args.compact and 1 <= args.dimensions <= 32 and 1 <= args.ae_lines <= 84
                and args.ae_lines * args.dimensions <= 512 and 1024 <= args.ae_items <= 1300000
                and 100 <= args.period and duration <= 18000
                and (not args.build_ae or duration >= args.ae_items // 256 + 200)
                and not (args.sustain or args.in_flight or args.cycle_worlds or args.machines)
                and args.unload_scenario in ("auto", "overlap"), "invalid ME lab conditions")
    args.partial_blast = args.build_industry and duration <= 6500
    require(not args.wireless_links or (args.industrial_lines and args.dimensions % 2 == 0
            and 1 <= args.wireless_links <= 25 and (not args.build_industry or duration >= 6200)),
            "wireless probe needs even industrial dimensions and time for unmodified GT transfer cycles")
    require(not args.fork_industry or args.ticket_industry and args.cpu_report and args.watch_io
            and industrial_layout.valid_branch(args.dimensions, args.industrial_lines),
            "branched circuits need tickets and at most 960 generators in 16 worlds")
    require(not args.watch_moves or args.supply_chests and args.build_industry and not args.tick_trial
            and args.industrial_batch <= 64, "move audit needs fresh stocked lines and no interleaved trial")
    require(not args.supply_chests or args.industrial_lines and args.ticket_industry and args.cpu_report
            and args.watch_io and industrial_layout.valid_stock(args.industrial_batch, duration, args.period,
                                                                args.build_industry),
            "supply chests require a bounded batch, ticketed industrial lines and writer/CPU observation")
    require(args.industrial_batch == 4 or args.supply_chests or args.industrial_lines and 5 <= args.industrial_batch <= 128,
            "invalid steam-fed batch size")
    if args.industrial_lines:
        require(not args.build_industry or duration >= 128 * args.industrial_batch + 300,
                "allow time for all furnace operations, transport and startup")
        require(args.compact and industrial_layout.valid_size(args.dimensions, args.industrial_lines, args.large_industry)
                and (args.supply_chests or 1000 <= duration <= 6500 or 7400 <= duration <= 18000)
                and not (args.sustain or args.in_flight or args.cycle_worlds or args.machines)
                and args.unload_scenario in ("auto", "overlap"), "invalid industrial lab conditions")
    args.resume = bool(args.base and (args.base / ".inflight").is_file())
    args.refilled = bool(args.sustain or (args.base and (args.base / ".refilled").is_file()))
    args.products = 2 if args.resume else 1
    if args.base and (args.base / ".products").is_file():
        args.products = max(args.products, int((args.base / ".products").read_text()))
    if args.in_flight:
        require(args.machines > 0 and args.products == 1, "in-flight test needs first-batch furnaces")
    if args.sustain:
        require(args.machines > 0 and not args.resume and not args.in_flight and args.period >= 160,
                "use --sustain with at least 160 ticks per recipe batch")
        args.products = args.rounds
    if args.machines:
        require(args.dimensions > 0 and args.compact and 600 <= args.period * args.rounds <= 1100,
                "use --compact and 600-1100 ticks for the playerless GT fixture")
    args.jar = args.jar.resolve(strict=True)
    require(args.jar.is_relative_to(BUILD) and args.jar.name.endswith("-server.jar"), args.jar)
    launch(setup(args), args)
