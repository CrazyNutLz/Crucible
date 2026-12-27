package nut.test;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Single-use synthetic lab only. Read the prior 256-world matrix in place in
 * its stopped clone. Never install on a live server or include in a distribution.
 */
public final class CandidateProbe extends JavaPlugin implements Runnable, Listener {
    private static final String PREFIX = "PERSONAL_DIM_";
    private static final int FIRST = 1100, N = 256, NETWORKS = 16, LINES = 8;
    private static final int[] AUX = {1380, 1381};
    private final IndustrialProbe.Site[] sites = new IndustrialProbe.Site[N + AUX.length];
    private final long[] clocks = new long[sites.length];
    private final int[] saves = new int[sites.length];
    private int tick, pass, limit, total, added;
    private boolean done, grids, restartRecommended, embedded, rc3;
    private Path root;
    private IndustrialProbe gt;
    private AeProbe ae;
    private Object server;
    private Method current;

    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static Object get(Object obj, String name) throws Exception {
        return obj.getClass().getMethod(name).invoke(obj);
    }

    private static void need(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what);
    }

    private void log(String row) {
        getLogger().info("NutMatrix " + row + " tick=" + tick);
    }

    private void fail(Throwable t) {
        done = true;
        getLogger().severe("NutMatrix FAILED tick=" + tick + " " + t);
        t.printStackTrace();
    }

    private String marker(String name) throws Exception {
        Path file = root.resolve(name);
        need(file.toRealPath().equals(file) && Files.isRegularFile(file), "missing marker");
        return new String(Files.readAllBytes(file), StandardCharsets.US_ASCII);
    }

    @Override public void onEnable() {
        try {
            root = new File(".").getCanonicalFile().toPath();
            need(root.toString().equals(System.getProperty("nut.lab.root"))
                    && root.getFileName().toString().startsWith("nut-pack-rc")
                    && Bukkit.isPrimaryThread() && Bukkit.getIp().equals("127.0.0.1")
                    && Bukkit.getPort() == 35978 && Bukkit.hasWhitelist() && Bukkit.getOnlinePlayers().isEmpty()
                    && marker(".isolated").equals("256") && marker(".matrix").equals("restart")
                    && System.getProperty("nut.lab.trial") == null && Boolean.getBoolean("nut.lab.spanIndustry")
                    && Integer.getInteger("nut.lab.aePorts", 0) == 4 && !Boolean.getBoolean("nut.lab.aeStandard")
                    && Integer.getInteger("nut.tickReport", 0) == 1200, "not a candidate lab");
            pass = Integer.parseInt(marker(".pass"));
            restartRecommended = Boolean.getBoolean("nut.lab.restartRecommended");
            if (restartRecommended) {
                embedded = Files.exists(root.resolve(".dispatch"));
                boolean rollback = pass == 3 && embedded && marker(".rollback-rc1").equals("be5ea55");
                need((pass == 2 || rollback) && Boolean.getBoolean("nut.sparseChunks")
                        && Boolean.getBoolean("nut.bulkRegionHeaders")
                        && Boolean.getBoolean("nut.lab.detachedWatcher")
                        && !Boolean.getBoolean("nut.legacyWorldUpdates")
                        && !Boolean.getBoolean("nut.enderZooChargeRead"), "wrong restart profile");
                if (embedded) {
                    String dispatch = marker(".dispatch");
                    rc3 = !rollback && dispatch.equals("rc3");
                    need(dispatch.equals(rollback ? "rc1" : rc3 ? "rc3" : "rc2")
                            && (rollback ? System.getProperty("nut.stallWatch") == null
                                      && System.getProperty("nut.singleChunkStep") == null
                                      && System.getProperty("nut.hotSampleSeconds") == null
                                  : Boolean.getBoolean("nut.stallWatch") && Boolean.getBoolean("nut.singleChunkStep")
                                      && Integer.getInteger("nut.hotSampleSeconds", 0) == 10), "dispatch profile");
                    for (String key : new String[]{"registryLayout", "registryHeads", "unloadSnapshot",
                            "chunkWindow", "emptyQueue", "packSaveLists", "sharedListBlocks", "compactGzipBuffers",
                            "rangeChecks", "singleTicketLookup", "fastIntervals", "streamSaveLists", "chunkWords", "smallEntityQueries", "splitItemImage"})
                        need(Boolean.getBoolean("nut." + key) == rc3, "wrong candidate switch " + key);
                    log("dispatchProfile=" + (rollback ? "rc1-be5ea55" : dispatch));
                }
            }
            limit = Integer.getInteger("nut.lab.limit", 0);
            need(pass >= 1 && pass <= 3 && limit >= 7200 && limit <= 72000 && limit % 1200 == 0,
                    "unknown run");
            server = get(Bukkit.getServer(), "getServer");
            current = type("net.minecraft.server.MinecraftServer").getMethod("func_71259_af");
            if (pass != 1) {
                ae = new AeProbe(NETWORKS, LINES, 8192);
                for (World w : Bukkit.getWorlds()) energy(w, true);
            }
            Bukkit.getPluginManager().registerEvents(this, this);
            Bukkit.getScheduler().runTaskTimer(this, this, 1L, 1L);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private int id(int d) { return d < N ? FIRST + d : AUX[d - N]; }

    private World world(int d) {
        World w = Bukkit.getWorld(PREFIX + id(d));
        need(w != null && w.getPlayers().isEmpty(), "missing or occupied " + id(d));
        return w;
    }

    private void load(int d) throws Exception {
        Path folder = root.resolve("World").resolve(PREFIX + id(d));
        need(folder.toRealPath().equals(folder) && Files.isRegularFile(folder.resolve("personalspace_metadata.cfg"))
                && Files.isRegularFile(folder.resolve("forcedchunks.dat")), "not a matrix world");
        if (Bukkit.getWorld(PREFIX + id(d)) == null)
            type("net.minecraftforge.common.DimensionManager").getMethod("initDimension", int.class).invoke(null, id(d));
        World w = world(d);
        need(w.getWorldFolder().toPath().toRealPath().equals(folder), "redirected world");
        if (pass > 1) energy(w, true);
    }

    private void energy(World w, boolean loading) throws Exception {
        String row = ae.checkpoint(w, loading);
        if (row != null) getLogger().info(row);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void loaded(ChunkLoadEvent e) {
        if (ae == null || grids || pass == 1 || e.getChunk().getX() != 0 || e.getChunk().getZ() != 0) return;
        try {
            energy(e.getWorld(), true);
        } catch (Throwable t) {
            fail(t);
        }
    }

    @EventHandler public void saved(WorldSaveEvent e) {
        try {
            String name = e.getWorld().getName();
            for (int i = 0; i < sites.length; ++i) if (name.equals(PREFIX + id(i))) {
                ++saves[i];
                if (grids && i < NETWORKS) energy(e.getWorld(), false);
                break;
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    // matrix_storage.outputs() partitions the 256-world Pilot fixture this way.
    private int before(int d) {
        if (d >= N) return 16;
        int start = d < 32 ? 56 : d < 64 ? 24 : d < 128 ? 16 : 8;
        return Math.min(64, start + (pass - 1) * 8);
    }

    private boolean produce(int d) {
        return d < N && before(d) < 64;
    }

    private void ports(int round, boolean finish) throws Exception {
        boolean build = round == 0 && pass == 1;
        log(gt.wireless(4, build, round, finish));
        log(ae.check(build, round, finish));
    }

    // Outside the performance windows. Inspect only the projection, never raw()
    // or a query that would populate the fallback cache.
    private void windows() throws Exception {
        Field projection = type("thermos.wrapper.ChunkBlockHashMap").getDeclaredField("window");
        projection.setAccessible(true);
        int active = 0, medium = 0, large = 0;
        for (int d = 0; d < sites.length; d++) {
            Object provider = get(get(world(d), "getHandle"), "func_72863_F");
            Object map = provider.getClass().getField("loadedChunkHashMap_KC").get(provider);
            Object view = projection.get(get(map, "rawThermos"));
            if (view != null) {
                Field owner = view.getClass().getDeclaredField("owner");
                owner.setAccessible(true);
                if (owner.get(view) == Thread.currentThread()) ++active;
                Field cells = view.getClass().getDeclaredField("chunks");
                cells.setAccessible(true);
                int length = ((Object[]) cells.get(view)).length;
                need(length == 256 || length == 1024 || length == 4096, "unexpected chunk window");
                if (length == 1024) ++medium;
                if (length == 4096) ++large;
            }
        }
        log("windows=" + active + " private=" + sites.length
                + " medium=" + medium + " large=" + large);
    }

    private void audit(boolean finish, boolean dense) throws Exception {
        if (rc3 && (tick == 390 || tick == 700 || tick == limit - 100)) windows();
        Field cb = type("net.minecraft.world.World").getDeclaredField("activeChunkSet_CB");
        cb.setAccessible(true);
        Class<?> map = type("com.google.common.collect.Multimap");
        String table = pass == 1 || restartRecommended ? "ActiveChunkMap" : "TLongShortHashMap";
        int forced = 0, made = 0, low = Integer.MAX_VALUE, high = 0;
        for (int d = 0; d < sites.length; ++d) {
            World w = world(d);
            Object handle = get(w, "getHandle"), active = cb.get(handle);
            need(active.getClass().getSimpleName().equals(table), "wrong table " + d);
            int count = (Integer) get(active, "size"), capacity = (Integer) get(active, "capacity");
            Object tickets = get(handle, "getPersistentChunks");
            int n = ((Collection<?>) map.getMethod("keySet").invoke(tickets)).size();
            need(n == (dense && d == 0 ? 324 : 9) && n == count && (Integer) map.getMethod("size").invoke(tickets) == n
                    && (count > capacity / 16) == (dense && d == 0), "ticket or active mismatch " + d + " " + n + "/" + count);
            forced += n;
            need(w.getFullTime() - clocks[d] == tick, "dimension time drift " + id(d));
            made += sites[d].audit(finish);
            low = Math.min(low, saves[d]);
            high = Math.max(high, saves[d]);
        }
        need(!finish || made == total + added, "total output mismatch " + made);
        need(low >= tick / 400 - 1, "missing save events " + low + "/" + tick);
        log("audit table=" + table + " forced=" + forced + " items=" + made + " initial=" + total
                + " input=" + added + " minSaves=" + low + " maxSaves=" + high);
    }

    // CraftWorld.save() calls WorldServer directly. It does not issue the
    // server-wide Bukkit WorldSaveEvent. Sample the same scheduler phase as
    // the isolated local backup without forcing a save or changing any grid.
    private void localBackupWindow() throws Exception {
        if (pass == 1 || tick < 6650 || tick > 7900) return;
        for (int d = 0; d < NETWORKS; ++d) {
            String row = ae.checkpoint(world(d), false);
            need(row != null, "missing scheduler sample");
            getLogger().info(row.replace("NutProbe aeStored ", "NutProbe aeScheduler "));
        }
    }

    private void step() throws Exception {
        if (tick == 20) {
            gt = new IndustrialProbe(NETWORKS, LINES);
            log("ready pass=" + pass + " worlds=" + Bukkit.getWorlds().size());
        }
        if (tick >= 20 && tick < 85)
            for (int d = (tick - 20) * 4; d < Math.min(sites.length, (tick - 19) * 4); ++d) load(d);

        // Wait for the persisted anchors. Do not force a missing ticket with a player or a test call.
        if (tick >= 300 && tick < 365) {
            for (int d = (tick - 300) * 4; d < Math.min(sites.length, (tick - 299) * 4); ++d) {
                World w = world(d);
                need(w.isChunkLoaded(0, 0), "anchor did not reload " + id(d));
                sites[d] = gt.new Site(w);
                sites[d].resume(before(d));
                clocks[d] = w.getFullTime() - tick;
                log("clock dim=" + id(d) + " day=" + w.getFullTime()
                        + " total=" + get(get(w, "getHandle"), "func_82737_E"));
                total += before(d) * LINES;
            }
        }
        if (tick == 390) {
            audit(true, false);
            if (pass == 1) ae = new AeProbe(NETWORKS, LINES, 8192);
            else for (int d = 0; d < NETWORKS; ++d) energy(world(d), true);
            ports(0, false);
        }
        if (tick == 402) {
            if (pass == 1) ae.supply();
            grids = true;
        }
        if (tick == 460 || tick == 650) {
            for (int d = 0; d < N; ++d) if (produce(d)) {
                sites[d].supply(tick == 650);
                if (tick == 460) added += LINES * 8;
            }
        }
        // Exercise hot -> dense -> cold using the already generated matrix region.
        int index = tick - (tick < 1130 ? 419 : 1139);
        if (index >= 1 && index <= 35) sites[0].anchorAt(3 * (index / 6), 3 * (index % 6), tick < 1130);
        if (embedded && tick == 766) {
            need(restartRecommended && !done && grids && Bukkit.isPrimaryThread(), "dispatch guard");
            log(new EmbeddedProbe(Bukkit.getServer().getClass().getClassLoader()).exercise(pass == 2));
        }
        localBackupWindow();
        if (tick >= 700 && tick % 400 == 300) {
            int round = (tick - 300) / 400;
            audit(tick >= 1900, tick < 1130);
            // The dynamo uses its own timer (starts at 390). The receiving
            // hatches draw at server tick END every 2000 ticks. Two draws
            // occur at 4000 and 6000, after the first deposit around 2390.
            ports(round, tick >= 6300);
            if (tick == 6700) log("settled");
            if (tick == limit - 100) {
                log("COMPLETE pass=" + pass + " worlds=" + Bukkit.getWorlds().size());
                done = true;
            }
        }
    }

    @Override public void onDisable() {
        if (!restartRecommended || !done || !grids || tick != limit - 100) return;
        try {
            // stopServer disables plugins immediately before saving. Only
            // observe grids in place. Never reload an absent world or chunk.
            need(Bukkit.isPrimaryThread() && Bukkit.getOnlinePlayers().isEmpty(), "shutdown guard");
            for (int d = 0; d < NETWORKS; ++d) {
                World w = world(d);
                need(w.isChunkLoaded(0, 0), "missing shutdown grid");
                String row = ae.checkpoint(w, false);
                need(row != null, "missing shutdown charge");
                getLogger().info(row.replace("NutProbe aeStored ", "NutProbe aeStopping "));
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    @Override public void run() {
        if (done) return;
        try {
            int next = (Integer) current.invoke(server);
            need(Bukkit.isPrimaryThread() && Bukkit.getOnlinePlayers().isEmpty()
                    && (tick == 0 ? next <= 20 : next == tick + 1), "unexpected tick " + next);
            tick = next;
            step();
        } catch (Throwable t) {
            fail(t);
        }
    }
}
