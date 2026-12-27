package nut.test;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable, no-player lab. Never include this plugin in a distribution. */
public final class Industry15Probe extends JavaPlugin implements Runnable, Listener {
    private static final String PREFIX = "PERSONAL_DIM_";
    private static final int FIRST = 1100, N = 256, NETWORKS = 16, LINES = 8;
    private final IndustrialProbe.Site[] sites = new IndustrialProbe.Site[N];
    private static final int ACTIVE = 168, BATCH = 32;
    private int tick, pass, made, lines, mid, entered;
    private boolean grids, done;
    private final int[] saves = new int[N];
    private final int[] progress = new int[ACTIVE];
    private Path root;
    private AeProbe ae;
    private Object server;
    private Method current;
    private IndustrialProbe regular, dense;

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
                    && root.getFileName().toString().startsWith("nut-pack-h")
                    && Bukkit.isPrimaryThread() && Bukkit.getIp().equals("127.0.0.1")
                    && Bukkit.getPort() == 35978 && Bukkit.hasWhitelist() && Bukkit.getOnlinePlayers().isEmpty()
                    && marker(".isolated").equals("256") && marker(".matrix").equals("restart")
                    && System.getProperty("nut.lab.trial") == null && Boolean.getBoolean("nut.lab.spanIndustry")
                    && Integer.getInteger("nut.lab.aePorts", 0) == 4 && !Boolean.getBoolean("nut.lab.aeStandard")
                    && Integer.getInteger("nut.tickReport", 0) == 400, "not a candidate lab");
            pass = Integer.parseInt(marker(".industry15"));
            need((pass == 1 || pass == 2) && Boolean.getBoolean("nut.lab.denseIndustry")
                    && Integer.getInteger("nut.lab.industrialBatch", 0) == 8, "invalid fixture");
            server = get(Bukkit.getServer(), "getServer");
            current = type("net.minecraft.server.MinecraftServer").getMethod("func_71259_af");
            if (pass != 1) {
                ae = new AeProbe(NETWORKS, LINES, 131072);
                for (World w : Bukkit.getWorlds()) energy(w, true);
            }
            Bukkit.getPluginManager().registerEvents(this, this);
            Bukkit.getScheduler().runTaskTimer(this, this, 1L, 1L);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private int id(int d) { return FIRST + d; }
    private int width(int d) { return d < 8 ? 360 : 90; }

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

    private void step() throws Exception {
        if (tick == 20) {
            regular = new IndustrialProbe(1, 90);
            dense = new IndustrialProbe(1, 360);
            log("ready pass=" + pass);
        }
        if (tick >= 24 && tick < 88)
            for (int j = 0; j < 4; j++) {
                int d = (tick - 24) * 4 + j;
                load(d);
                sites[d] = (d < 8 ? dense : regular).new Site(world(d));
            }
        if (tick == 100 && pass == 2) {
            log(ae.check(false, 0, false));
            grids = true;
        }
        if (pass == 1 && tick >= 116 && tick < 372) sites[tick - 116].anchorAt(0, 0, true);
        int i = tick - 540;
        if (i >= 0 && i < ACTIVE) {
            IndustrialProbe.Site s = sites[i];
            lines += width(i);
            if (pass == 1) {
                s.install();
                s.blastProgress(true);
            } else {
                s.resume(BATCH);
                progress[i] = s.blastProgress(false);
            }
        }
        if (tick == 750 && pass == 1) {
            ae = new AeProbe(NETWORKS, LINES, 131072);
            log(ae.check(true, 0, false));
        }
        if (tick == 810 && pass == 1) {
            ae.supply();
            grids = true;
        }
        // Deliver measured steam through fill(), with the same closed budget on each JVM.
        int elapsed = tick - 900;
        if (pass == 1 && elapsed >= 0 && elapsed < 4800 && elapsed % 256 < ACTIVE) {
            int d = elapsed % 256;
            if (elapsed < 256) {
                sites[d].audit(false);
                sites[d].runBatch(BATCH);
            } else sites[d].topUpSteam();
        }
        if (pass == 1 && tick >= 2220 && tick < 2220 + ACTIVE) {
            int d = tick - 2220;
            int n = sites[d].audit(false);
            need(n > 0 && n < BATCH * width(d), "not producing " + d);
            mid += n;
            progress[d] = sites[d].blastProgress(false);
        }
        if (tick >= 1100 && tick % 800 == 300) log(ae.check(false, tick / 800, false) + " mid=" + mid);
        int end = pass == 1 ? 5700 : 1350;
        int d = tick - end;
        if (d >= 0 && d < N) {
            need(saves[d] >= 2 && world(d).isChunkLoaded(0, 0), "lost save or chunk " + d);
            Object forced = get(get(world(d), "getHandle"), "getPersistentChunks");
            need(((Integer) type("com.google.common.collect.Multimap").getMethod("size").invoke(forced)) == 9, "anchor changed " + d);
            if (d < ACTIVE) {
                made += sites[d].audit(true);
                int now = sites[d].blastProgress(false);
                need(now > progress[d] || now == progress[d] && now > 0 && pass == 2, "blast stalled");
                entered += now;
            }
        }
        if (tick == end + 300) {
            log(ae.check(false, 100, true));
            need(made == BATCH * lines && lines == 17280, "outputs");
            done = true;
            log("COMPLETE worlds=" + N + " lines=" + lines + " output=" + made + " mid=" + mid
                    + " blastProgress=" + entered);
        }
    }

    @Override public void onDisable() {
        if (!done || !grids) return;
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
