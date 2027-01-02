package io.github.crucible.nut;

import java.util.HashMap;
import java.util.Map;

/** Server thread only. No world, player, chunk or tile references. */
final class ChurnWindow {
    private static final int SIZE = 60, LIMIT = 4096;
    private final Map<Long, Hit> seen = new HashMap<>();
    long score;
    private int age, streak, peak;
    private Hit hits;
    private long total, previous;
    private Long key, winner;
    private boolean overflow;
    private static final class Hit {
        int out = -100, count, last = -100, busy;
        long cost;
        Hit next;
    }

    void event(long pos, boolean load) {
        if (overflow) return;
        Hit hit = seen.get(pos);
        if (hit == null) {
            if (load) return;
            if (seen.size() >= LIMIT) { overflow = true; return; }
            seen.put(pos, hit = new Hit());
        }
        if (!load) { hit.out = age; return; }
        if (age - hit.out <= 6 && hit.last != age) {
            hit.next = hits;
            hits = hit;
            hit.last = age;
            if (++hit.count > peak) { peak = hit.count; winner = pos; }
        }
        hit.out = -100;
    }

    boolean step(long nanos, boolean vacant) {
        if (!vacant || overflow || nanos < 0) { reset(); return false; }
        // Winsorise individual samples. An isolated GC or save cannot arm this detector.
        long cost = Math.min(nanos, 250000000L);
        total += cost;
        for (Hit h=hits; h!=null; h=h.next) {
            long near = Math.max(previous, cost);
            if (near >= 40000000L) h.busy++;
            h.cost += near;
        }
        previous = hits != null ? 0 : cost;
        hits = null;
        if (++age < SIZE) return false;
        Hit top = seen.get(winner);
        boolean hot = peak >= 8 && top.busy >= 6 && total >= SIZE * 40000000L
                && top.cost >= SIZE * 15000000L;
        streak = hot ? (winner.equals(key) ? streak + 1 : 1) : 0;
        key = hot ? winner : null;
        score = streak >= 3 ? top.cost : 0;
        clearWindow();
        return streak >= 3;
    }

    private void clearWindow() {
        seen.clear();
        peak = age = 0;
        total = previous = 0;
        hits = null;
        overflow = false;
        winner = null;
    }

    void reset() { clearWindow(); score=0; streak = 0; key = null; }
}