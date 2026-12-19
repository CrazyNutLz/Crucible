package io.github.crucible.nut;

import java.util.Arrays;

/**
 * Diagnostic only. Account for the original tile loop's decisions, including
 * entries rejected before updateEntity. No tile or world references are kept.
 */
public final class TileChecks {
    public static final int EMPTY = 0, INVALID = 1, NO_WORLD = 2, POLICY = 3, BLOCK = 4;
    private static final int ADMITTED = 5, VISITED = 6, LIMIT = 7, SAMPLES = 8, DURATION = 9;
    static final int SIZE = 10;
    private static final String[] KEYS = {"teNull", "teInvalid", "teNoWorld", "tePolicy", "teMissing",
            "teAdmitted", "teVisited", "teLimited", "teCheckSamples", "teCheckNs"};

    final long[] counts = new long[SIZE];
    private final int stride;
    private int random = 0xd192ed03, left, selection;
    private boolean timing;
    private long start;

    TileChecks(int stride) {
        this.stride = stride;
    }

    void reset() {
        Arrays.fill(counts, 0);
        timing = false;
        // Groups span worlds and report windows to avoid bias towards the
        // first few entries of short lists. Use a separate diagnostic RNG.
    }

    void begin() {
        counts[VISITED]++;
        if (left == 0) {
            random ^= random << 13;
            random ^= random >>> 17;
            random ^= random << 5;
            left = stride;
            selection = random & (stride - 1);
        }
        timing = --left == selection;
        if (timing) start = System.nanoTime();
    }

    void decision(boolean result, int step) {
        // The last condition is the existing blockExists test.
        if (result && step != BLOCK) return;
        if (timing) {
            counts[DURATION] += System.nanoTime() - start;
            counts[SAMPLES]++;
            timing = false;
        }
        counts[result ? ADMITTED : step]++;
    }

    void limited() {
        counts[LIMIT]++;
    }

    static void sum(long[] totals, int slot, long[] data) {
        for (int i = 0; i < SIZE; ++i) totals[slot * SIZE + i] += data[i];
    }

    static String stats(long[] values, int slot) {
        if (values == null) return "";
        StringBuilder text = new StringBuilder(160);
        for (int i = 0; i < SIZE; ++i)
            text.append(' ').append(KEYS[i]).append('=').append(values[slot * SIZE + i]);
        return text.toString();
    }
}
