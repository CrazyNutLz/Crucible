package nut.labmeter;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

/** Aggregate counts only. No entity, stack, world or NBT data in the measurements. */
public final class MatrixCounters {
    private static final int SIZE = 96, WINDOWS = 128, ROLES = 5;
    private static final String[] labels = new String[SIZE];
    private static final String[] roles = {"main", "io", "nut", "other", "ioDuringWait"};
    private static final AtomicLongArray totals = new AtomicLongArray(WINDOWS * SIZE * ROLES * 3);
    private static final int[] entityBodies = new int[WINDOWS * 400];
    private static final Map<Object, Stamp> pending = new WeakHashMap<>();
    private static final ThreadLocal<State> locals = ThreadLocal.withInitial(State::new);
    private static volatile int ticks, waitingWindow;
    private static final int ANVIL_TASK = 90, WORLD_TASK = 91, OTHER_TASK = 92, LOST = 93;

    static {
        label(ANVIL_TASK, "anvilIO");
        label(WORLD_TASK, "worldDataIO");
        label(OTHER_TASK, "otherIO");
        label(LOST, "unattributedChunk");
    }
    private static volatile boolean broken;
    private static volatile Thread primary;

    public static void init() {
        Runtime.getRuntime().addShutdownHook(new Thread(MatrixCounters::dump, "Matrix-local-summary"));
    }

    public static void label(int id, String name) {
        if (id < 0 || id >= SIZE || labels[id] != null) throw new IllegalArgumentException(name);
        labels[id] = name;
    }

    public static void invalid() { broken = true; }

    private record Stamp(int window, long start) {}

    private static final class State {
        final long[] start = new long[SIZE];
        final int[] depth = new int[SIZE];
        final int role;
        int origin, task;
        State() {
            Thread thread = Thread.currentThread();
            String name = thread.getName();
            role = thread == primary || name.equals("Server thread") ? 0 :
                    name.contains("File IO") || name.contains("FileIO") ? 1 : name.startsWith("Nut-") ? 2 : 3;
        }

        int window() {
            return origin == 0 ? 1 + (ticks - 1) / 400 : origin;
        }

        void add(int id, long elapsed) {
            int w = window();
            if (w == 0 || w >= WINDOWS) return;
            count(w, role, id, elapsed);
            int waiting = waitingWindow;
            if (role == 1 && waiting > 0 && waiting < WINDOWS) count(waiting, 4, id, elapsed);
        }

        void count(int w, int bucket, int id, long elapsed) {
            int base = ((w * ROLES + bucket) * SIZE + id) * 3;
            totals.incrementAndGet(base);
            totals.addAndGet(base + 1, elapsed);
            long old;
            while ((old = totals.get(base + 2)) < elapsed
                    && !totals.compareAndSet(base + 2, old, elapsed)) { /* retry peak only */ }
        }
    }

    /** Called once on entry to MinecraftServer.tick(). */
    public static void tick() {
        if (primary == null) primary = Thread.currentThread();
        if (Thread.currentThread() != primary) broken = true;
        ++ticks;
    }

    // The aggregate per tick distinguishes synchronized bursts from a uniform
    // two-per-window cadence. No reference to the world or any mod method.
    public static void entityBody() {
        int t = ticks;
        if (t > 0 && t < entityBodies.length && Thread.currentThread() == primary) ++entityBodies[t];
    }

    // Observe the existing save gate on the primary thread. Neither the
    // provider nor canSave() is invoked by this observer. Keep only counters.
    private static final Map<Integer, Map<Integer, int[]>> coverage = new java.util.TreeMap<>();
    private static java.lang.reflect.Field provider, dimension;
    private static boolean missingGate;

    private static java.lang.reflect.Field mapped(Class<?> type, String srg, String mcp)
            throws NoSuchFieldException {
        try {
            return type.getField(srg);
        } catch (NoSuchFieldException absent) {
            return type.getField(mcp);
        }
    }

    private static void countSave(Object world, int index) {
        if (ticks <= 0 || ticks % 400 != 0 || Thread.currentThread() != primary || missingGate) return;
        try {
            if (provider == null) {
                Class<?> type = world.getClass();
                while (type != null && !type.getName().equals("net.minecraft.world.World"))
                    type = type.getSuperclass();
                if (type == null) throw new NoSuchFieldException();
                provider = mapped(type, "field_73011_w", "provider");
                dimension = mapped(provider.getType(), "field_76574_g", "dimensionId");
            }
            int id = dimension.getInt(provider.get(world));
            Map<Integer, int[]> byWorld = coverage.computeIfAbsent(ticks / 400, k -> new java.util.TreeMap<>());
            ++byWorld.computeIfAbsent(id, k -> new int[4])[index];
        } catch (ReflectiveOperationException | RuntimeException failure) {
            missingGate = true;
        }
    }

    public static void saveEntry(Object world) { countSave(world, 0); }
    public static void saveGate(boolean allowed, Object world) { countSave(world, allowed ? 1 : 2); }
    public static void savePosted(Object world) { countSave(world, 3); }

    private static void dumpCoverage() throws IOException {
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of("matrix-coverage.csv"),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
            out.println("window,dimension,entered,allowed,declined,posted");
            if (missingGate) out.println("0,0,0,0,0,0");
            for (var w : coverage.entrySet()) {
                for (var d : w.getValue().entrySet()) {
                    int[] v = d.getValue();
                    out.println(w.getKey() + "," + d.getKey() + "," + v[0] + "," + v[1] + "," + v[2] + "," + v[3]);
                }
            }
            if (out.checkError()) throw new IOException("save count report failed");
        }
    }

    public static void task(Object work) {
        if (ticks == 0) return;
        String name = work.getClass().getName();
        State s = locals.get();
        final String loader = "net.minecraft.world.chunk.storage.AnvilChunkLoader";
        s.task = (name.equals(loader) || name.startsWith(loader + "$$Lambda")) ? ANVIL_TASK :
                name.startsWith("com.mitchej123.hodgepodge.util.WorldDataSaver") ? WORLD_TASK : OTHER_TASK;
        begin(s.task);
    }

    public static void taskDone() {
        State s = locals.get();
        if (s.task != 0) end(s.task);
        s.task = 0;
    }

    public static void waitPoint(int flag) {
        if (ticks > 0 && Thread.currentThread() == primary)
            waitingWindow = flag > 0 ? locals.get().window() : 0;
    }

    public static void begin(int id) {
        if (ticks == 0) return;
        State s = locals.get();
        if (++s.depth[id] == 1) s.start[id] = System.nanoTime();
    }

    public static void end(int id) {
        if (ticks == 0) return;
        State s = locals.get();
        if (s.depth[id] <= 0) {
            broken = true;
            return;
        }
        if (--s.depth[id] == 0) s.add(id, System.nanoTime() - s.start[id]);
    }

    /** The vanilla PendingChunk is an identity object. Never keep the NBT alive. */
    public static void enqueue(Object key) {
        if (ticks == 0) return;
        synchronized (pending) {
            pending.put(key, new Stamp(locals.get().window(), System.nanoTime()));
        }
    }

    public static void dequeue(Object key, int id) {
        if (ticks == 0) return;
        long now = System.nanoTime();
        State s = locals.get();
        Stamp mark;
        synchronized (pending) {
            mark = pending.remove(key);
        }
        if (mark == null) {
            s.add(LOST, 0);
            return;
        }
        if (s.origin != 0) {
            broken = true;
            return;
        }
        s.origin = mark.window();
        s.add(id, now - mark.start());
    }

    public static void written() { locals.get().origin = 0; }

    private static void dump() {
        Path file = Path.of("matrix-phases.csv");
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
            out.println("window,thread,phase,calls,ns,peakNs");
            for (int w = 1; w < WINDOWS; ++w) {
                for (int r = 0; r < ROLES; ++r) {
                    for (int i = 0; i < SIZE; ++i) {
                        int b = ((w * ROLES + r) * SIZE + i) * 3;
                        if (totals.get(b) != 0) out.println(w + "," + roles[r] + "," + labels[i] + ","
                                + totals.get(b) + "," + totals.get(b + 1) + "," + totals.get(b + 2));
                    }
                }
            }
            out.println("0,all," + (broken ? "invalid" : "ticks") + "," + ticks + ",0,0");
            if (out.checkError()) throw new IOException("counter report failed");
            dumpCoverage();
            try (PrintWriter counts = new PrintWriter(Files.newBufferedWriter(Path.of("matrix-entity.csv"),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
                counts.println("tick,calls");
                for (int t = 1; t <= ticks && t < entityBodies.length; ++t) counts.println(t + "," + entityBodies[t]);
                if (counts.checkError()) throw new IOException("entity count report failed");
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
