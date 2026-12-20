package io.github.crucible.nut;

import java.util.function.Consumer;

/**
 * Four longest ordinary ticks and one longest scheduled save per profile window.
 * The server thread rotates preallocated records. Only the diagnostic reporter
 * formats them. None of the records refer to games, players or world objects.
 */
final class TickPeaks {
    static final int LIMIT = 4;
    private final Entry[] top = new Entry[LIMIT + 1];
    private Entry current = new Entry();
    private boolean open;

    private static final class Entry {
        int position, dimension, tileDimension, meta, x, y, z, handlerDimension;
        long startMs, endMs, startLag, endLag, nanos;
        long pre, post, worlds, tiles, updates, forge, worldTicks, entities, trackers;
        long largestWorld, largestTile, largestHandler;
        String type, handler;
        boolean server, end;

        void clear() {
            position = dimension = tileDimension = x = y = z = handlerDimension = 0;
            meta = -1;
            startMs = endMs = startLag = endLag = nanos = 0;
            pre = post = worlds = tiles = updates = forge = worldTicks = entities = trackers = 0;
            largestWorld = largestTile = largestHandler = 0;
            type = handler = null;
            server = end = false;
        }

        void publish(Consumer<String> sink, int window, int index, int tickBase) {
            if (position == 0) return;
            String label = index == LIMIT ? "save" : "ordinary";
            int rank = index == LIMIT ? 1 : index + 1;
            String tile = type == null ? "" : " tileType=" + type + " meta=" + meta + " tileDim=" + tileDimension
                    + " x=" + x + " y=" + y + " z=" + z;
            String callback = handler == null ? "" : " handler=" + handler + " scope=" + (server ? "server" : "world")
                    + " phase=" + (end ? "END" : "START") + (server ? "" : " handlerDim=" + handlerDimension);
            sink.accept("[NutPeak] window=" + window + " kind=" + label + " rank=" + rank
                    + " tick=" + (tickBase + position) + " ns=" + nanos + " startMs=" + startMs + " endMs=" + endMs
                    + " startLagNs=" + startLag + " endLagNs=" + endLag + " preNs=" + pre + " postNs=" + post
                    + " worldNs=" + worlds + " forgeNs=" + forge + " tickNs=" + worldTicks
                    + " entityNs=" + entities + " trackerNs=" + trackers + " tileNs=" + tiles + " updates=" + updates
                    + " worldPeakNs=" + largestWorld + " dim=" + dimension + " samplePeakNs=" + largestTile + tile
                    + " handlerPeakNs=" + largestHandler + callback);
        }
    }

    TickPeaks() {
        for (int i = 0; i < top.length; ++i) top[i] = new Entry();
        clear();
    }

    void clear() {
        for (Entry entry : top) entry.clear();
        current.clear();
        open = false;
    }

    // The monotonic start precedes the wall-clock observation. Measure the
    // full bracket, so a pause between the two cannot be silently ignored.
    void begin(long wallMs, long lagNs) {
        current.clear();
        current.startMs = wallMs;
        current.startLag = lagNs;
        open = true;
    }

    void world(int id, long nanos, long tileNs, long updates, long[] phases) {
        if (!open) return;
        current.worlds += nanos;
        current.tiles += tileNs;
        current.updates += updates;
        if (phases != null) {
            current.forge += phases[TickProfile.FORGE];
            current.worldTicks += phases[TickProfile.WORLD];
            current.entities += phases[TickProfile.ENTITIES];
            current.trackers += phases[TickProfile.TRACKER];
        }
        if (nanos > current.largestWorld) {
            current.largestWorld = nanos;
            current.dimension = id;
        }
    }

    void tile(String type, int meta, int dimension, int x, int y, int z, long nanos) {
        if (!open || nanos <= current.largestTile) return;
        current.largestTile = nanos;
        current.type = type;
        current.meta = meta;
        current.tileDimension = dimension;
        current.x = x;
        current.y = y;
        current.z = z;
    }

    void dispatch(boolean end, long nanos) {
        if (!open) return;
        if (end) current.post += nanos;
        else current.pre += nanos;
    }

    void listener(String name, boolean server, boolean end, int dimension, long nanos) {
        if (!open || nanos <= current.largestHandler) return;
        current.largestHandler = nanos;
        current.handler = name;
        current.server = server;
        current.end = end;
        current.handlerDimension = dimension;
    }

    void finish(int position, long nanos, boolean save, long wallMs, long lagNs) {
        if (!open) return;
        open = false;
        int last = save ? LIMIT : LIMIT - 1;
        if (top[last].position != 0 && top[last].nanos >= nanos) return;
        Entry spare = top[last];
        int i = last;
        if (!save) {
            while (i > 0 && (top[i - 1].position == 0 || top[i - 1].nanos < nanos)) {
                top[i] = top[i - 1];
                --i;
            }
        }
        current.position = position;
        current.nanos = nanos;
        current.endMs = wallMs;
        current.endLag = lagNs;
        top[i] = current;
        current = spare;
    }

    void publish(Consumer<String> sink, int number, int tickBase) {
        for (int i = 0; i < top.length; ++i) top[i].publish(sink, number, i, tickBase);
    }
}
