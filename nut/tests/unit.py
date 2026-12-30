"""Run with a JDK 21, a server jar and the matching libraries directory."""
import lzma
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import shutil
import zipfile

root = Path(__file__).resolve().parents[2]
jar, libs = [Path(arg).resolve(strict=True) for arg in sys.argv[1:3]]
with zipfile.ZipFile(jar) as server:
    default = server.read("log4j2.xml").decode("utf8").splitlines()
    terminal = server.read("nut/terminal.xml").decode("utf8").splitlines()
    before = 'packages="net.minecraft,com.mojang"'
    after = 'packages="com.mojang.util"'
    if (sum(s.count(before) for s in default) != 1
            or terminal != [s.replace(before, after) for s in default]):
        raise RuntimeError("Recheck optional Log4j discovery and rollover")
    print("PASS optional terminal config differs only by package discovery")
deps = [jar, libs / "net/minecraft/server/1.7.10/server-1.7.10.jar"]
for name in ("guava-17.0.jar", "snakeyaml-1.9.jar", "commons-lang-2.6.jar"):
    deps.append(next(libs.rglob(name)))
with tempfile.TemporaryDirectory() as temp:
    cp = os.pathsep.join(map(str, [temp] + deps))
    # Keep one executable copy of the exact loop header used for the dev class.
    world = (root / "eclipse/cauldron/src/main/java/net/minecraft/world/World.java").read_text("utf8")
    begin = world.index("        int tilesThisCycle = 0;")
    end = world.index("            io.github.crucible.nut.TickProfile.visitingTile();", begin)
    template = (root / "nut/tests/tools/TileCursorTest.java.in").read_text("utf8")
    from order_fixture import order_fixture
    order = order_fixture(root, temp)
    from tracker_fixture import tracker_test
    from ore_fixture import ore_test
    ores = ore_test(root, temp)
    tracker = tracker_test((root / "eclipse/cauldron/src/main/java/net/minecraft/entity/EntityTracker.java")
                           .read_text("utf8"), temp)
    cursor = Path(temp, "TileCursorTest.java")
    cursor.write_text(template.replace("        // WORLD_LOOP\n", world[begin:end]), encoding="utf8")
    provider = (root / "eclipse/cauldron/src/main/java/net/minecraft/world/gen/ChunkProviderServer.java").read_text("utf8")
    a = world.index("    public TileEntity getTileEntity(int ")
    b = world.index("    public void setTileEntity(int ", a)
    c = provider.index("    public Chunk provideChunk(int ")
    d = provider.index("    public Chunk safeLoadChunk(int ", c)
    anvil = (root / "eclipse/cauldron/src/main/java/net/minecraft/world/chunk/storage/AnvilChunkLoader.java").read_text("utf8")
    template = (root / "nut/tests/tools/SaveBoundaryTest.java.in").read_text("utf8")
    save = Path(temp, "SaveBoundaryTest.java")
    gt = Path(temp, "BaseMetaTileEntity.java")
    gt.write_text("package gregtech.api.metatileentity; public final class BaseMetaTileEntity {}", encoding="utf8")
    lo = provider.index("        int i = 0;", provider.index("    public boolean saveChunks(boolean "))
    hi = provider.index("        } // Paper - Timings", lo)
    check = anvil[anvil.index("    public void saveChunk(World "):anvil.index("    protected void addChunkToPending(")]
    safe = provider[provider.index("    public void safeSaveChunk("):provider.index("    public void populate(")]
    if anvil.count("EnergyCellSave.rejectPartial(p_75820_1_, e);") != 2:
        raise RuntimeError("supplemental save guards missing")
    save.write_text(template.replace("    // SAVE_CHUNK", check).replace("    // SAFE_SAVE", safe)
                    .replace("        // SAVE_LOOP", provider[lo:hi]), encoding="utf8")
    template = (root / "nut/tests/tools/TileLookupTest.java.in").read_text("utf8")
    lookup = Path(temp, "TileLookupTest.java")
    lookup.write_text(template.replace("    // WORLD_LOOKUP\n", world[a:b])
                      .replace("    // PROVIDER_LOOKUP\n", provider[c:d]), encoding="utf8")
    subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-proc:none", "-cp", cp, "-d", temp,
                    root / "src/main/java/net/minecraftforge/cauldron/configuration/WorldSaveBatch.java",
                    root / "src/main/java/net/minecraftforge/cauldron/configuration/OcFolderSweeps.java",
                    *sorted((root / "nut/tests").glob("*Test.java")), tracker, cursor, lookup, save, gt, order, ores, root / "nut/tests/YamlBench.java"],
                   cwd=temp, check=True)
    def run_test(target, *args, flags=(), classpath=cp):
        subprocess.run(["java", "-Xmx384M", "-XX:ActiveProcessorCount=3", *flags, "-cp", classpath, target, *args],
                       cwd=temp, check=True, timeout=120)
    # Alternate two small SRG inputs to invalidate the previous mapping.
    descriptor_cp = os.pathsep.join([cp] + [str(next(libs.rglob(name))) for name in (
        "asm-all-5.0.3.jar", "launchwrapper-1.12.jar", "lzma-0.0.1.jar",
        "jopt-simple-4.5.jar", "commons-lang3-3.12.0.jar")])
    for prefix in ("first", "second"):
        raw = (f"CL: x {prefix}/X\nCL: Aa {prefix}/One\nCL: BB {prefix}/Two\nCL: x$y {prefix}/Nested\n").encode()
        data = lzma.compress(raw, format=lzma.FORMAT_ALONE, preset=1)
        # LZMA's size field in the legacy reader cannot use an unknown length.
        Path(temp, prefix + ".lzma").write_bytes(data[:5] + len(raw).to_bytes(8, "little") + data[13:])
    subprocess.run(["javac", "--release", "17", "-proc:none", "-cp", descriptor_cp, "-d", temp,
                    root / "nut/tests/tools/DescriptorTest.java"], cwd=temp, check=True)
    for setting in ("true", "false"):
        run_test("DescriptorTest", "first.lzma", "second.lzma",
                 flags=["-Dnut.fastRemap=" + setting], classpath=descriptor_cp)
    run_test("UnloadQueueTest")
    run_test("li.cil.oc.common.OcSweepTest", flags=["-Dnut.saveTimings=false"])
    run_test("li.cil.oc.common.OcSweepTest", flags=["-Dgtnut.ocSweep=true", "-Dnut.saveTimings=false"])
    run_test("UnloadQueueTest", flags=["-Dnut.emptyQueue=true"])
    run_test("UnloadQueueTest", flags=["-Dnut.queueDrain=true"])
    run_test("UnloadQueueTest", flags=["-Dnut.emptyQueue=true", "-Dnut.queueDrain=true"])
    run_test("OreGridTest")
    run_test("OreGridTest", flags=["-Dnut.oreMatches=true"])
    run_test("io.github.crucible.nut.FlushTimingTest", "false")
    run_test("io.github.crucible.nut.FlushTimingTest", "true", flags=["-Dnut.flushTimings=true"])
    run_test("HashedIteratorTest")
    run_test("HashedViewTest")
    run_test("nut.tests.TileCursorTest")
    run_test("nut.tests.TrackerTest")
    run_test("nut.tests.TileLookupTest")
    run_test("io.github.crucible.nut.SharedChecksumTest")
    run_test("io.github.crucible.nut.TickProfileTest")
    run_test("io.github.crucible.nut.TickWindowTest")
    run_test("io.github.crucible.nut.TickMetricsTest")
    for timing in ("true", "false"):
        run_test("io.github.crucible.nut.NutDiagnosticsTest", flags=["-Dnut.saveGtOnStop=true",
                 "-Dnut.flushTimings=" + timing, "-Dnut.saveTimings=" + timing])
    run_test("io.github.crucible.nut.StallWatchTest", "false")
    run_test("io.github.crucible.nut.StallWatchTest", "true", flags=["-Dnut.stallWatch=true"])
    run_test("io.github.crucible.nut.HotSamplesTest", flags=["-Dnut.stallWatch=true"])
    run_test("io.github.crucible.nut.TickSeriesTest")
    run_test("io.github.crucible.nut.TickPacingTest")
    run_test("io.github.crucible.nut.TickPeaksTest")
    for period in (100, 101):
        run_test("io.github.crucible.nut.TickPeaksTest", str(period == 100).lower(),
                 flags=["-Dnut.tickReport=" + str(period), "-Dnut.profileTicks=100", "-Dnut.profilePeaks=true",
                        "-Dnut.profilePhases=true", "-Dnut.profileServerEvents=true"])
    run_test("io.github.crucible.nut.TickTrialTest")
    for links, parallel, queries in (("true", "true", "true"), ("false", "true", "true"),
                                     ("true", "false", "true"), ("true", "true", "false")):
        enabled = "false" not in (links, parallel, queries)
        run_test("io.github.crucible.nut.WorldLinksTest", str(enabled).lower(),
                 flags=["-Dnut.profileTicks=100", "-Dnut.profilePhases=true", "-Dnut.profileParallel=" + parallel,
                        "-Dnut.profileQueries=" + queries, "-Dnut.profileLinks=" + links])
    run_test("io.github.crucible.nut.EnergyCellSaveTest")
    for enabled in ("false", "true"):
        for stop in ("true", "false"):
            run_test("appeng.tile.networking.SaveBoundaryTest",
                     flags=["-Dnut.saveEnergyCells=" + enabled, "-Dnut.saveGtOnStop=" + stop])
    for mode in ("false", "true"):
        run_test("io.github.crucible.nut.TileQueriesTest", flags=["-Dnut.profileTicks=100",
                 "-Dnut.profileQueries=" + mode, "-Dnut.profileStride=1"])
    for mode, stride in (("false", 1), ("true", 1), ("true", 32), ("true", 128)):
        run_test("io.github.crucible.nut.TileChecksTest", flags=["-Dnut.profileTicks=100",
                 "-Dnut.profileTileChecks=" + mode, "-Dnut.profileStride=" + str(stride)])
    run_test("io.github.crucible.nut.CompressionActivityTest")
    for workers in (0, 1, 2, 3):
        run_test("io.github.crucible.nut.PacketCompressionTest", flags=["-Dnut.packetWorkers=" + str(workers)])
    for workers in (0, 1, 2):
        run_test("io.github.crucible.nut.PacketCompressionTest",
                 flags=["-Dnut.packetWorkers=" + str(workers), "-Dnut.packetSingles=true", "-Dnut.packetBuffers=true"])
    run_test("io.github.crucible.nut.PacketInputsTest")
    for workers, buffers in ((0, "false"), (1, "false"), (2, "true")):
        run_test("io.github.crucible.nut.PacketCompressionTest",
                 flags=["-Dnut.packetWorkers=" + str(workers), "-Dnut.packetInputs=true",
                        "-Dnut.packetSingles=true", "-Dnut.packetBuffers=" + buffers])
    run_test("EmptyWorldUnloadsTest")
    for step in ("false", "true"):
        flags = ["-Dnut.singleChunkStep=" + step]
        run_test("nut.tests.ChunkTickOrder", flags=flags)
        run_test("ChunkStepTest", step, flags=flags)
    run_test("ChunkMapTest", flags=["-Dnut.sparseChunks=false"])
    run_test("ChunkMapTest", flags=["-Dnut.sparseChunks=true"])
    run_test("SparseStorageTest")
    for words in ("true", "false"):
        run_test("ChunkMapTest", flags=["-Dnut.sparseChunks=true", "-Dnut.activeSlots=true",
                                       "-Dnut.chunkWords=" + words])
    for step in ("false", "true"):
        flags = ["-Dnut.sparseChunks=true", "-Dnut.chunkWords=true", "-Dnut.singleChunkStep=" + step]
        run_test("nut.tests.ChunkTickOrder", flags=flags)
        run_test("ChunkStepTest", step, flags=flags)
        run_test("ChunkMapTest", flags=flags)
        run_test("SparseStorageTest", flags=flags)
    run_test("ChunkMapTest", *(["bench"] if len(sys.argv) > 3 else []))
    with tempfile.TemporaryDirectory(dir=temp, prefix="nut-pack-") as sandbox:
        Path(sandbox, ".isolated").touch()
        Path(sandbox, "server.properties").write_text("server-ip=127.0.0.1\nserver-port=35978\n"
                "white-list=true\nenable-query=false\nenable-rcon=false\n", encoding="ascii")
        subprocess.run(["java", "-Xmx256M", "-XX:ActiveProcessorCount=2", "-Dnut.tickReport=160",
                        "-Dnut.lab.trial=sparseChunks", "-Dnut.lab.root=" + sandbox, "-cp", cp,
                        "io.github.crucible.nut.ActiveChunkTrialTest"], cwd=sandbox, check=True, timeout=60)
    for workers in (0, 1, 2, 4):
        run_test("io.github.crucible.nut.GzipTest", flags=["-Dnut.gzipWorkers=" + str(workers)])
    for mode in ("false", "true"):
        run_test("io.github.crucible.nut.CompressionBurstTest", flags=["-Dnut.gzipWorkers=2",
                 "-Dnut.gzipBurst=" + mode, "-Dnut.sharedListBlocks=true", "-Dnut.sharedChecksums=true",
                 "-Dnut.compactGzipBuffers=true", "-Dnut.reuseDeflaters=true"])
        run_test("io.github.crucible.nut.CompressionFallbackTest", flags=["-Dnut.gzipWorkers=1",
                 "-Dnut.workerTimings=" + mode, "-Dnut.sharedListBlocks=" + mode, "-Dnut.reuseDeflaters=" + mode])
    for workers, switch in [(0, "true"), (2, "false"), (1, "true"), (2, "true"), (3, "true"), (4, "true")]:
        run_test("io.github.crucible.nut.ChunkDeflaterTest",
                 flags=["-Dnut.gzipWorkers=" + str(workers), "-Dnut.parallelChunks=" + switch])
    for mode in ("true", "false"):
        extra = ["-Dnut.sharedListBlocks=true", "-Dnut.gzipWorkers=2", "-Dnut.reuseDeflaters=" + mode,
                 "-Dnut.workerTimings=" + mode]
        run_test("io.github.crucible.nut.GzipTest", flags=[*extra, "-Dnut.sharedChecksums=true",
                                                        "-Dnut.compactGzipBuffers=" + mode])
        run_test("io.github.crucible.nut.ChunkDeflaterTest",
                 flags=[*extra, "-Dnut.parallelChunks=true", "-Dnut.reuseChunkBytes=true"])
    for n in (1, 2, 4):
        run_test("io.github.crucible.nut.CoalescedGzipTest", flags=["-Dnut.gzipWorkers=" + str(n),
                 "-Dnut.coalesceGzipWrites=true", "-Dnut.sharedListBlocks=true", "-Dnut.sharedChecksums=true",
                 "-Dnut.compactGzipBuffers=true", "-Dnut.reuseDeflaters=true"])
    dev = root / "eclipse/cauldron/build/libs/cauldron.jar"
    dev_cp = os.pathsep.join(map(str, [dev.resolve(strict=True), temp] + deps[1:] + sorted(libs.rglob("koloboke*.jar"))))
    start = world.index("    public List getEntitiesWithinAABBExcludingEntity(Entity p_94576_")
    end = world.index("    public Entity findNearestEntityWithinAABB", start)
    # Use the actual merged World calls with the real dev Chunk. A factory-only
    # test misses Thermos' second reservation in Chunk, including on an empty hit.
    source = """package nut.tests;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.command.IEntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.chunk.Chunk;
@SuppressWarnings({"unchecked", "rawtypes"})
final class WorldQueryFixture {
    final double MAX_ENTITY_RADIUS = 2.0;
    Chunk chunk = new Chunk(null, -2, 0);
    boolean chunkExists(int x, int z) { return true; }
    Chunk getChunkFromChunkCoords(int x, int z) { return chunk; }
"""
    queries = Path(temp, "WorldQueryFixture.java")
    queries.write_text(source + world[start:end] + "}\n", encoding="utf8")
    dispatch = Path(temp, "ChunkDispatchTest.java")
    start = world.index("    public boolean checkChunksExist(int ")
    end = world.index("    public boolean chunkExists(int ", start)
    template = (root / "nut/tests/tools/ChunkDispatchTest.java.in").read_text("utf8")
    dispatch.write_text(template.replace("    // CHECK_RANGE\n", world[start:end]), encoding="utf8")
    listener_cp = dev_cp + os.pathsep + str(next(libs.rglob("asm-all-5.0.3.jar")))
    subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-proc:none",
                    "-cp", listener_cp, "-d", temp, queries, dispatch, *sorted((root / "nut/tests/dev").glob("*Test.java"))],
                   cwd=temp, check=True)
    run_test("HookShapeTest", str(dev), str(jar), classpath=listener_cp)
    run_test("WatcherInventoryTest", classpath=dev_cp)
    run_test("WatcherLockTest", classpath=dev_cp)
    hopper_cp = dev_cp + os.pathsep + str(next(libs.rglob("fastutil-*.jar")))
    for mode in ("false", "true"):
        run_test("HopperOwnersTest", classpath=hopper_cp,
                 flags=["-Dnut.hopperOwners=" + mode, "-Dnut.lab.watchMoves=true"])
    for mode in ("false", "true"):
        run_test("nut.tests.EntityQueryListsTest", classpath=dev_cp, flags=["-Dnut.smallEntityQueries=" + mode])
    for mode in ("false", "true"):
        run_test("io.github.crucible.nut.ServerEventTest", classpath=listener_cp,
                 flags=["-Dnut.profileTicks=100", "-Dnut.profileServerEvents=" + mode])
        run_test("io.github.crucible.nut.WorldListenersTest", classpath=listener_cp,
                 flags=["-Dnut.worldListeners=" + mode])
    for stride in (0, 1, 128, 3):
        run_test("io.github.crucible.nut.ListenerProfileTest", classpath=listener_cp,
                 flags=["-Dnut.profileTicks=100", "-Dnut.profilePhases=true", "-Dnut.listenerStride=" + str(stride)])
    for workers in (0, 2):
        run_test("io.github.crucible.nut.BulkPacketTest", flags=["-Dnut.packetWorkers=" + str(workers)], classpath=dev_cp)
    for workers, buffers in ((1, "false"), (2, "true")):
        run_test("io.github.crucible.nut.BulkPacketTest", classpath=dev_cp,
                 flags=["-Dnut.packetWorkers=" + str(workers), "-Dnut.packetSingles=true",
                        "-Dnut.packetBuffers=" + buffers])
    run_test("io.github.crucible.nut.BulkPacketTest", classpath=dev_cp,
             flags=["-Dnut.packetWorkers=2", "-Dnut.packetSingles=true",
                    "-Dnut.packetBuffers=true", "-Dnut.packetInputs=true"])
    run_test("ChunkRangeTest", *(["bench"] if len(sys.argv) > 3 else []), classpath=dev_cp)
    run_test("ChunkRangeTest", flags=["-Dnut.rangeChecks=false"], classpath=dev_cp)
    run_test("ChunkRangeTest", flags=["-Dnut.rangeChecks=true"], classpath=dev_cp)
    run_test("ChunkDispatchTest", classpath=dev_cp)
    run_test("ChunkDispatchTest", flags=["-Dnut.rangeChecks=false"], classpath=dev_cp)
    run_test("ChunkDispatchTest", flags=["-Dnut.rangeChecks=true"], classpath=dev_cp)
    run_test("ChunkRangeTest", flags=["-Dnut.compactChunkIndex=true"], classpath=dev_cp)
    region_cp = dev_cp + os.pathsep + str(next(libs.rglob("jopt-simple-4.5.jar")))
    for mode in ("true", "false"):
        run_test("EmptyTicketFilesTest", classpath=region_cp,
                 flags=["-Dnut.compareEmptyTickets=" + mode, "-Dnut.saveTimings=false"])
    for flags in ([], ["-Dnut.parallelChunks=true", "-Dnut.gzipWorkers=2", "-Dnut.reuseChunkBytes=true",
                       "-Dnut.bulkRegionHeaders=true"]):
        run_test("RegionCommitTest", flags=["-Dnut.stageRegionWrites=true", *flags], classpath=region_cp)
    run_test("RegionHeaderTest", classpath=region_cp)
    run_test("RegionHeaderTest", flags=["-Dnut.stageRegionWrites=true", "-Dnut.bulkRegionHeaders=false"],
             classpath=region_cp)
    run_test("RegionDefaultFailureTest", classpath=region_cp)
    for extra in (["-Dnut.bulkRegionHeaders=false"], ["-Dnut.bulkRegionHeaders=true"], ["-Dnut.bulkRegionHeaders=true",
                  "-Dnut.gzipWorkers=2", "-Dnut.parallelChunks=true", "-Dnut.stageRegionWrites=true"]):
        run_test("RegionCacheTest", flags=["-Dnut.guardRegionCache=true", *extra], classpath=region_cp)
    for mode in ("false", "true"):
        run_test("RegionHeaderTest", *(["bench"] if len(sys.argv) > 3 else []),
                 flags=["-Dnut.bulkRegionHeaders=" + mode],
                 classpath=region_cp)
        run_test("net.minecraft.nbt.NbtWriteTest", *(["bench"] if len(sys.argv) > 3 else []),
                 flags=["-Dnut.reserveTileTags=" + mode, "-Dnut.directTagWrite=" + mode], classpath=dev_cp)
        run_test("net.minecraftforge.cauldron.IntervalTest", flags=["-Dnut.fastIntervals=" + mode], classpath=dev_cp)
        run_test("io.github.crucible.nut.ChargeReadTest", flags=["-Dnut.enderZooChargeRead=" + mode], classpath=dev_cp)
        run_test("ChunkIndexTest", *(["bench"] if len(sys.argv) > 3 else []),
                 flags=["-Dnut.compactChunkIndex=" + mode], classpath=dev_cp)
        run_test("ChunkIndexTest", flags=["-Dnut.compactChunkIndex=" + mode, "-Dnut.chunkSlots=true"],
                 classpath=dev_cp)
        run_test("ChunkIndexTest", flags=["-Dnut.compactChunkIndex=" + mode, "-Dnut.chunkWindow=true"],
                 classpath=dev_cp)
        run_test("ChunkIndexTest", flags=["-Dnut.compactChunkIndex=" + mode, "-Dnut.chunkWindow=true",
                                          "-Dnut.directPresence=true"], classpath=dev_cp)
        run_test("ChunkIndexTest", flags=["-Dnut.compactChunkIndex=" + mode, "-Dnut.chunkWindow=true",
                                          "-Dnut.directPresence=true", "-Dnut.chunkAliases=true"], classpath=dev_cp)
        run_test("ChunkIndexTest", flags=["-Dnut.compactChunkIndex=" + mode, "-Dnut.chunkWindow=true",
                                          "-Dnut.directPresence=true", "-Dnut.chunkAliases=true",
                                          "-Dnut.aliasPresence=true"], classpath=dev_cp)
    for flags in ([], ["-Dnut.flushTimings=true"]):
        run_test("FlushTest", flags=flags, classpath=dev_cp + os.pathsep + str(next(libs.rglob("jopt-simple-4.5.jar"))))
    run_test("AsyncReadTest", classpath=dev_cp)
    for stream in ("false", "true"):
        run_test("io.github.crucible.nut.SaveListsTest",
                 flags=["-Dnut.packSaveLists=true", "-Dnut.saveTimings=false", "-Dnut.streamSaveLists=" + stream],
                 classpath=dev_cp)
    run_test("cpw.mods.fml.common.registry.RegistryOrderTest",
             *(["bench"] if len(sys.argv) > 3 else []), classpath=dev_cp)
    run_test("cpw.mods.fml.common.registry.RegistryOrderTest", flags=["-Dnut.registryHeads=true"], classpath=dev_cp)
    level_fixture = Path(temp) / "level-fixture"
    level_fixture.mkdir()
    subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-proc:none", "-cp", dev_cp, "-d", level_fixture,
                    root / "nut/tests/fixtures/level/FMLCommonHandler.java"], cwd=temp, check=True)
    for mode in ("true", "false"):
        run_test("net.minecraft.nbt.LevelRegistryTest", classpath=str(level_fixture) + os.pathsep + dev_cp,
                 flags=["-Dnut.readRegistry=" + mode])
        run_test("io.github.crucible.nut.RegistryHandoffTest", classpath=dev_cp,
                 flags=["-Dnut.packItemData=true", "-Dnut.packUnloadItemData=true", "-Dnut.saveTimings=false",
                        "-Dnut.registryLayout=true", "-Dnut.registryHeads=" + mode,
                        "-Dnut.gzipWorkers=2", "-Dnut.splitItemImage=" + mode, "-Dnut.carryRegistry=true"])
        run_test("io.github.crucible.nut.RegistryHandoffTest", classpath=dev_cp,
                 flags=["-Dnut.packItemData=true", "-Dnut.unloadSnapshot=true", "-Dnut.saveTimings=false",
                        "-Dnut.registryLayout=true", "-Dnut.registryHeads=true", "-Dnut.gzipWorkers=2",
                        "-Dnut.splitItemImage=" + mode, "-Dnut.carryRegistry=" + mode,
                        "-Dnut.packSaveLists=true", "-Dnut.packUnloadItemData=" + mode, "-Dnut.packUnloadLists=" + mode])
        run_test("FileQueueTest", flags=["-Dnut.notifyIO=" + mode], classpath=dev_cp)
        run_test("FileQueueTest", flags=["-Dnut.notifyIO=" + mode, "-Dnut.flushTimings=true"], classpath=dev_cp)
    for mode in ("true", "false"):
        run_test("cpw.mods.fml.common.registry.ItemDataTest", flags=["-Dnut.packItemData=true",
                 "-Dnut.packUnloadItemData=" + mode, "-Dnut.saveTimings=false"], classpath=dev_cp)
    for mode in ("true", "false"):
        run_test("cpw.mods.fml.common.registry.ItemDataTest", flags=["-Dnut.packItemData=true",
                 "-Dnut.packUnloadItemData=true", "-Dnut.packSaveLists=true", "-Dnut.packUnloadLists=" + mode,
                 "-Dnut.sharedListBlocks=true", "-Dnut.compactGzipBuffers=" + mode,
                 "-Dnut.saveTimings=false"], classpath=dev_cp)
    for mode in ("true", "false"):
        run_test("io.github.crucible.nut.RegistryHandoffTest", classpath=dev_cp,
                 flags=["-Dnut.packItemData=true", "-Dnut.packUnloadItemData=true", "-Dnut.saveTimings=false",
                        "-Dnut.directRegistryCheck=" + mode, "-Dnut.carryRegistry=" + mode])
    for flags in ([], ["-Dnut.saveGtOnStop=true", "-Dnut.saveTimings=false"],
                  ["-Dnut.mergeWorldConfigs=false", "-Dnut.saveTimings=false"],
                  ["-Dnut.mergeShutdownConfigs=true", "-Dnut.saveTimings=false",
                   "-Dnut.packItemData=true", "-Dnut.packSaveLists=true", "-Dnut.compareEmptyTickets=true"],
                  ["-Dnut.mergeShutdownConfigs=true", "-Dnut.mergeWorldConfigs=false", "-Dnut.saveTimings=false"]):
        with tempfile.TemporaryDirectory(dir=temp) as run:
            output = subprocess.check_output(["java", *flags, "-cp", cp, "BatchTest"], cwd=run, text=True,
                                             encoding="utf-8", errors="replace")
            if flags and "[NutSave]" in output:
                raise RuntimeError("timings were not disabled")
            print(output.strip())
    if len(sys.argv) > 3:
        with tempfile.TemporaryDirectory(dir=temp) as run:
            for name in ("cauldron.yml", "tileentities.yml", "entities.yml"):
                shutil.copyfile(Path(sys.argv[3]) / name, Path(run) / name)
            (Path(run) / "temporary-benchmark-only").touch()
            subprocess.run(["java", "-Xmx512M", "-XX:ActiveProcessorCount=2", "-cp", cp, "YamlBench"],
                           cwd=run, check=True)
