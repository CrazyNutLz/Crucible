package net.minecraftforge.cauldron.configuration;

import io.github.crucible.nut.EmptyTicketFiles;
import io.github.crucible.nut.NutDiagnostics;
import io.github.crucible.nut.ParallelGzip;
import io.github.crucible.nut.RegistryBatch;
import io.github.crucible.nut.RegistryHandoff;
import io.github.crucible.nut.SaveLists;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** One synchronous saveAllWorlds pass. Never keep world or config references across ticks. */
public final class WorldSaveBatch implements AutoCloseable {
    private static final Logger LOG = LogManager.getLogger("NutSave");
    private static final boolean TIMINGS = Boolean.parseBoolean(System.getProperty("nut.saveTimings", "true"));
    private static final boolean MERGE = Boolean.parseBoolean(System.getProperty("nut.mergeWorldConfigs", "true"));
    private static final ThreadLocal<WorldSaveBatch> CURRENT = new ThreadLocal<>();
    private static final boolean PACK_ITEMS = Boolean.getBoolean("nut.packItemData");
    private static final RegistryHandoff HANDOFF = PACK_ITEMS && Boolean.getBoolean("nut.carryRegistry")
            ? new RegistryHandoff() : null;
    // Independent of both the next autosave and same-tick automatic groups.
    private static final RegistryHandoff RECENT = PACK_ITEMS && Boolean.getBoolean("nut.unloadSnapshot")
            ? new RegistryHandoff() : null;
    private static final boolean PACK_UNLOAD = PACK_ITEMS && Boolean.getBoolean("nut.packUnloadItemData");
    private static final ThreadLocal<UnloadScope> UNLOAD = new ThreadLocal<>();

    private static final boolean PACK_LISTS = Boolean.getBoolean("nut.packSaveLists");
    private static final boolean UNLOAD_LISTS = PACK_LISTS && PACK_UNLOAD && Boolean.getBoolean("nut.packUnloadLists");
    private static final boolean COMPARE_TICKETS = Boolean.getBoolean("nut.compareEmptyTickets");
    private final EmptyTicketFiles ticketFiles;
    private Object ticketWorld;
    private final SaveLists lists;
    private final RegistryBatch registry;
    private final WorldSaveBatch previous = CURRENT.get();
    private final long started = now();
    private final long observation;
    private final boolean merge;
    private final IdentityHashMap<ConfigBase, Boolean> seen = new IdentityHashMap<>();
    private final List<ConfigBase> pending = new ArrayList<>(3);
    private int worlds, requests, attempts, slowestDimension;
    private long chunks, events, configs, slowest;
    private long level, chunkProvider, fml;
    private boolean complete, eligible;
    private final boolean autoSweep;
    private boolean savingWorld;
    private OcFolderSweeps sweeps;

    // shutdown calls the virtual saveAllWorlds(false) just like other verbose callers.
    // Match only its own outer pass, once, on this thread and this server.
    private static final boolean MERGE_SHUTDOWN = MERGE && Boolean.getBoolean("nut.mergeShutdownConfigs");
    private static final boolean GT_STOP = Boolean.getBoolean("nut.saveGtOnStop");
    private final Shutdown gtStop;
    private Object gtWorld;
    private int gtStopAttempts, gtStopFailures;
    private static final ThreadLocal<Shutdown> SHUTDOWN = new ThreadLocal<>();

    public static final class Shutdown implements AutoCloseable {
        private final Object server;
        private boolean claimed;

        private Shutdown(Object server) {
            this.server = server;
            SHUTDOWN.set(this);
        }

        @Override public void close() {
            SHUTDOWN.remove();
        }
    }

    public static Shutdown shutdown(Object server) {
        if ((!MERGE_SHUTDOWN && !GT_STOP) || server == null || SHUTDOWN.get() != null
                || CURRENT.get() != null || UNLOAD.get() != null) return null;
        return new Shutdown(server);
    }

    public WorldSaveBatch(boolean silent) {
        this(silent, null);
    }

    public WorldSaveBatch(boolean silent, Object server) {
        autoSweep = silent && server != null && previous == null && SHUTDOWN.get() == null
                && UNLOAD.get() == null && Boolean.getBoolean("gtnut.ocSweep");
        Shutdown stop = !silent && server != null ? SHUTDOWN.get() : null;
        boolean closing = stop != null && stop.server == server && !stop.claimed
                && previous == null && UNLOAD.get() == null;
        if (closing) stop.claimed = true;
        merge = silent ? MERGE : closing && MERGE_SHUTDOWN;
        gtStop = closing && GT_STOP ? stop : null;
        // Keep registry/list packing, ticket comparisons and handoff exclusive to silent saves.
        if (HANDOFF != null || RECENT != null) {
            eligible = silent && previous == null && UNLOAD.get() == null;
            if (previous != null) previous.eligible = false;
            if (RECENT != null) RECENT.discard();
        }
        if (HANDOFF != null) {
            RegistryBatch offered = HANDOFF.take(eligible);
            registry = !silent ? null : offered == null ? new RegistryBatch() : offered;
        } else {
            registry = silent && PACK_ITEMS ? new RegistryBatch() : null;
        }
        lists = silent && PACK_LISTS ? new SaveLists() : null;
        ticketFiles = COMPARE_TICKETS && silent && previous == null && UNLOAD.get() == null
                ? new EmptyTicketFiles() : null;
        observation = previous == null && UNLOAD.get() == null ? NutDiagnostics.beginSave(closing) : 0;
        CURRENT.set(this);
    }

    public void expectTickets(Object world) {
        savingWorld = world != null;
        if (ticketFiles != null) ticketWorld = world;
        if (gtStop != null) gtWorld = world;
    }

    /** Called only at the pinned OC housekeeping submission site. Retain the
     * OC executor, per-event submission and original task for every write. */
    public static Future<?> submitOcSweep(ScheduledExecutorService queue, Runnable work) {
        WorldSaveBatch batch = CURRENT.get();
        if (batch == null || !batch.autoSweep || !batch.savingWorld || batch.complete
                || UNLOAD.get() != null || SHUTDOWN.get() != null || !OcFolderSweeps.accepts(queue, work))
            return queue.submit(work);
        if (batch.sweeps == null) batch.sweeps = new OcFolderSweeps();
        return batch.sweeps.submit(queue, work);
    }

    /** At most one comparison in the exact world being saved by the batch. */
    public static EmptyTicketFiles takeTickets(Object world) {
        if (!COMPARE_TICKETS || world == null) return null;
        WorldSaveBatch batch = CURRENT.get();
        if (batch == null || batch.ticketWorld != world || UNLOAD.get() != null) return null;
        batch.ticketWorld = null;
        return batch.ticketFiles;
    }

    public static SaveLists lists() {
        if (!PACK_LISTS) return null;
        WorldSaveBatch batch = CURRENT.get();
        if (batch != null) return batch.lists;
        UnloadScope current = UNLOAD_LISTS ? UNLOAD.get() : null;
        return current == null ? null : current.visible;
    }

    public static RegistryBatch registry() {
        WorldSaveBatch batch = CURRENT.get();
        return batch == null ? null : batch.registry;
    }

    public static RegistryBatch forUnloadGroup() {
        return PACK_UNLOAD ? new RegistryBatch() : null;
    }

    public static boolean unloadSnapshots() { return RECENT != null; }

    /** Called only on the primary thread, after the Bukkit veto point. */
    public static UnloadScope borrowUnload(Object handler, Object info) {
        if (RECENT == null || handler == null || info == null || CURRENT.get() != null
                || UNLOAD.get() != null || SHUTDOWN.get() != null) return null;
        RegistryBatch copy = RECENT.borrowUnload();
        return copy == null ? null : new UnloadScope(copy, handler, info, copy);
    }

    /** Bind only the intended save on the server thread. A nested bulk save,
     * shutdown pass or unrelated world must not inherit the unload group. */
    public static final class UnloadScope implements AutoCloseable {
        private final UnloadScope previous = UNLOAD.get();
        private final Object handler, info;
        private RegistryBatch group;
        private final RegistryBatch borrowed;
        private SaveLists visible;
        private boolean claimed;
        private int depth;

        public UnloadScope(RegistryBatch group, Object handler, Object info) {
            this(group, handler, info, null);
        }

        private UnloadScope(RegistryBatch group, Object handler, Object info, RegistryBatch borrowed) {
            this.borrowed = borrowed;
            this.group = group;
            this.handler = handler;
            this.info = info;
            UNLOAD.set(this);
        }

        public boolean reused() { return borrowed != null && borrowed.reused(); }

        @Override public void close() {
            if (previous == null) UNLOAD.remove();
            else UNLOAD.set(previous);
            if (borrowed != null && !reused()) RECENT.discard();
        }
    }

    /** One exact FML world-data callback. Nested saves temporarily mask the
     * surrounding authorization, including calls with the same handler. */
    public static final class MetadataScope implements AutoCloseable {
        private final UnloadScope owner;
        private final SaveLists previous;

        private MetadataScope(UnloadScope owner, SaveLists lists) {
            this.owner = owner;
            previous = owner.visible;
            owner.depth++;
            owner.visible = lists;
        }

        @Override public void close() {
            owner.visible = previous;
            owner.depth--;
            if (owner.borrowed != null && owner.depth == 0 && owner.claimed) owner.group = null;
        }
    }

    public static MetadataScope enterMetadata(Object handler, Object info) {
        if (!UNLOAD_LISTS && RECENT == null) return null;
        UnloadScope current = UNLOAD.get();
        if (current == null || CURRENT.get() != null || (current.borrowed == null && !UNLOAD_LISTS)) return null;
        if (current.depth == 0 && current.handler == handler && current.info == info
                && current.group != null && !current.claimed) {
            current.claimed = true;
            return new MetadataScope(current, current.borrowed == null ? current.group.unloadLists() : null);
        }
        return new MetadataScope(current, null);
    }

    public static RegistryBatch registry(Object handler, Object info) {
        WorldSaveBatch batch = CURRENT.get();
        if (batch != null) return batch.registry;
        if (!PACK_UNLOAD && RECENT == null) return null;
        UnloadScope current = UNLOAD.get();
        if (current == null || current.handler != handler || current.info != info) return null;
        if (current.borrowed != null) {
            // Only the first outer metadata callback may take this copy.
            if (current.depth != 1 || !current.claimed) return null;
        } else if (!PACK_UNLOAD || (current.depth != 0 && current.visible == null)) return null;
        RegistryBatch result = current.group;
        current.group = null; // at most one matching FML write per actual unload
        return result;
    }

    // Only the outer stopServer save owns the marker, never a normal
    // automatic, explicit, nested, foreign-thread or unload save.
    public static boolean claimGtStop(Object world) {
        if (!GT_STOP || world == null) return false;
        WorldSaveBatch b = CURRENT.get();
        if (b == null || b.gtStop == null || b.gtWorld != world || SHUTDOWN.get() != b.gtStop
                || UNLOAD.get() != null) return false;
        // Consume before iterating. Nested saves inside MOD events cannot
        // inherit this world's stop pass or target a different dimension.
        b.gtWorld = null;
        return true;
    }

    public static void gtStopAttempt(boolean success) {
        WorldSaveBatch b = CURRENT.get();
        if (b != null && b.gtStop != null) {
            ++b.gtStopAttempts;
            if (!success) ++b.gtStopFailures;
        }
    }

    private int energyCellAttempts;

    public static void energyCellAttempt() {
        if (!TIMINGS) return;
        WorldSaveBatch batch = CURRENT.get();
        if (batch != null) ++batch.energyCellAttempts;
    }

    public static void levelSaved(long start) {
        WorldSaveBatch batch = CURRENT.get();
        if (TIMINGS && batch != null) batch.level += now() - start;
    }

    public static void chunksSaved(long start) {
        WorldSaveBatch batch = CURRENT.get();
        if (TIMINGS && batch != null) batch.chunkProvider += now() - start;
    }

    public static void fmlSaved(long start) {
        WorldSaveBatch batch = CURRENT.get();
        if (TIMINGS && batch != null) batch.fml += now() - start;
    }

    public static long now() {
        return TIMINGS ? System.nanoTime() : 0L;
    }

    public static void playersSaved(long start) {
        if (TIMINGS) LOG.info(String.format(Locale.ROOT, "[NutSave] playersMs=%.3f", (now() - start) / 1e6));
    }

    public void worldSaved(int dimension, long start, long afterChunks) {
        long end = now();
        chunks += afterChunks - start;
        events += end - afterChunks;
        if (++worlds == 1 || end - start > slowest) {
            slowest = end - start;
            slowestDimension = dimension;
        }
    }

    public void save(WorldConfig wrapper) {
        if (wrapper == null) return;
        ++requests;
        if (merge) {
            // Different worlds share the backing YAML. Keep first-seen order and flush the
            // live object after the final WorldSaveEvent, including changes by listeners.
            ConfigBase base = wrapper.baseConfig;
            if (seen.put(base, Boolean.TRUE) == null) pending.add(base);
        } else {
            long start = now();
            ++attempts;
            wrapper.save();
            configs += now() - start;
        }
    }

    public void complete() {
        complete = true;
    }

    @Override
    public void close() {
        ticketWorld = null;
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
        // Also flush earlier worlds when a later chunk save or listener throws.
        long start = now();
        boolean finished = false;
        long end;
        try {
            for (ConfigBase base : pending) {
                ++attempts;
                base.save();
            }
            if (complete && eligible) {
                if (HANDOFF != null) HANDOFF.publish(registry);
                if (RECENT != null) RECENT.publish(registry);
            }
            finished = complete && gtStopFailures == 0;
        } finally {
            end = now();
            if (observation != 0) {
                NutDiagnostics.endSave(observation, finished, TIMINGS ? end - started : -1,
                        worlds, gtStop == null ? -1 : gtStopFailures,
                        sweeps == null ? -1 : sweeps.requests(), sweeps == null ? -1 : sweeps.folded());
            }
        }
        if (!TIMINGS) return;
        if (merge) configs += end - start;
        LOG.info(String.format(Locale.ROOT,
                "[NutSave] merged=%s complete=%s worlds=%d chunksMs=%.3f eventsMs=%.3f configMs=%.3f "
                + "requests=%d attempts=%d slowestDim=%s slowestMs=%.3f worldPassMs=%.3f "
                + "levelMs=%.3f fmlMs=%.3f chunkProviderMs=%.3f otherWorldMs=%.3f %s",
                merge, complete && gtStopFailures == 0, worlds, chunks / 1e6, events / 1e6, configs / 1e6, requests, attempts,
                worlds == 0 ? "-" : Integer.toString(slowestDimension), slowest / 1e6, (end - started) / 1e6,
                level / 1e6, fml / 1e6, chunkProvider / 1e6, (chunks - level - chunkProvider) / 1e6,
                ParallelGzip.stats() + (registry == null ? "" : " " + registry.stats())
                        + (lists == null ? "" : lists.stats())
                        + (ticketFiles == null ? "" : ticketFiles.stats())
                        + " aeExtraAttempts=" + energyCellAttempts
                        + (sweeps == null ? "" : sweeps.stats())
                        + (gtStop == null ? "" : " gtStopAttempts=" + gtStopAttempts
                                + " gtStopFailures=" + gtStopFailures)));
    }
}
