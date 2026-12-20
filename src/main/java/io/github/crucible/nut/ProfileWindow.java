package io.github.crucible.nut;

import java.util.Arrays;
import java.util.function.Consumer;

/** Single writer. Only strings and numeric data may cross the publication boundary. */
final class ProfileWindow {
    final Dimensions worlds;
    final Samples types, locations, listeners;
    private final int listenerStride;
    private final long[] tileChecks;
    final TileQueries queries;
    final WorldLinks links;
    final ServerEvents server;
    final TickPeaks peaks;
    long listenerCalls, listenerSamples, listenerNanos;
    long calls, updates, samples, sampledNs, incomplete, totalWorldNs, totalTileNs;
    private final long[] phases = new long[4];
    private boolean detailed;
    private final ParallelEstimate all, worldTick, tiles;
    int tickCount, lastTick, number, discarded;

    ProfileWindow(int dimensions, int machines, int coordinates) {
        this(dimensions, machines, coordinates, false);
    }

    ProfileWindow(int dimensions, int machines, int coordinates, boolean estimate) {
        this(dimensions, machines, coordinates, estimate, 0);
    }

    ProfileWindow(int dimensions, int machines, int coordinates, boolean estimate, int listenerStride) {
        this(dimensions, machines, coordinates, estimate, listenerStride, false);
    }

    ProfileWindow(int dimensions, int machines, int coordinates, boolean estimate, int listenerStride, boolean checks) {
        server = Boolean.getBoolean("nut.profileServerEvents") ? new ServerEvents() : null;
        int cadence = Integer.getInteger("nut.tickReport", 0);
        peaks = Boolean.getBoolean("nut.profilePeaks") && Boolean.getBoolean("nut.profilePhases")
                && cadence >= 100 && cadence <= 12000 && cadence == Integer.getInteger("nut.profileTicks", 0)
                ? new TickPeaks() : null;
        queries = Boolean.getBoolean("nut.profileQueries") ? new TileQueries(machines) : null;
        links = estimate && queries != null && Boolean.getBoolean("nut.profileLinks") ? new WorldLinks() : null;
        tileChecks = checks ? new long[TileChecks.SIZE] : null;
        this.listenerStride = listenerStride;
        listeners = listenerStride == 0 ? null : new Samples(1024);
        all = estimate ? new ParallelEstimate() : null;
        worldTick = estimate ? new ParallelEstimate() : null;
        tiles = estimate ? new ParallelEstimate() : null;
        worlds = new Dimensions(dimensions, checks);
        types = new Samples(machines);
        locations = new Samples(coordinates);
    }

    void world(int id, long nanos, long tileNs, long tiles, long[] costs) {
        world(id, nanos, tileNs, tiles, costs, null);
    }

    void world(int id, long nanos, long tileNs, long tiles, long[] costs, long[] checks) {
        calls++;
        if (checks != null) TileChecks.sum(tileChecks, 0, checks);
        updates += tiles;
        totalWorldNs += nanos;
        totalTileNs += tileNs;
        if (costs != null) {
            detailed = true;
            for (int j = 0; j < 4; j++) phases[j] += costs[j];
            if (all != null) {
                all.add(nanos);
                worldTick.add(costs[TickProfile.WORLD]);
                this.tiles.add(tileNs);
            }
        }
        if (peaks != null) peaks.world(id, nanos, tileNs, tiles, costs);
        worlds.record(id, nanos, tileNs, tiles, costs, checks);
    }

    void endTick() {
        if (all != null) {
            all.endTick();
            worldTick.endTick();
            tiles.endTick();
        }
    }

    private String estimates() {
        if (!detailed || all == null) return "";
        return all.stats("world") + worldTick.stats("tick") + tiles.stats("tile");
    }

    private String detail(long[] costs, int offset) {
        if (!detailed) return "";
        return " forgeNs=" + costs[offset] + " tickNs=" + costs[offset + 1]
                + " entityNs=" + costs[offset + 2] + " trackerNs=" + costs[offset + 3];
    }

    void sample(String name, int meta, int dim, int x, int y, int z, long time) {
        samples++;
        sampledNs += time;
        int type = types.record(name, meta, 0, 0, 0, 0, time);
        if (queries != null) queries.commit(type);
        locations.record(name, meta, dim, x, y, z, time);
        if (peaks != null) peaks.tile(name, meta, dim, x, y, z, time);
    }

    void listener(String name, boolean end, long nanos) {
        listenerSamples++;
        listenerNanos += nanos;
        listeners.record(name, end ? 1 : 0, 0, 0, 0, 0, nanos);
    }

    private String listenerStats() {
        return listeners == null ? "" : " listenerStride=" + listenerStride + " listenerCalls=" + listenerCalls
                + " listenerSamples=" + listenerSamples + " listenerNs=" + listenerNanos
                + " listenerOverflow=" + listeners.missed;
    }

    void publish(Consumer<String> sink, int limit, int stride) {
        String tag = "[NutProfile] window=" + number;
        sink.accept(tag + " ticks=" + tickCount + " lastTick=" + lastTick + " stride=" + stride
                + " worlds=" + calls + " updates=" + updates + " samples=" + samples
                + " sampledNs=" + sampledNs + " incomplete=" + incomplete
                + " droppedWindows=" + discarded + " overflowWorlds=" + worlds.missed
                + " overflowTypes=" + types.missed + " overflowPositions=" + locations.missed
                + " worldNs=" + totalWorldNs + " tileNs=" + totalTileNs + detail(phases, 0) + estimates() + listenerStats()
                + TileChecks.stats(tileChecks, 0) + (queries == null ? "" : queries.stats(-1))
                + (server == null ? "" : server.totals()) + (peaks == null ? "" : peaks.totals()));
        for (int i : worlds.top(limit)) {
            if (i < 0) break;
            sink.accept(tag + " dim=" + worlds.ids[i] + " calls=" + worlds.count[i]
                    + " worldNs=" + worlds.total[i] + " peakNs=" + worlds.peak[i]
                    + " tileNs=" + worlds.tileTime[i] + " updates=" + worlds.updates[i] + detail(worlds.phases, 4 * i)
                    + TileChecks.stats(worlds.checks, i));
        }
        types.publish(tag, sink, limit, false, queries);
        locations.publish(tag, sink, limit, true, null);
        if (links != null) links.publish(sink, number, worlds);
        if (server != null) server.publish(sink, number, limit);
        if (peaks != null) peaks.publish(sink, number, lastTick - tickCount);
        if (listeners != null) for (int i : listeners.top(limit)) {
            if (i < 0) break;
            sink.accept("[NutListener] window=" + number + " phase=" + (listeners.metas[i] == 1 ? "END" : "START")
                    + " method=" + listeners.names[i] + " samples=" + listeners.count[i]
                    + " sampledNs=" + listeners.total[i] + " peakNs=" + listeners.peak[i]);
        }
    }

    void clear() {
        calls = updates = samples = sampledNs = incomplete = 0;
        totalWorldNs = totalTileNs = 0;
        if (tileChecks != null) Arrays.fill(tileChecks, 0L);
        if (queries != null) queries.clear();
        if (links != null) links.clear();
        if (server != null) server.clear();
        if (peaks != null) peaks.clear();
        detailed = false;
        Arrays.fill(phases, 0);
        if (all != null) {
            all.clear();
            worldTick.clear();
            tiles.clear();
        }
        tickCount = 0;
        worlds.clear();
        types.clear();
        locations.clear();
        listenerCalls = listenerSamples = listenerNanos = 0;
        if (listeners != null) listeners.clear();
    }

    // Fixed half-full linear probing. At capacity, existing keys still count.
    // Unknown keys go into explicit overflow counters and are never conflated.
    private abstract static class Ranking {
        final int[] index;
        final long[] count, total, peak;
        int size;
        long missed;

        Ranking(int capacity) {
            if (capacity < 1 || capacity > 65536 || Integer.bitCount(capacity) != 1)
                throw new IllegalArgumentException("Expected power of two capacity");
            index = new int[capacity * 2];
            count = new long[capacity];
            total = new long[capacity];
            peak = new long[capacity];
        }

        final int slot(int hash) {
            int mixed = hash * 0x9E3779B9;
            return (mixed ^ (mixed >>> 16)) & (index.length - 1);
        }

        final int insert(int slot) {
            if (size == count.length) {
                missed++;
                return -1;
            }
            int i = size++;
            index[slot] = i + 1;
            count[i] = total[i] = peak[i] = 0;
            return i;
        }

        final void add(int i, long nanos) {
            count[i]++;
            total[i] += nanos;
            if (nanos > peak[i]) peak[i] = nanos;
        }

        final void clear() {
            if (size != 0) Arrays.fill(index, 0);
            missed = size = 0;
        }

        final int[] top(int limit) {
            int[] best = new int[Math.min(limit, size)];
            Arrays.fill(best, -1);
            for (int i = 0; i < size; i++) {
                int j = best.length;
                while (j > 0 && (best[j - 1] < 0 || total[i] > total[best[j - 1]])) --j;
                if (j == best.length) continue;
                System.arraycopy(best, j, best, j + 1, best.length - j - 1);
                best[j] = i;
            }
            return best;
        }
    }

    static final class Dimensions extends Ranking {
        final int[] ids;
        final long[] tileTime, updates, phases, checks;

        Dimensions(int capacity, boolean inspect) {
            super(capacity);
            checks = inspect ? new long[TileChecks.SIZE * capacity] : null;
            ids = new int[capacity];
            phases = new long[4 * capacity];
            tileTime = new long[capacity];
            updates = new long[capacity];
        }

        void record(int id, long nanos, long tileNs, long tiles, long[] costs, long[] decisions) {
            int p = slot(id);
            int i;
            while ((i = index[p] - 1) >= 0 && ids[i] != id) p = (p + 1) & (index.length - 1);
            if (i < 0) {
                i = insert(p);
                if (i < 0) return;
                ids[i] = id;
                tileTime[i] = updates[i] = 0;
                if (checks != null) Arrays.fill(checks, i * TileChecks.SIZE, (i + 1) * TileChecks.SIZE, 0L);
                if (costs != null) Arrays.fill(phases, 4 * i, 4 * i + 4, 0);
            }
            add(i, nanos);
            if (costs != null)
                for (int j = 0; j < 4; ++j) phases[4 * i + j] += costs[j];
            if (decisions != null) TileChecks.sum(checks, i, decisions);
            tileTime[i] += tileNs;
            updates[i] += tiles;
        }
    }

    static final class Samples extends Ranking {
        final String[] names;
        final int[] metas, dims, xs, ys, zs;

        Samples(int capacity) {
            super(capacity);
            names = new String[capacity];
            metas = new int[capacity];
            dims = new int[capacity];
            xs = new int[capacity];
            ys = new int[capacity];
            zs = new int[capacity];
        }

        int record(String name, int meta, int dim, int x, int y, int z, long nanos) {
            int h = ((name.hashCode() * 31 + meta) * 31 + dim) * 31 + y;
            int p = slot((h * 19349663 ^ x * 73856093) ^ z * 83492791);
            int i;
            while ((i = index[p] - 1) >= 0 && (metas[i] != meta || dims[i] != dim
                    || xs[i] != x || ys[i] != y || zs[i] != z || !names[i].equals(name)))
                p = (p + 1) & (index.length - 1);
            if (i < 0) {
                i = insert(p);
                if (i < 0) return -1;
                names[i] = name;
                metas[i] = meta;
                dims[i] = dim;
                xs[i] = x;
                ys[i] = y;
                zs[i] = z;
            }
            add(i, nanos);
            return i;
        }

        void publish(String tag, Consumer<String> sink, int limit, boolean positions, TileQueries queries) {
            for (int i : top(limit)) {
                if (i < 0) break;
                sink.accept(tag + (positions ? " at=" + dims[i] + "," + xs[i] + "," + ys[i] + "," + zs[i] : "")
                        + " type=" + names[i] + " meta=" + metas[i] + " samples=" + count[i]
                        + " sampledNs=" + total[i] + " peakNs=" + peak[i] + (queries == null ? "" : queries.stats(i)));
            }
        }
    }
}
