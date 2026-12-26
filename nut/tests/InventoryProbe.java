package nut.test;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Lab only. Seeds a fresh synthetic world and checks later boots without reseeding. */
public final class InventoryProbe extends JavaPlugin implements Listener, Runnable {
    private final Set<String> names = new HashSet<>();
    private final StringBuilder checkpoint = new StringBuilder();
    private final Set<World> unloading = new HashSet<>();
    private int count;
    private int rounds;
    private boolean ready;
    private final int worlds = Integer.getInteger("nut.lab.dimensions", 0);
    private final boolean compact = Boolean.getBoolean("nut.lab.compact");
    private final int machines = Integer.getInteger("nut.lab.machines", 0);
    private final int expectedRounds = Integer.getInteger("nut.lab.rounds", 0);
    private final boolean unique = Boolean.getBoolean("nut.lab.unique");
    private MachineProbe gt;
    private final int industrialLines = Integer.getInteger("nut.lab.industrialLines", 0);
    private IndustrialProbe industry;
    private MoveProbe moves;
    private final int aeLines = Integer.getInteger("nut.lab.aeLines", 0);
    private AeProbe ae;
    private UnloadProbe unloadProbe;
    private CycleProbe cycle;
    private boolean second;
    private long unloadStart;

    // For ordinary saves only. Observe the global queue from the server
    // scheduler. Do not flush, open files or add tasks to the file writer.
    // The next sample can miss a short idle gap between unrelated writes.
    private final class WriterWatch implements Runnable {
        private final Object io;
        private final java.lang.reflect.Method pending;
        private int round, checks;
        private long lastEvent;

        WriterWatch() throws Exception {
            Class<?> type = Class.forName("net.minecraft.world.storage.ThreadedFileIOBase", true,
                    Bukkit.getServer().getClass().getClassLoader());
            io = type.getField("field_75741_a").get(null);
            pending = type.getMethod("nutHasPendingWrites");
        }

        void event(int current) {
            if (round != 0 && current != round) end("nextSave");
            // The very last round has a separately timed explicit drain.
            if (current == expectedRounds) return;
            round = current;
            lastEvent = System.nanoTime();
        }

        @Override public void run() {
            if (round == 0) return;
            try {
                ++checks;
                if (!((Boolean) pending.invoke(io))) end("idle");
            } catch (Exception e) {
                round = 0;
                getLogger().severe("NutProbe FAILED checking file writer " + e);
            }
        }

        private void end(String status) {
            getLogger().info("NutProbe writer round=" + round + " status=" + status
                    + " checks=" + checks + " ms=" + (System.nanoTime() - lastEvent) / 1e6);
            round = checks = 0;
        }
    }

    private WriterWatch watch;

    @Override public void onEnable() {
        try {
            File root = new File(".").getCanonicalFile();
            if (!root.getName().startsWith("nut-pack-") || !new File(root, ".isolated").isFile()
                    || !root.getPath().equals(System.getProperty("nut.lab.root"))
                    || !Bukkit.getIp().equals("127.0.0.1") || Bukkit.getPort() != 35978)
                throw new IllegalStateException("InventoryProbe requires an isolated pack_lab.py world");
            if (aeLines > 0 && !Boolean.getBoolean("nut.lab.buildAe")) {
                ae = new AeProbe(worlds, aeLines, Integer.getInteger("nut.lab.aeItems", 0));
                observeLoadedCells();
            }
        } catch (Exception e) {
            getLogger().severe("NutProbe FAILED starting isolated fixture " + e);
            throw new IllegalStateException(e);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        if (Boolean.getBoolean("nut.lab.watchMoves")) {
            moves = new MoveProbe(worlds, industrialLines);
            Bukkit.getPluginManager().registerEvents(moves, this);
        }
        int delay = Integer.getInteger("nut.lab.stallMs", 0);
        String scenario = System.getProperty("nut.lab.unloadScenario");
        if (delay > 0 || "overlap".equals(scenario) || "read".equals(scenario)
                || "listenerRead".equals(scenario) || "saveRead".equals(scenario) || "savefail".equals(scenario))
            unloadProbe = new UnloadProbe(this, delay);
        Bukkit.getScheduler().runTaskLater(this, this, 20L);
    }

    // Another plugin can load the grid after our onEnable and before our
    // delayed task. Capture the first live charge before any world ticks.
    // Keep the exact equality check against each stopped chunk in ae_check.
    @EventHandler(priority = EventPriority.LOWEST)
    public void firstGridLoad(org.bukkit.event.world.ChunkLoadEvent event) {
        if (ae == null || ready || Boolean.getBoolean("nut.lab.buildAe")
                || event.getChunk().getX() != 0 || event.getChunk().getZ() != 0) return;
        try {
            String row = ae.checkpoint(event.getWorld(), true);
            if (row != null) {
                getLogger().info(row);
                getLogger().info("NutProbe firstGridLoad event observed");
            }
        } catch (Exception problem) {
            getLogger().severe("NutProbe FAILED on first grid load " + problem);
            throw new IllegalStateException(problem);
        }
    }

    private void observeLoadedCells() throws Exception {
        for (World w : Bukkit.getWorlds()) {
            String row = ae.checkpoint(w, true);
            if (row != null) getLogger().info(row);
        }
    }

    private void inventory(World world, int number, boolean seed) {
        Block marker = world.getBlockAt(4, 90, 4);
        if (seed) {
            if (marker.getType() != Material.AIR) throw new IllegalStateException("Unexpected lab block " + marker);
            marker.setType(Material.CHEST);
        }
        if (marker.getType() != Material.CHEST) throw new IllegalStateException("Missing marker " + world.getName());
        Inventory slots = ((Chest) marker.getState()).getBlockInventory();
        int amount = number % 61 + 1;
        if (seed) slots.setItem(7, new ItemStack(Material.DIAMOND, amount));
        ItemStack item = slots.getItem(7);
        if (item == null || item.getType() != Material.DIAMOND || item.getAmount() != amount)
            throw new IllegalStateException("Marker mismatch " + world.getName());
        if (unique) {
            int high = number / 61 + 1;
            if (seed) slots.setItem(8, new ItemStack(Material.EMERALD, high));
            ItemStack extra = slots.getItem(8);
            if (extra == null || extra.getType() != Material.EMERALD || extra.getAmount() != high)
                throw new IllegalStateException("World mismatch " + world.getName());
        }
        for (int i = 0; i < slots.getSize(); i++) {
            if (i != 7 && !(i == 8 && unique) && slots.getItem(i) != null) throw new IllegalStateException("Extra item " + i);
        }
    }

    private void check(boolean seed) throws Exception {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread world access");
        inventory(Bukkit.getWorlds().get(0), 0, seed);
        for (int i = 0; i < worlds; i++) {
            String name = "PERSONAL_DIM_" + (1100 + i);
            World w = Bukkit.getWorld(name);
            if (w == null && !ready) {
                Class.forName("net.minecraftforge.common.DimensionManager")
                        .getMethod("initDimension", int.class).invoke(null, 1100 + i);
                w = Bukkit.getWorld(name);
            }
            if (w == null) throw new IllegalStateException("Missing test world " + name);
            if (!ready && !compact) w.setKeepSpawnInMemory(true);
            inventory(w, i + 1, seed);
        }
    }

    private World rejecting;

    // After the timed window, use a brand new scratch file in one isolated
    // world's region directory. Never replace a live .mca or a cache entry.
    private void checkFailedRegion() throws Exception {
        World world = Bukkit.getWorld("PERSONAL_DIM_1100");
        Path root = new File(System.getProperty("nut.lab.root")).toPath().toRealPath();
        Path region = root.resolve("World/PERSONAL_DIM_1100/region");
        if (!Boolean.getBoolean("nut.stageRegionWrites") || !root.getFileName().toString().startsWith("nut-pack-")
                || !Files.isRegularFile(root.resolve(".isolated")) || !region.toRealPath().equals(region)
                || !world.getWorldFolder().toPath().toRealPath().equals(region.getParent()))
            throw new IllegalStateException("unexpected staged write test path");
        ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
        Class<?> type = Class.forName("net.minecraft.world.chunk.storage.RegionFile", true, loader);
        Field data = null;
        Method output = null;
        for (Field f : type.getDeclaredFields()) {
            if (f.getType() == RandomAccessFile.class) data = f;
        }
        for (Method m : type.getDeclaredMethods()) {
            if (m.getReturnType() == DataOutputStream.class
                    && java.util.Arrays.equals(m.getParameterTypes(), new Class<?>[]{int.class, int.class}))
                output = m;
        }
        if (data == null || output == null) throw new IllegalStateException("missing region writer");
        data.setAccessible(true);
        Path path = Files.createTempFile(region, "nut-stage-fault-", ".tmp");
        try {
            Object writer = type.getConstructor(File.class).newInstance(path.toFile());
            ((RandomAccessFile) data.get(writer)).close();
            try (RandomAccessFile fault = new RandomAccessFile(path.toFile(), "rw") {
                @Override public void write(byte[] b, int off, int count) throws IOException {
                    if (getFilePointer() == 8197 && count > 32) {
                        super.write(b, off, 32);
                        throw new IOException("lab partial data");
                    }
                    super.write(b, off, count);
                }
            }) {
                data.set(writer, fault);
                boolean caught = false;
                try (DataOutputStream out = (DataOutputStream) output.invoke(writer, 0, 0)) {
                    byte[] bytes = new byte[1888];
                    new java.util.Random(23).nextBytes(bytes);
                    out.write(bytes);
                } catch (IOException expected) {
                    if (!(expected.getCause() instanceof IOException)
                            || !"lab partial data".equals(expected.getCause().getMessage())) throw expected;
                    caught = true;
                }
                if (!caught || fault.length() != 8229) throw new IllegalStateException("wrong fault position");
                fault.seek(0);
                if (fault.readInt() != 0) throw new IllegalStateException("published incomplete scratch data");
            }
        } finally {
            Files.delete(path);
        }
        rejecting = world;
        try {
            if (Bukkit.unloadWorld(world, true) || Bukkit.getWorld(world.getName()) != world)
                throw new IllegalStateException("detached world after staged write failure");
        } finally {
            rejecting = null;
        }
        Method mayDetach = Class.forName("io.github.crucible.nut.RegionCommit", true, loader)
                .getMethod("mayDetach", File.class);
        if (!Boolean.TRUE.equals(mayDetach.invoke(null, Bukkit.getWorlds().get(0).getWorldFolder()))
                || !Boolean.FALSE.equals(mayDetach.invoke(null, world.getWorldFolder())))
            throw new IllegalStateException("failure attached to wrong directory");
        check(false);
        getLogger().info("NutProbe rejectedStage retained=true other=true" + regionStats());
    }

    @EventHandler public void keepMarker(ChunkUnloadEvent event) {
        if (cycle != null && cycle.releasing(event.getWorld())) return;
        // Avoid loading a 25 x 25 spawn square in each of hundreds of test dimensions.
        if (compact && event.getChunk().getX() == 0 && event.getChunk().getZ() == 0
                && event.getWorld().getName().startsWith("PERSONAL_DIM_")) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void unload(WorldUnloadEvent event) {
        if (rejecting == event.getWorld()) return;
        if (unloadProbe != null && (unloadProbe.lockTest || unloadProbe.pendingListenerRead(event.getWorld()))) return;
        unloadStart = System.nanoTime();
        unloading.add(event.getWorld());
    }

    // Sample the isolated JVM after the last measured tick and flush. These
    // are lifetime CPU counters of live threads, not elapsed times or TPS.
    private void sampleThreads() {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!bean.isThreadCpuTimeSupported() || !bean.isThreadCpuTimeEnabled()) return;
        for (ThreadInfo thread : bean.getThreadInfo(bean.getAllThreadIds(), 0)) {
            if (thread == null) continue;
            String name = thread.getThreadName();
            if (!name.equals("File IO Thread") && !name.equals("Server thread") && !name.startsWith("Nut-Gzip-"))
                continue;
            long time = bean.getThreadCpuTime(thread.getThreadId());
            if (time >= 0) getLogger().info("NutProbe cpu thread=" + name.replace(' ', '_') + " ms=" + time / 1e6);
        }
    }

    // The pool can retire all its workers between two normal autosaves.
    // Include completed futures even when a thread no longer exists, or
    // its reported CPU time is shorter than one Windows timer quantum.
    static String regionStats() throws Exception {
        if (!Boolean.getBoolean("nut.regionTimings")) return "";
        return " " + Class.forName("io.github.crucible.nut.RegionHeader", true,
                Bukkit.getServer().getClass().getClassLoader()).getMethod("stats").invoke(null);
    }

    private void compressionCounters(String point) throws Exception {
        String regions = regionStats();
        if (!regions.isEmpty()) getLogger().info("NutProbe regions point=" + point + regions);
        Object stats = Class.forName("io.github.crucible.nut.ParallelGzip", true,
                Bukkit.getServer().getClass().getClassLoader()).getMethod("stats").invoke(null);
        getLogger().info("NutProbe compression point=" + point + " " + stats);
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean) {
            com.sun.management.ThreadMXBean mem = (com.sun.management.ThreadMXBean) bean;
            if (mem.isThreadAllocatedMemorySupported() && mem.isThreadAllocatedMemoryEnabled()) {
                for (ThreadInfo thread : bean.getThreadInfo(bean.getAllThreadIds(), 0)) {
                    if (thread == null) continue;
                    String name = thread.getThreadName();
                    if (!name.equals("File IO Thread") && !name.equals("Server thread")) continue;
                    long id = thread.getThreadId();
                    getLogger().info("NutProbe resources point=" + point + " thread=" + name.replace(' ', '_')
                            + " tid=" + id + " bytes=" + mem.getThreadAllocatedBytes(id)
                            + " cpuNs=" + bean.getThreadCpuTime(id));
                }
            }
        }
        long collections = 0, millis = 0;
        for (java.lang.management.GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            collections += Math.max(0, gc.getCollectionCount());
            millis += Math.max(0, gc.getCollectionTime());
        }
        getLogger().info("NutProbe gc point=" + point + " collections=" + collections + " millis=" + millis);
    }

    // Controlled reproduction of the synchronous flush used by CraftServer
    // during dimension unload. Never applied to an ordinary benchmark.
    private void flushProbe(boolean finalDrain) throws Exception {
        World level = Bukkit.getWorlds().get(0);
        Object handle = level.getClass().getMethod("getHandle").invoke(level);
        Thread writer = null;
        int priority = 0;
        boolean boost = Boolean.getBoolean("nut.lab.priority");
        if (Boolean.getBoolean("nut.lab.alternate") && (rounds & 1) == 0) boost = !boost;
        boolean pulse = Boolean.getBoolean("nut.lab.pulse");
        if (pulse || !finalDrain && boost) {
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                if (thread.getName().equals("File IO Thread")) {
                    writer = thread;
                    priority = thread.getPriority();
                    if (!pulse) {
                        thread.setPriority(Thread.NORM_PRIORITY);
                        getLogger().info("NutProbe temporary writer priority=" + thread.getPriority());
                    }
                    break;
                }
            }
            if (writer == null) throw new IllegalStateException("File writer missing");
        }
        CountDownLatch finished = new CountDownLatch(1);
        Thread sampler = null;
        try {
            if (pulse) sampler = sampleWriter(writer, priority, finished);
            long start = System.nanoTime();
            getLogger().info(finalDrain ? "NutProbe drainStart" : "NutProbe flushStart");
            handle.getClass().getMethod("func_73041_k").invoke(handle);
            getLogger().info((finalDrain ? "NutProbe drainMs=" : "NutProbe flushMs=") + (System.nanoTime() - start) / 1e6
                    + " boost=" + (writer != null && !pulse));
        } finally {
            finished.countDown();
            if (sampler != null) sampler.join();
            if (writer != null) writer.setPriority(priority);
        }
    }

    // Measure completions without opening live files. This diagnostic thread
    // only reads the core's atomic counters, never a world or mod object.
    private Thread sampleWriter(Thread writer, int original, CountDownLatch finished) throws Exception {
        java.lang.reflect.Method method = Class.forName("io.github.crucible.nut.ParallelGzip", true,
                Bukkit.getServer().getClass().getClassLoader()).getMethod("stats");
        Thread sampler = new Thread(() -> {
            try {
                boolean high = false;
                do {
                    String stats = (String) method.invoke(null);
                    String files = stats.split("gzipFilesTotal=")[1].split(" ")[0];
                    System.out.println("NutProbe pulse priority=" + writer.getPriority() + " gzipFiles=" + files);
                    if (finished.await(1, TimeUnit.SECONDS)) return;
                    high = !high;
                    writer.setPriority(high ? Thread.NORM_PRIORITY : original);
                } while (finished.getCount() != 0);
            } catch (Exception e) {
                System.err.println("NutProbe FAILED priority sampler " + e);
            }
        }, "Nut-Lab-Writer-Samples");
        sampler.setDaemon(true);
        sampler.start();
        return sampler;
    }

    @EventHandler public void save(WorldSaveEvent event) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread event");
        if (rejecting == event.getWorld()) getLogger().severe("NutProbe FAILED save event after staged fault");
        if (unloadProbe != null && unloadProbe.lockTest && event.getWorld().getName().equals("DIM1"))
            getLogger().severe("NutProbe FAILED save event after rejected lock check");
        if (unloading.remove(event.getWorld())) {
            if (unloadProbe != null && !unloadProbe.saved(event.getWorld())) return;
            getLogger().info("NutProbe unloadSave=" + event.getWorld().getName()
                    + " waitMs=" + (System.nanoTime() - unloadStart) / 1e6 + " day=" + event.getWorld().getFullTime());
            return;
        }
        // The script may still be waiting for the very last asynchronous
        // writes when the next autosave starts. That extra window can extend
        // beyond vanilla's 1200-tick playerless sleep. It is not a test batch.
        if (!ready || rounds >= expectedRounds) return;
        if (!event.getWorld().isAutoSave())
            getLogger().info("NutProbe noAutoSave round=" + (rounds + 1) + " world=" + event.getWorld().getName());
        if (watch != null) watch.event(rounds + 1);
        names.add(event.getWorld().getName());
        if (rounds + 1 == expectedRounds && (event.getWorld().getName().equals("World")
                || event.getWorld().getName().startsWith("PERSONAL_DIM_"))) {
            checkpoint.append(" ").append(event.getWorld().getName()).append("=").append(event.getWorld().getFullTime());
            if (ae != null) {
                try {
                    String row = ae.checkpoint(event.getWorld(), false);
                    if (row != null) getLogger().info(row);
                } catch (Exception e) {
                    getLogger().severe("NutProbe FAILED checking ME save " + e);
                    e.printStackTrace();
                }
            }
        }
        if (++count == 1) Bukkit.getScheduler().runTask(this, this);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        int cycles = Integer.getInteger("nut.lab.cycleWorlds", 0);
        if (sender == Bukkit.getConsoleSender() && cmd.getName().equals("nutcycle") && cycles > 0
                && rounds == expectedRounds && cycle == null) {
            try {
                cycle = new CycleProbe(this, cycles, machines);
                cycle.begin();
            } catch (Exception e) {
                getLogger().severe("NutProbe FAILED begin cycle " + e);
            }
            return true;
        }
        if (sender != Bukkit.getConsoleSender() || !cmd.getName().equals("nutnext")
                || !Boolean.getBoolean("nut.lab.inflight") || gt == null || second || rounds != expectedRounds) return false;
        try {
            second = true;
            gt.startSecond(false);
            Bukkit.getScheduler().runTaskLater(this, () -> {
                try {
                    gt.startSecond(true);
                    getLogger().info("NutProbe processing=" + (worlds * machines));
                } catch (Exception e) {
                    getLogger().severe("NutProbe FAILED processing " + e);
                }
            }, 10L);
        } catch (Exception e) {
            getLogger().severe("NutProbe FAILED staging " + e);
        }
        return true;
    }

    @Override public void run() {
        try {
            boolean seed = !ready && Boolean.getBoolean("nut.lab.seed");
            // Ticketed lines are built one task after the anchors. On a fresh
            // boot, verify the existing marker chests on that second visit.
            check(seed && industry == null);
            if (industrialLines > 0 && (!ready || names.contains(Bukkit.getWorlds().get(0).getName()))) {
                int round = ready ? rounds + 1 : 0;
                boolean build = !ready && Boolean.getBoolean("nut.lab.buildIndustry");
                boolean tickets = Boolean.getBoolean("nut.lab.ticketIndustry");
                if (industry == null) {
                    industry = new IndustrialProbe(worlds, industrialLines);
                    if (tickets) {
                        industry.stageAnchors(build);
                        Bukkit.getScheduler().runTaskLater(this, this, 20L);
                        return;
                    }
                }
                if (tickets) getLogger().info("NutProbe " + industry.verifyAdmission(round));
                getLogger().info("NutProbe " + industry.check(build, round, round == expectedRounds, moves));
                if (moves != null) getLogger().info(moves.report(round));
                int links = Integer.getInteger("nut.lab.wirelessLinks", 0);
                if (links > 0) getLogger().info("NutProbe " + industry.wireless(links, build, round, round == expectedRounds));
                if (build) {
                    // GT rejects external fluid fills for the first five ticks.
                    Runnable feed = () -> {
                        try {
                            if (rounds >= expectedRounds) return;
                            int amount = industry.fill();
                            if (amount > 0) getLogger().info("NutProbe steam supplied amount=" + amount);
                        } catch (Exception e) {
                            getLogger().severe("NutProbe FAILED supplying steam " + e);
                            e.printStackTrace();
                        }
                    };
                    boolean fork = Boolean.getBoolean("nut.lab.forkIndustry");
                    if (!fork && Integer.getInteger("nut.lab.industrialBatch", 4) == 4)
                        Bukkit.getScheduler().runTaskLater(this, feed, 12L);
                    else Bukkit.getScheduler().runTaskTimer(this, feed, 12L, fork ? 150L : 600L);
                }
            }
            if (aeLines > 0 && (!ready || names.contains(Bukkit.getWorlds().get(0).getName()))) {
                if (ae == null) ae = new AeProbe(worlds, aeLines, Integer.getInteger("nut.lab.aeItems", 0));
                int round = ready ? rounds + 1 : 0;
                boolean build = !ready && Boolean.getBoolean("nut.lab.buildAe");
                if (!ready && !build) observeLoadedCells();
                getLogger().info("NutProbe " + ae.check(build, round, round == expectedRounds));
                if (build) Bukkit.getScheduler().runTaskLater(this, () -> {
                    try {
                        ae.supply();
                        getLogger().info("NutProbe ae supplied=" + worlds * aeLines);
                    } catch (Exception e) {
                        getLogger().severe("NutProbe FAILED supplying ME cells " + e);
                        e.printStackTrace();
                    }
                }, 12L);
            }
            if (machines > 0 && (!ready || names.contains(Bukkit.getWorlds().get(0).getName()))) {
                if (gt == null) gt = new MachineProbe(machines, worlds);
                boolean sustain = Boolean.getBoolean("nut.lab.sustain");
                boolean init = seed || (!ready && sustain);
                boolean finished = !ready ? !init && !Boolean.getBoolean("nut.lab.resume") : sustain || rounds + 1 >= expectedRounds;
                getLogger().info("NutProbe " + gt.check(init, finished, ready ? rounds + 1 : 0));
            }
            if (!ready) {
                if (Boolean.getBoolean("nut.lab.packetProbe")) {
                    Bukkit.getScheduler().runTaskLater(this, new PacketProbe(this), 10L);
                }
                if (Boolean.getBoolean("nut.lab.cpuReport")) compressionCounters("ready");
                if (Boolean.getBoolean("nut.lab.watchIO")) {
                    watch = new WriterWatch();
                    Bukkit.getScheduler().runTaskTimer(this, watch, 1L, 1L);
                }
                ready = true;
                getLogger().info("NutProbe ready seed=" + seed + " inventories=" + (worlds + 1));
            } else {
                // Individual unloads also issue a save event. Only a bulk round includes the overworld.
                if (names.contains(Bukkit.getWorlds().get(0).getName())) {
                    if (checkpoint.length() > 0) {
                        getLogger().info("NutProbe checkpoint ms=" + System.currentTimeMillis() + checkpoint);
                        // The final sample has already ended. Only signal Python
                        // when the original writer is done rotating level.dat.
                        flushProbe(true);
                        if (Boolean.getBoolean("nut.lab.cpuReport")) {
                            compressionCounters("drained");
                            sampleThreads();
                            if (Boolean.getBoolean("nut.lab.stageFailure")) checkFailedRegion();
                        }
                    }
                    getLogger().info("NutProbe round=" + (++rounds) + " events=" + count + " unique=" + names.size());
                    if (rounds == 1 && unloadProbe != null) unloadProbe.arm();
                    if (rounds < expectedRounds && (rounds == 1 && Boolean.getBoolean("nut.lab.flush")
                            || Boolean.getBoolean("nut.lab.alternate"))) flushProbe(false);
                } else {
                    getLogger().info("NutProbe unload events=" + count + " unique=" + names.size());
                }
                count = 0;
                names.clear();
                checkpoint.setLength(0);
            }
        } catch (Throwable t) {
            getLogger().severe("NutProbe FAILED " + t);
            t.printStackTrace();
        }
    }
}
