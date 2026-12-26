package nut.test;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Lab-only, local synthetic PersonalSpace worlds. Never install on a real server. */
public final class DimensionMatrixProbe extends JavaPlugin implements Runnable, Listener {
    private static final int FIRST = 1100, N = 256, LINES = 8;
    private static final String PREFIX = "PERSONAL_DIM_";
    private static final int[] AUX = {1380, 1381};
    private final IndustrialProbe.Site[] aux = new IndustrialProbe.Site[AUX.length];
    private IndustrialProbe fixture;
    private Object server;
    private Method tickCounter;
    private String mode;
    private int tick, saves;
    private boolean done;
    private Path root;
    private Object recorder;
    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static Object get(Object owner, String method) throws Exception {
        return owner.getClass().getMethod(method).invoke(owner);
    }

    private static Field field(String name, String member) throws Exception {
        Field f = type("net.minecraft.world." + name).getDeclaredField(member);
        f.setAccessible(true);
        return f;
    }

    private static void need(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private void log(String s) {
        getLogger().info("NutMatrix " + s + " tick=" + tick);
    }

    private String read(String name) throws Exception {
        Path p = root.resolve(name);
        need(p.toRealPath().equals(p) && Files.isRegularFile(p), "marker path");
        return new String(Files.readAllBytes(p), StandardCharsets.US_ASCII);
    }

    @Override public void onEnable() {
        try {
            root = new File(".").getCanonicalFile().toPath();
            need(root.getFileName().toString().startsWith("nut-pack-")
                    && root.toString().equals(System.getProperty("nut.lab.root"))
                    && read(".isolated").equals("256") && Bukkit.getIp().equals("127.0.0.1")
                    && Bukkit.getPort() == 35978 && Bukkit.hasWhitelist() && Bukkit.getOnlinePlayers().isEmpty()
                    && Boolean.getBoolean("nut.lab.tickSeries") && System.getProperty("nut.lab.trial") == null
                    && Integer.getInteger("nut.tickReport", 0) == 400, "not a matrix lab");
            mode = read(".matrix");
            server = get(Bukkit.getServer(), "getServer");
            tickCounter = type("net.minecraft.server.MinecraftServer").getMethod("func_71259_af");
            Bukkit.getPluginManager().registerEvents(this, this);
            Bukkit.getScheduler().runTaskTimer(this, this, 1L, 1L);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    @EventHandler public void saved(WorldSaveEvent e) {
        ++saves;
    }

    private void fail(Throwable failure) {
        done = true;
        getLogger().severe("NutMatrix FAILED tick=" + tick + " " + failure);
        failure.printStackTrace();
    }

    @Override public void run() {
        if (done) return;
        try {
            int next = (Integer) tickCounter.invoke(server);
            need(Bukkit.isPrimaryThread() && Bukkit.getOnlinePlayers().isEmpty()
                    && (tick == 0 ? next <= 20 : next == tick + 1), "unexpected tick " + next);
            tick = next;
            if (tick < 20) return;
            if (tick == 20) {
                fixture = new IndustrialProbe(1, LINES);
                log("ready mode=" + mode + " worlds=" + Bukkit.getWorlds().size());
            }
            if (mode.equals("seed")) seed();
            else if (mode.equals("tickets")) lateTickets();
            else experiment();
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private static World world(int id) {
        World w = Bukkit.getWorld(PREFIX + id);
        need(w != null && w.getPlayers().isEmpty(), "missing or occupied " + id);
        return w;
    }

    private World load(int id) throws Exception {
        need(id >= FIRST && id < FIRST + N || id == AUX[0] || id == AUX[1], "unexpected dimension");
        Path folder = root.resolve("World").resolve(PREFIX + id);
        need(folder.toRealPath().equals(folder) && Files.isRegularFile(folder.resolve("personalspace_metadata.cfg")),
                "non-synthetic dimension");
        if (Bukkit.getWorld(PREFIX + id) == null)
            type("net.minecraftforge.common.DimensionManager").getMethod("initDimension", int.class).invoke(null, id);
        World w = world(id);
        need(w.getWorldFolder().toPath().toRealPath().equals(folder), "redirected dimension " + id);
        // A no-ticket empty dimension starts with zero chunks. Fetching a chunk
        // here can trigger generation and a genuine last-chunk unload.
        return w;
    }

    private void release(int id) {
        World w = world(id);
        need(w.getName().equals(PREFIX + id) && Bukkit.unloadWorld(w, true)
                && Bukkit.getWorld(w.getName()) == null, "could not unload " + id);
    }

    // Separate functional run, never part of the timed matrix. Place each
    // anchor exactly once in an unforced world. Subsequent observations must
    // neither fetch the chunk nor recreate a world lost during the wait.
    private static final int[] AGES = {0, 1180, 1200, 1400, 1450, 1500, 1580, 1599};
    private final AnchorCase[] delayed = new AnchorCase[96];
    private Field idleAge, activeTable;
    private Method ticketCount;
    private int auditedBatches;

    private final class AnchorCase {
        final int slot, age, opened;
        final boolean replay;
        final World level;
        final long time;
        final Object handle;
        IndustrialProbe.Site site;
        int placed = -1, ticket = -1, atTicket = -1, active = -1, reset = -1;
        int cold = -1, left = -1, issued, made;
        boolean factory;

        AnchorCase(int slot) throws Exception {
            this.slot = slot;
            replay = slot >= 32 && slot < 64;
            age = replay ? 10800 : AGES[slot % AGES.length];
            opened = tick;
            level = load(FIRST + slot);
            handle = get(level, "getHandle");
            time = level.getFullTime();
            need(idleAge.getInt(handle) == 0 && !level.isChunkLoaded(0, 0), "not a new empty fixture " + slot);
        }

        void sample() throws Exception {
            if (left >= 0) return;
            World current = Bukkit.getWorld(PREFIX + (FIRST + slot));
            if (current == null) {
                need(placed >= 0 && ticket < 0 && !factory, "lost a ticketed or unprepared world " + slot);
                left = tick - placed;
                return;
            }
            need(current == level && level.getFullTime() - time == tick - opened,
                    "world clock or identity changed " + slot);
            int idle = idleAge.getInt(handle);
            int forced = (Integer) ticketCount.invoke(get(handle, "getPersistentChunks"));
            if (placed < 0) {
                need(forced == 0 && idle == tick - opened && idle <= age, "unexpected empty-world progress " + slot);
                if (idle == age) {
                    placed = tick;
                    site = fixture.new Site(level);
                    site.anchorAt(0, 0, true);
                    need(level.isChunkLoaded(0, 0), "anchor placement failed");
                    int immediate = (Integer) ticketCount.invoke(get(handle, "getPersistentChunks"));
                    if (immediate != 0) {
                        need(immediate == 9, "incomplete immediate ticket");
                        ticket = 0;
                        atTicket = idle;
                    }
                }
                return;
            }
            int elapsed = tick - placed;
            boolean loaded = level.isChunkLoaded(0, 0);
            if (!loaded && cold < 0) cold = elapsed;
            need(forced == 0 || forced == 9, "partial ticket " + slot);
            if (forced == 9 && ticket < 0) {
                ticket = elapsed;
                atTicket = idle;
            }
            if (ticket >= 0) {
                need(forced == 9 && loaded, "lost a forced chunk " + slot);
                if (reset < 0 && idle == 0) reset = elapsed;
                if (active < 0 && (Integer) get(activeTable.get(handle), "size") == 9) active = elapsed;
            }
            if (tick == (replay ? 12000 : 2600) + slot && ticket >= 0 && reset >= 0 && active >= 0) {
                site.install();
                factory = true;
            }
        }

        int batch(int delta) throws Exception {
            if (!factory) return 0;
            if (delta == 0) {
                site.audit(true);
                site.supply(false);
                issued += 8 * LINES;
            } else if (delta == 190) {
                site.supply(true);
            } else if (delta == 600 || delta == 1195) {
                made = site.audit(delta == 1195);
            }
            return made;
        }

        void finish() throws Exception {
            need(placed == opened + age, "unexpected placement tick");
            if (factory) {
                made = site.audit(true);
                need(issued == (replay ? 8 : 64) * LINES && made == issued, "late output " + slot);
            }
            log("late slot=" + slot + " age=" + age + " opened=" + opened + " placed=" + placed
                    + " firstTicket=" + ticket + " idleAtTicket=" + atTicket + " firstActive=" + active
                    + " firstReset=" + reset + " chunkGone=" + cold + " worldGone=" + left
                    + " lines=" + (factory ? LINES : 0) + " issued=" + issued + " made=" + made);
        }
    }

    private void lateTickets() throws Exception {
        if (tick == 20) {
            need(Boolean.getBoolean("nut.lab.lateTickets") && !Boolean.getBoolean("nut.sparseChunks")
                    && Integer.getInteger("nut.profileTicks", 0) == 0, "unexpected anchor experiment");
            for (int id : AUX) if (Bukkit.getWorld(PREFIX + id) != null) release(id);
            idleAge = field("WorldServer", "field_80004_Q");
            activeTable = field("World", "activeChunkSet_CB");
            ticketCount = type("com.google.common.collect.Multimap").getMethod("size");
        }
        // PersonalSpace registers the empty seed worlds at startup. Use the
        // same saved release and staggered Forge load as the original repro.
        if (tick >= 21 && tick < 21 + N) {
            int id = FIRST + tick - 21;
            World w = world(id);
            Object handle = get(w, "getHandle");
            need(w.getLoadedChunks().length == 0 && (Integer) ticketCount.invoke(
                    get(handle, "getPersistentChunks")) == 0, "expected empty synthetic world " + id);
            release(id);
        }
        int index = tick - 401;
        if (index >= 0 && index < delayed.length) delayed[index] = new AnchorCase(index);
        for (AnchorCase test : delayed) if (test != null) test.sample();
        if (tick >= 2801 && tick <= 13600) {
            int round = (tick - 2801) / 1200;
            int offset = (tick - 2801) % 1200;
            if (offset == 0 || offset == 190 || offset == 600 || offset == 1195) {
                int plants = 0, issued = 0, made = 0;
                for (AnchorCase test : delayed) {
                    if (test.replay != (round == 8) || !test.factory) continue;
                    ++plants;
                    made += test.batch(offset);
                    issued += test.issued;
                }
                if (offset == 1195) {
                    need(issued == made, "incomplete late run");
                    ++auditedBatches;
                }
                log("lateBatch round=" + round + " offset=" + offset + " plants=" + plants
                        + " issued=" + issued + " made=" + made);
            }
        }
        if (tick == 14006) {
            need(auditedBatches == 9, "missing late batches");
            for (AnchorCase test : delayed) test.finish();
            log("lateComplete worlds=" + delayed.length + " rounds=" + auditedBatches);
            complete();
        }
    }

    private void record(String name) throws Exception {
        if (recorder != null) {
            get(recorder, "stop");
            get(recorder, "close");
            recorder = null;
        }
        if (name == null) return;
        Class<?> cl = type("jdk.jfr.Recording");
        recorder = cl.getConstructor().newInstance();
        cl.getMethod("setToDisk", boolean.class).invoke(recorder, false);
        cl.getMethod("setDestination", Path.class).invoke(recorder, root.resolve(name + ".jfr"));
        for (String code : new String[]{"ExecutionSample", "NativeMethodSample", "ObjectAllocationSample",
                "JavaMonitorEnter", "JavaMonitorWait", "ThreadPark", "FileRead", "FileWrite", "FileForce",
                "GarbageCollection", "CPULoad",
                "ThreadCPULoad", "ThreadAllocationStatistics", "GCHeapSummary", "SafepointBegin", "DataLoss"}) {
            Object settings = cl.getMethod("enable", String.class).invoke(recorder, "jdk." + code);
            Class<?> ec = type("jdk.jfr.EventSettings");
            if (code.endsWith("MethodSample") || code.equals("ExecutionSample"))
                ec.getMethod("withPeriod", Duration.class).invoke(settings, Duration.ofMillis(2));
            if (code.startsWith("File") || code.startsWith("JavaMonitor") || code.equals("ThreadPark"))
                ec.getMethod("withThreshold", Duration.class).invoke(settings,
                        code.equals("FileForce") ? Duration.ZERO : Duration.ofNanos(500000));
            if (code.equals("ObjectAllocationSample"))
                ec.getMethod("with", String.class, String.class).invoke(settings, "throttle", "200/s");
        }
        get(recorder, "start");
    }

    private int census(int start, int n) throws Exception {
        Field cb = field("World", "activeChunkSet_CB"), ent = field("World", "field_72996_f");
        Field te = field("World", "field_147482_g"), work = field("WorldServer", "field_73065_O");
        Field idle = field("WorldServer", "field_80004_Q");
        int loaded = 0, act = 0, entities = 0, tiles = 0, pending = 0, sleep = 0, forced = 0, pairs = 0, dense = 0;
        java.util.Set<Object> distinct = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        Method values = type("com.google.common.collect.Multimap").getMethod("values");
        String table = "none";
        int capacity = 0;
        for (int d = start; d < start + n; ++d) {
            World w = world(d);
            Object handle = get(w, "getHandle"), map = cb.get(handle);
            Object ticket = get(handle, "getPersistentChunks");
            Method keys = type("com.google.common.collect.Multimap").getMethod("keySet");
            forced += ((Collection<?>) keys.invoke(ticket)).size();
            pairs += (Integer) type("com.google.common.collect.Multimap").getMethod("size").invoke(ticket);
            distinct.addAll((Collection<?>) values.invoke(ticket));
            table = map.getClass().getSimpleName();
            capacity = (Integer) get(map, "capacity");
            int active = (Integer) get(map, "size");
            if (active > capacity / 16) ++dense;
            act += active;
            entities += ((Collection<?>) ent.get(handle)).size();
            tiles += ((Collection<?>) te.get(handle)).size();
            pending += ((Collection<?>) work.get(handle)).size();
            if (idle.getInt(handle) > 1200) ++sleep;
            loaded += w.getLoadedChunks().length;
        }
        log("census first=" + start + " n=" + n + " loaded=" + loaded + " active=" + act + " entities=" + entities
                + " tiles=" + tiles + " scheduled=" + pending + " idle1200=" + sleep + " forced=" + forced
                + " pairs=" + pairs + " tickets=" + distinct.size() + " table=" + table + " capacity=" + capacity + " dense=" + dense
                + " worlds=" + Bukkit.getWorlds().size() + " saveEvents=" + saves);
        return forced;
    }

    private void density(IndustrialProbe.Site site, boolean add) throws Exception {
        for (int x = 0; x < 6; ++x) for (int z = 0; z < 6; ++z)
            if (x + z != 0) site.anchorAt(x * 3, z * 3, add);
    }

    private void seed() throws Exception {
        if (tick >= 20 && tick < 84) {
            for (int j = 0; j < 4; ++j) load(FIRST + (tick - 20) * 4 + j);
        } else if (tick == 90) {
            for (int d : AUX) load(d);
            census(FIRST, N);
            release(AUX[1]);
        } else if (tick == 130) {
            for (int i = 0; i < AUX.length; ++i) {
                aux[i] = fixture.new Site(load(AUX[i]));
                aux[i].anchorAt(0, 0, true);
            }
            record("initial");
        } else if (tick == 260) {
            census(AUX[0], 2);
            for (IndustrialProbe.Site site : aux) site.install();
        } else if (tick == 500 || tick == 1850) {
            census(AUX[0], 2);
            for (IndustrialProbe.Site site : aux) {
                site.audit(true);
                site.supply(false);
            }
        } else if (tick == 690 || tick == 2040) {
            for (IndustrialProbe.Site site : aux) site.supply(true);
        } else if (tick == 800 || tick == 1500 || tick == 2100 || tick == 2800 || tick == 1700 || tick == 3050) {
            int result = 0;
            for (IndustrialProbe.Site site : aux) result += site.audit(tick == 1700 || tick == 3050);
            log("aux output=" + result);
            census(AUX[0], 2);
            if (tick == 1700) {
                census(FIRST, N);
                record("dense");
                density(aux[0], true);
            }
            if (tick == 2800) density(aux[0], false);
        } else if (tick == 3250) {
            record(null);
            need(census(FIRST, N) == 0, "unexpected anchor in seed");
            census(AUX[0], 2);
            complete();
        }
    }

    private void complete() {
        done = true;
        log("COMPLETE mode=" + mode);
    }

    private static final class Stage {
        final String id;
        final int worlds, anchors, plants, warm, samples;
        final boolean active;
        Stage(String kind, int n, int anchors, int plants, int warm, int samples) {
            this.id = kind + "." + n;
            this.worlds = n;
            this.anchors = anchors;
            this.plants = plants;
            this.warm = warm;
            this.samples = samples;
            this.active = kind.endsWith("Run");
        }
    }

    private final java.util.List<Stage> plan = new java.util.ArrayList<>();
    private final IndustrialProbe.Site[] sites = new IndustrialProbe.Site[N];
    private int index, boundary = 1, lastPlants, lastAnchors, lastWorlds = N;
    private MatrixMeter meter;
    private int installed, expectedItems;
    private boolean profile;

    private void schedule() {
        profile = mode.equals("profile");
        need(profile || mode.equals("matrix"), "unknown matrix mode");
        need(profile == (Integer.getInteger("nut.profileTicks", 0) != 0), "diagnostic flag mismatch");
        int samples = profile ? 400 : 800;
        plan.add(new Stage("early", N, 0, 0, 400, samples));
        for (int n : new int[]{N, 128, 64, 32, 0}) {
            if (!profile || n == N || n == 0)
                plan.add(new Stage("empty", n, 0, 0, n == N && profile ? 800 : 400, samples));
        }
        for (int n : new int[]{32, 64, 128, N}) {
            if (!profile || n == 32 || n == N)
                plan.add(new Stage("anchor", n, n, 0, 400, samples));
        }
        for (int n : new int[]{32, 64, 128, N}) {
            if (profile && n != 32 && n != N) continue;
            // The rest stay ticket-free and naturally enter vanilla's empty-world path.
            plan.add(new Stage("fixedIdle", n, 32, 32, n == 32 ? 400 : 1600, samples));
            plan.add(new Stage("fixedRun", n, 32, 32, 400, 800));
        }
        for (int n : new int[]{64, 128, N}) {
            if (profile && n != 64 && n != N) continue;
            plan.add(new Stage("scaledIdle", n, n, n, 400, samples));
            plan.add(new Stage("scaledRun", n, n, n, 400, 800));
        }
        plan.add(new Stage("settled", N, N, N, 400, samples));
        plan.add(new Stage("dense", N, N, N, 400, samples));
        plan.add(new Stage("cold", N, N, N, 400, samples));
    }

    private void setup(Stage s, int delta) throws Exception {
        if (index == 0 && delta == 19) {
            for (int id : AUX) if (Bukkit.getWorld(PREFIX + id) != null) release(id);
            for (int i = 0; i < N; ++i) load(FIRST + i);
        }
        if (index > 0 && delta < 128) {
            for (int i = delta; i < Math.max(lastWorlds, s.worlds); i += 128) {
                if (i >= s.worlds) {
                    need(i >= lastPlants, "refusing to unload production");
                    if (i < lastAnchors) {
                        sites[i].anchorAt(0, 0, false);
                        sites[i] = null;
                    }
                    release(FIRST + i);
                } else if (i >= lastWorlds || (i >= lastAnchors && i < s.anchors)) {
                    // After the no-ticket threshold a new anchor might miss the
                    // setup deadline before a supplemental callback can run.
                    // Rebuild only the EMPTY test fixture using the public saved
                    // unload + normal Forge hotload, before placing anything there.
                    // Never alter idle counters or unload a populated production lane.
                    if (i < lastWorlds && i < s.anchors) {
                        need(i >= lastPlants && sites[i] == null, "unexpected existing fixture");
                        release(FIRST + i);
                    }
                    World w = load(FIRST + i);
                    if (i < s.anchors) {
                        sites[i] = fixture.new Site(w);
                        sites[i].anchorAt(0, 0, true);
                    }
                }
            }
        }
        if (delta >= 200 && delta < 328) {
            for (int i = lastPlants + delta - 200; i < s.plants; i += 128) {
                sites[i].install();
                ++installed;
            }
        }
        if (s.active && (delta == 200 || delta == 390)) {
            for (int i = 0; i < s.plants; ++i) sites[i].supply(delta == 390);
            if (delta == 200) expectedItems += s.plants * LINES * 8;
        }
        if (delta >= 10 && delta < 45 && (s.id.startsWith("dense.") || s.id.startsWith("cold."))) {
            int anchor = delta - 9;
            sites[0].anchorAt(3 * (anchor / 6), 3 * (anchor % 6), s.id.startsWith("dense."));
        }
    }

    private int audit(int plants, boolean finish) throws Exception {
        int made = 0;
        for (int i = 0; i < plants; ++i) made += sites[i].audit(finish);
        need(!finish || made == expectedItems, "aggregate output " + made + "/" + expectedItems);
        return made;
    }

    @SuppressWarnings("unchecked")
    private void inventory(Stage s, boolean ending) throws Exception {
        int n = s.worlds;
        need(installed == s.plants, "installation count");
        int forced = census(FIRST, n);
        World[] target = new World[n];
        Map<Integer, long[]> times = (Map<Integer, long[]>) type("net.minecraft.server.MinecraftServer")
                .getField("worldTickTimes").get(server);
        for (int i = 0; i < N; ++i) {
            int id = FIRST + i;
            if (i < n) target[i] = world(id);
            else need(Bukkit.getWorld(PREFIX + id) == null && !times.containsKey(id), "unexpected dimension " + id);
        }
        for (int id : AUX) need(!times.containsKey(id), "aux world active");
        int made = audit(s.plants, !s.active);
        java.util.TreeSet<Integer> background = new java.util.TreeSet<>(times.keySet());
        for (int i = 0; i < n; ++i) background.remove(FIRST + i);
        log("verify stage=" + s.id + " edge=" + (ending ? "after" : "before") + " lines=" + s.plants * LINES
                + " issued=" + expectedItems + " output=" + made + " forced=" + forced + " allWorlds=" + times.size()
                + " background=" + background.toString().replace(" ", ""));
        if (!ending) meter = new MatrixMeter(target, times, boundary + s.warm, s.samples);
    }

    private void experiment() throws Exception {
        if (tick == 20) schedule();
        if (index == plan.size()) {
            if (tick == boundary + 5) {
                if (profile) record(null);
                log("verified output=" + audit(installed, true) + " lines=" + installed * LINES);
                complete();
            }
            return;
        }
        Stage s = plan.get(index);
        int delta = tick - boundary;
        if (delta == s.warm + s.samples) {
            meter.sample(tick);
            log("measured stage=" + s.id + meter.finish(tick, saves));
            meter = null;
            inventory(s, true);
            lastPlants = s.plants;
            lastAnchors = s.anchors;
            lastWorlds = s.worlds;
            boundary = tick;
            if (++index == plan.size()) return;
            s = plan.get(index);
            delta = 0;
        }
        if (delta < s.warm) {
            if (delta == 0 || tick == 20) log("preparing stage=" + s.id + " start=" + (boundary + s.warm));
            setup(s, delta);
            if (delta == s.warm - 50 && profile) record(s.id);
            if (delta == s.warm - 5) inventory(s, false);
        } else if (delta == s.warm) meter.begin(tick, saves);
        else meter.sample(tick);
    }
}
