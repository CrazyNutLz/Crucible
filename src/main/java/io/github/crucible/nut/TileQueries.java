package io.github.crucible.nut;

import java.util.Arrays;

/**
 * Diagnostic observations of existing calls, never extra world or index reads.
 * One row for all main-thread lookups inside a world tick, one per sampled
 * machine type, and one temporary row for the current callback. No references
 * to chunks, tiles, their classes or worlds are retained.
 */
public final class TileQueries {
    public static final int FIRST = 0, RECENT = 1, TABLE = 2, EMPTY = 3, ABSENT = 4;
    public static final int BLOCK = 5, DATA = 6, TILE = 7;
    public static final int LOCAL = 8;
    private static final int CROSS = 9, WIDTH = 10;
    private static final String[] KEYS = {
            "qFirst", "qRecent", "qTable", "qEmpty", "qAbsent", "qBlock", "qData", "qTile", "qLocal", "qCross"
    };

    private final long[] counts;
    private final int scratch;

    TileQueries(int types) {
        scratch = (types + 1) * WIDTH;
        counts = new long[scratch + WIDTH];
    }

    void begin() {
        Arrays.fill(counts, scratch, counts.length, 0L);
    }

    void observe(int kind, boolean sampled, boolean cross) {
        counts[kind]++;
        if (sampled) {
            counts[scratch + kind]++;
            if (cross) counts[scratch + CROSS]++;
        }
    }

    void commit(int type) {
        if (type < 0) return; // Type overflow is reported separately.
        int offset = (type + 1) * WIDTH;
        for (int i = 0; i < WIDTH; ++i) counts[offset + i] += counts[scratch + i];
    }

    String stats(int type) {
        StringBuilder text = new StringBuilder();
        int offset = (type + 1) * WIDTH;
        // Only a sampled callback has a machine position for comparison.
        for (int i = 0; i < (type < 0 ? CROSS : WIDTH); ++i)
            text.append(' ').append(KEYS[i]).append('=').append(counts[offset + i]);
        return text.toString();
    }

    void clear() {
        Arrays.fill(counts, 0L);
    }
}
