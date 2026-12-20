package io.github.crucible.nut;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.logging.log4j.LogManager;

/** Optional server-thread sampler. Timing never controls a game decision. */
public final class TickProfile {
    public static final int FORGE = 0, WORLD = 1, ENTITIES = 2, TRACKER = 3;
    public static final TickProfile ACTIVE = create();
    public static final boolean PEAKS = ACTIVE != null && ACTIVE.active.peaks != null;
    public static final boolean SERVER_EVENTS = ACTIVE != null && ACTIVE.active.server != null;
    public static final boolean QUERIES = ACTIVE != null && ACTIVE.active.queries != null;
    public static final boolean LINKS = ACTIVE != null && ACTIVE.active.links != null;
    private static final boolean CHECKS = ACTIVE != null && ACTIVE.checks != null;
    private static final boolean PHASES = ACTIVE != null && Boolean.getBoolean("nut.profilePhases");

    private static TickProfile create() {
        int ticks = Integer.getInteger("nut.profileTicks", 0);
        if (ticks < 100 || ticks > 12000) return null;
        int stride = Integer.getInteger("nut.profileStride", 32);
        int limit = Integer.getInteger("nut.profileTop", 8);
        int slots = Integer.getInteger("nut.profilePositions", 16384);
        if (stride < 1 || stride > 65536 || Integer.bitCount(stride) != 1
                || limit < 1 || limit > 32 || slots < 64 || slots > 65536 || Integer.bitCount(slots) != 1)
            return null;
        return new TickProfile(ticks, stride, limit, slots, Boolean.getBoolean("nut.profileGT"),
                line -> LogManager.getLogger("NutProfile").info(line));
    }

    private final int ticks, stride, limit, listenerStride;
    private int listenerRemaining, listenerChoice, listenerRandom = 0x61c88647;
    private boolean inListener;
    private final TileChecks checks;
    private final boolean metaIds;
    private final Consumer<String> sink;
    private final ThreadPoolExecutor reporter;
    private final AtomicReference<ProfileWindow> spare;
    private ProfileWindow active;
    private final long[] phaseNs = new long[4];
    private long phaseStart;

    private Thread owner;
    private int dimension, depth, number, discarded, untilGroup, selected, x, y, z, meta;
    private long updates, tileStart, tileTime, sampleStart;
    private boolean inside, measuring;
    private String name;
    private int random = 0x19930617;

    TickProfile(int ticks, int stride, int limit, int slots, boolean metaIds, Consumer<String> sink) {
        this.ticks = ticks;
        this.stride = stride;
        this.limit = limit;
        this.metaIds = metaIds;
        this.sink = sink;
        boolean estimate = Boolean.getBoolean("nut.profilePhases") && Boolean.getBoolean("nut.profileParallel");
        int rate = Integer.getInteger("nut.listenerStride", 0);
        listenerStride = rate > 0 && rate <= 65536 && Integer.bitCount(rate) == 1 ? rate : 0;
        checks = Boolean.getBoolean("nut.profileTileChecks") ? new TileChecks(stride) : null;
        active = new ProfileWindow(1024, 1024, slots, estimate, listenerStride, checks != null);
        spare = new AtomicReference<ProfileWindow>(new ProfileWindow(1024, 1024, slots, estimate,
                listenerStride, checks != null));
        reporter = new ThreadPoolExecutor(0, 1, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1), r -> {
            Thread t = new Thread(r, "Nut-Profile");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    public static final int SCHEDULER = TickPeaks.SCHEDULER, QUEUE = TickPeaks.QUEUE;
    public static final int CHUNK_IO = TickPeaks.CHUNK_IO, NETWORK = TickPeaks.NETWORK;
    private int mainKind, mainDepth;
    private boolean runningTask;
    private long mainStart;

    public void beginMain(int kind) {
        if (owner != Thread.currentThread() || active.peaks == null || mainDepth++ != 0) return;
        mainKind = kind;
        mainStart = System.nanoTime();
    }

    public void endMain() {
        if (owner != Thread.currentThread() || mainDepth == 0 || --mainDepth != 0) return;
        active.peaks.part(mainKind, System.nanoTime() - mainStart);
    }

    // Only the synchronous dispatch inside the main scheduler is eligible.
    public long beginTask() {
        if (owner != Thread.currentThread() || mainDepth != 1 || mainKind != SCHEDULER || runningTask) return 0;
        runningTask = true;
        long start = System.nanoTime();
        return start == 0 ? 1 : start;
    }

    public void endTask(long started, String name) {
        if (started == 0 || owner != Thread.currentThread() || !runningTask) return;
        long elapsed = System.nanoTime() - started;
        runningTask = false;
        active.peaks.task(name, elapsed);
    }

    public void beginTick(long started) {
        if (owner == null) owner = Thread.currentThread();
        if (owner != Thread.currentThread() || active.peaks == null) return;
        long ms = System.currentTimeMillis();
        active.peaks.begin(ms, System.nanoTime() - started);
        mainDepth = 0;
        runningTask = false;
    }

    void timedTick(long end, long elapsed, boolean autosave) {
        if (owner != Thread.currentThread() || active.peaks == null) return;
        long ms = System.currentTimeMillis();
        active.peaks.finish(active.tickCount + 1, elapsed, autosave, ms, System.nanoTime() - end);
    }

    public void beginWorld(int id) {
        if (owner == null) owner = Thread.currentThread();
        if (owner != Thread.currentThread()) return;
        dimension = id;
        if (PHASES) java.util.Arrays.fill(phaseNs, 0);
        if (checks != null) checks.reset();
        tileTime = updates = depth = 0;
        inside = true;
        measuring = false;
    }

    /** Separate opt-in timing around the existing Forge, world, entity and
     * tracker calls. No event replacement, listener inspection or rescheduling. */
    public static void startPhase() {
        if (PHASES && ACTIVE.owner == Thread.currentThread() && ACTIVE.inside)
            ACTIVE.phaseStart = System.nanoTime();
    }

    public static void stopPhase(int phase) {
        if (PHASES && ACTIVE.owner == Thread.currentThread() && ACTIVE.inside)
            ACTIVE.phaseNs[phase] += System.nanoTime() - ACTIVE.phaseStart;
    }

    // Only the two actual MinecraftServer dispatch sites open this scope.
    // A listener can post another event. Include its cost once in the outer call.
    private int serverDepth;
    private boolean endPhase;
    private long serverStart;

    public void beginServer(boolean end) {
        if (active.server == null) return;
        if (owner == null) owner = Thread.currentThread();
        if (owner != Thread.currentThread() || serverDepth++ != 0) return;
        endPhase = end;
        serverStart = System.nanoTime();
    }

    public void endServer() {
        if (owner != Thread.currentThread() || serverDepth == 0 || --serverDepth != 0) return;
        long elapsed = System.nanoTime() - serverStart;
        active.server.dispatch(endPhase, elapsed);
        if (active.peaks != null) active.peaks.dispatch(endPhase, elapsed);
    }

    public long beginServerListener(boolean end) {
        if (owner != Thread.currentThread() || serverDepth != 1 || endPhase != end || inside || inListener) return 0;
        inListener = true;
        long start = System.nanoTime();
        return start == 0 ? 1 : start;
    }

    public void endServerListener(long token, String name) {
        if (token == 0 || owner != Thread.currentThread() || !inListener) return;
        long elapsed = System.nanoTime() - token;
        inListener = false;
        active.server.listener(name, endPhase, elapsed);
        if (active.peaks != null) active.peaks.listener(name, true, endPhase, 0, elapsed);
    }

    /** Instrument only admitted server-side WorldTickEvent handlers. Count
     * the outer callback once, including any nested dispatch in its duration.
     * 0 means ignore, 1 means counted, other values are a start timestamp. */
    public long beginListener() {
        if (listenerStride == 0 || owner != Thread.currentThread() || !inside || inListener) return 0;
        inListener = true;
        active.listenerCalls++;
        if (listenerRemaining == 0) {
            listenerRandom ^= listenerRandom << 13;
            listenerRandom ^= listenerRandom >>> 17;
            listenerRandom ^= listenerRandom << 5;
            listenerRemaining = listenerStride;
            listenerChoice = listenerRandom & (listenerStride - 1);
        }
        if (--listenerRemaining != listenerChoice) return 1;
        long start = System.nanoTime();
        return start == 0 || start == 1 ? 2 : start;
    }

    public void endListener(long token, String name, boolean end) {
        if (token == 0 || owner != Thread.currentThread() || !inListener) return;
        inListener = false;
        if (token != 1) {
            long elapsed = System.nanoTime() - token;
            active.listener(name, end, elapsed);
            if (active.peaks != null) active.peaks.listener(name, false, end, dimension, elapsed);
        }
    }

    private static boolean inspecting() {
        return CHECKS && ACTIVE.owner == Thread.currentThread() && ACTIVE.depth == 1;
    }

    public static void visitingTile() {
        if (inspecting()) ACTIVE.checks.begin();
    }

    public static boolean tileDecision(boolean allowed, int step) {
        if (inspecting()) ACTIVE.checks.decision(allowed, step);
        return allowed;
    }

    public static boolean tileTimeAvailable(boolean available) {
        if (!available && inspecting()) ACTIVE.checks.limited();
        return available;
    }

    /** Only the server thread may inspect a target while recording a world. */
    public static boolean trackingWorld() {
        return LINKS && ACTIVE.owner == Thread.currentThread() && ACTIVE.inside;
    }

    public static void dimensionLookup(int target) {
        if (trackingWorld()) ACTIVE.active.links.observe(ACTIVE.dimension, target, WorldLinks.LOOKUP, true);
    }

    public static void worldRead(int kind, int target, boolean known) {
        if (!trackingWorld()) return;
        int field = kind == TileQueries.BLOCK ? WorldLinks.BLOCK
                : kind == TileQueries.DATA ? WorldLinks.DATA : WorldLinks.TILE;
        ACTIVE.active.links.observe(ACTIVE.dimension, target, field, known);
    }

    /** World reads are counted independently of any chunk lookups they trigger. */
    public static void query(int kind, int chunkX, int chunkZ) {
        if (!QUERIES || ACTIVE.owner != Thread.currentThread() || !ACTIVE.inside) return;
        boolean sampled = ACTIVE.measuring && ACTIVE.depth == 1;
        boolean cross = sampled && (kind <= TileQueries.ABSENT || kind == TileQueries.LOCAL)
                && (chunkX != ACTIVE.x >> 4 || chunkZ != ACTIVE.z >> 4);
        ACTIVE.active.queries.observe(kind, sampled, cross);
    }

    public void beginTiles() {
        if (owner == Thread.currentThread() && inside && depth++ == 0) tileStart = System.nanoTime();
    }

    public void beforeTile(Object tile, int blockX, int blockY, int blockZ) {
        if (owner != Thread.currentThread() || depth != 1) return;
        updates++;
        if (measuring) {
            active.incomplete++;
            measuring = false;
        }
        // One independently chosen position per group. No access to World.rand
        // and no permanent alignment with a periodic machine or traversal order.
        if (untilGroup == 0) {
            random ^= random << 13;
            random ^= random >>> 17;
            random ^= random << 5;
            untilGroup = stride;
            selected = random & (stride - 1);
        }
        if (--untilGroup != selected) return;
        name = tile.getClass().getName();
        meta = metaIds ? IDS.get(tile.getClass()).read(tile) : -1;
        x = blockX;
        y = blockY;
        z = blockZ;
        if (active.queries != null) active.queries.begin();
        measuring = true;
        sampleStart = System.nanoTime();
    }

    public void afterTile() {
        if (!measuring || owner != Thread.currentThread() || depth != 1) return;
        long elapsed = System.nanoTime() - sampleStart;
        measuring = false;
        active.sample(name, meta, dimension, x, y, z, elapsed);
    }

    public void endTiles() {
        if (owner != Thread.currentThread() || depth == 0 || --depth != 0) return;
        tileTime += System.nanoTime() - tileStart;
        if (measuring) {
            active.incomplete++;
            measuring = false;
        }
    }

    public void endWorld(long elapsed) {
        if (owner != Thread.currentThread() || !inside) return;
        active.world(dimension, elapsed, tileTime, updates, PHASES ? phaseNs : null,
                checks == null ? null : checks.counts);
        inside = false;
        depth = 0;
    }

    public void endTick(int tick) {
        if (owner != Thread.currentThread()) return;
        active.endTick();
        if (++active.tickCount < ticks) return;
        active.lastTick = tick;
        active.number = ++number;
        active.discarded = discarded;
        // Never block a tick on a slow logger. Two buffers put a hard bound
        // on retained samples, independently of server uptime and load.
        ProfileWindow next = spare.getAndSet(null);
        if (next == null) {
            discarded++;
            active.clear();
            return;
        }
        ProfileWindow sealed = active;
        active = next;
        try {
            reporter.execute(() -> {
                try {
                    sealed.publish(sink, limit, stride);
                } finally {
                    sealed.clear();
                    spare.set(sealed);
                }
            });
        } catch (RejectedExecutionException stopped) {
            discarded++;
            sealed.clear();
            spare.set(sealed);
        }
    }

    public void close() {
        reporter.shutdown();
    }

    boolean await(long millis) throws InterruptedException {
        return reporter.awaitTermination(millis, TimeUnit.MILLISECONDS);
    }

    // Only the two exact GT classes with a verified side-effect-free public
    // getter. The fallback covers missing APIs, other mods and derived tiles.
    private static final ClassValue<MetaReader> IDS = new ClassValue<MetaReader>() {
        @Override
        protected MetaReader computeValue(Class<?> type) {
            String name = type.getName();
            if (name.equals("gregtech.api.metatileentity.BaseMetaTileEntity")
                    || name.equals("gregtech.api.metatileentity.BaseMetaPipeEntity")) {
                try {
                    return new MetaReader(MethodHandles.publicLookup().findVirtual(type, "getMetaTileID",
                            MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class)));
                } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                    // Unknown pack revision. Report the concrete class only.
                }
            }
            return new MetaReader(null);
        }
    };

    private static final class MetaReader {
        private MethodHandle getter;
        MetaReader(MethodHandle getter) { this.getter = getter; }

        int read(Object tile) {
            if (getter == null) return -1;
            try {
                return (int) getter.invokeExact(tile);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                getter = null;
                return -1;
            }
        }
    }
}
