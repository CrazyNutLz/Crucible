package io.github.crucible.nut;

import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Direct requests observed inside a world tick. Counts are directional, not
 * proof that the target exists, that a write occurred or that other worlds
 * are independent. Shared mod state need not call any of these methods.
 */
final class WorldLinks {
    static final int LOOKUP = 0, BLOCK = 1, DATA = 2, TILE = 3;
    private static final int WIDTH = 4;
    private static final int CAPACITY = 256;
    private final int[] index = new int[CAPACITY * 2];
    private final int[] source = new int[CAPACITY], target = new int[CAPACITY];
    private final long[] counts = new long[CAPACITY * WIDTH];
    private final long[] local = new long[WIDTH], unknown = new long[WIDTH], overflow = new long[WIDTH];
    private int size;
    private long requests;

    void observe(int from, int to, int kind, boolean known) {
        requests++;
        if (!known) {
            unknown[kind]++;
        } else if (from == to) {
            local[kind]++;
        } else {
            int hash = from * 0x9E3779B9 + Integer.rotateLeft(to * 0x85ebca6b, 16);
            int slot = (hash ^ (hash >>> 16)) & (index.length - 1);
            int row;
            while ((row = index[slot] - 1) >= 0 && (source[row] != from || target[row] != to))
                slot = (slot + 1) & (index.length - 1);
            if (row < 0) {
                if (size == CAPACITY) {
                    overflow[kind]++;
                    return;
                }
                row = size++;
                source[row] = from;
                target[row] = to;
                index[slot] = row + 1;
            }
            counts[row * WIDTH + kind]++;
        }
    }

    private static String fields(long[] values, int start) {
        return values[start] + "," + values[start + 1] + "," + values[start + 2] + "," + values[start + 3];
    }

    void publish(Consumer<String> sink, int window, ProfileWindow.Dimensions dimensions) {
        String tag = "[NutLink] window=" + window;
        sink.accept(tag + " worlds=" + dimensions.size + " pairs=" + size + " requests=" + requests
                + " local=" + fields(local, 0)
                + " unknown=" + fields(unknown, 0) + " overflow=" + fields(overflow, 0));
        for (int i = 0; i < dimensions.size; i++) {
            sink.accept(tag + " dim=" + dimensions.ids[i] + " calls=" + dimensions.count[i]
                    + " worldNs=" + dimensions.total[i] + " tileNs=" + dimensions.tileTime[i]
                    + " tickNs=" + dimensions.phases[i * 4 + TickProfile.WORLD]);
        }
        for (int i = 0; i < size; i++) {
            sink.accept(tag + " source=" + source[i] + " target=" + target[i] + " reads=" + fields(counts, i * WIDTH));
        }
    }

    void clear() {
        Arrays.fill(index, 0);
        Arrays.fill(local, 0);
        Arrays.fill(unknown, 0);
        Arrays.fill(overflow, 0);
        Arrays.fill(counts, 0, size * WIDTH, 0L);
        size = 0;
        requests = 0;
    }
}
