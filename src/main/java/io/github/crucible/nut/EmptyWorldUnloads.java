package io.github.crucible.nut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Main-thread scheduling for the last-chunk path only. No unload event has
 * fired yet. A busy writer is a hint to try again, never proof that a world
 * has been saved. The eventual synchronous unload still owns the full flush.
 */
public abstract class EmptyWorldUnloads<W> {
    private static final class Request<W> {
        final int id;
        final W world;
        final long start = System.nanoTime();
        int ticks;

        Request(int id, W world) {
            this.id = id;
            this.world = world;
        }
    }

    private final Map<Integer, Request<W>> pending = new LinkedHashMap<>();
    private final int limit;
    private final int perTick;

    protected EmptyWorldUnloads(int ticks, int perTick) {
        limit = Math.max(0, Math.min(1200, ticks));
        this.perTick = perTick <= 0 ? Integer.MAX_VALUE : perTick;
    }

    public final boolean enabled() { return limit > 0; }

    public final void request(int id, W world) {
        Request<W> previous = pending.get(id);
        if (previous == null || previous.world != world) pending.put(id, new Request<>(id, world));
    }

    public final void cancel(int id) { pending.remove(id); }

    protected abstract boolean stillEmpty(int id, W world);
    protected abstract boolean canWait(W world);
    protected abstract boolean busy();
    protected abstract boolean unload(W world);
    protected abstract void report(int id, String action, int ticks, long elapsedMs, long unloadMs);

    public final void tick() {
        if (pending.isEmpty()) return;
        int attempts = 0;
        // Bukkit callbacks may change another world, request it again, or
        // hotload a new instance with the same id. Never consume a new request.
        for (Request<W> request : new ArrayList<>(pending.values())) {
            int id = request.id;
            if (pending.get(id) != request) continue;
            W world = request.world;
            if (!stillEmpty(id, world)) {
                pending.remove(id, request);
                report(id, "cancel", request.ticks, elapsed(request.start), 0);
                continue;
            }
            // A whole group can become ready on the same tick. Spread their
            // individual blocking saves in insertion order. Do not extend
            // the deadline or throttle explicit requests and shutdown.
            boolean full = attempts >= perTick;
            boolean defer = enabled() && canWait(world) && (full || busy());
            if (defer && request.ticks < limit) {
                if (request.ticks++ == 0) report(id, full ? "spread" : "defer", 0, elapsed(request.start), 0);
                continue;
            }
            if (!pending.remove(id, request)) continue;
            ++attempts;
            long begin = System.nanoTime();
            boolean done = unload(world);
            report(id, !done ? "declined" : defer ? "limit" : "unload",
                    request.ticks, elapsed(request.start), elapsed(begin));
        }
    }

    private static long elapsed(long start) { return (System.nanoTime() - start) / 1000000L; }
}
