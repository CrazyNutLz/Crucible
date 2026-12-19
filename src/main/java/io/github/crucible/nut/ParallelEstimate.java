package io.github.crucible.nut;

import java.util.Arrays;

/**
 * Counterfactual timings only. No work is dispatched. Each world contributes
 * one indivisible duration. A barrier at each tick discards any idle capacity.
 */
final class ParallelEstimate {
    private final long[] loads = new long[4];
    private long sum, largest;
    private long floor2, floor4, floor8, replay4;

    void add(long duration) {
        if (duration == 0) return;
        sum += duration;
        largest = Math.max(largest, duration);
        int next = 0;
        for (int i = 1; i < loads.length; ++i) if (loads[i] < loads[next]) next = i;
        loads[next] += duration;
    }

    void endTick() {
        // No schedule beats both the largest job and the mean work per lane.
        floor2 += Math.max(largest, (sum + 1) / 2);
        floor4 += Math.max(largest, (sum + 3) / 4);
        floor8 += Math.max(largest, (sum + 7) / 8);
        replay4 += Math.max(Math.max(loads[0], loads[1]), Math.max(loads[2], loads[3]));
        resetTick();
    }

    private void resetTick() {
        sum = largest = 0;
        Arrays.fill(loads, 0);
    }

    void clear() {
        resetTick();
        floor2 = floor4 = floor8 = replay4 = 0;
    }

    String stats(String key) {
        return " " + key + "Floor2Ns=" + floor2 + " " + key + "Floor4Ns=" + floor4
                + " " + key + "Floor8Ns=" + floor8 + " " + key + "Replay4Ns=" + replay4;
    }
}
