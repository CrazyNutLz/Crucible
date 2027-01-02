package io.github.crucible.nut;

import java.util.HashMap;
import java.util.Map;

/** Server thread only. No world, player, chunk or tile references. */
final class ChurnWindow {
    private static final int SIZE = 60, LIMIT = 4096;
    private final Map<Long, Hit> seen = new HashMap<>();
    private int age, elapsed, streak, peak, busy;
    private long suspect, total, previous;
    private Long key, winner;
    private boolean reload, overflow;
    private static final class Hit {
        int out = -100, count, last = -100;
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
            reload = true;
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
        if (reload) {
            long near = Math.max(previous, cost);
            if (near >= 40000000L) busy++;
            suspect += near;
        }
        previous = reload ? 0 : cost;
        reload = false;
        age++;
        if (++elapsed < SIZE) return false;
        boolean hot = peak >= 8 && busy >= 6 && total >= SIZE * 40000000L
                && suspect >= SIZE * 15000000L;
        streak = hot ? (winner.equals(key) ? streak + 1 : 1) : 0;
        key = hot ? winner : null;
        clearWindow();
        return streak >= 3;
    }

    private void clearWindow() {
        seen.clear();
        elapsed = peak = busy = age = 0;
        suspect = total = previous = 0;
        reload = overflow = false;
        winner = null;
    }

    void reset() { clearWindow(); streak = 0; key = null; }
}