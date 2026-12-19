package io.github.crucible.nut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Main-thread scheduling for the last-chunk path only. No unload event has
 * fired yet. A busy writer is a hint to try again, never proof that a world
 * has been saved. The eventual synchronous unload still owns the full flush.
 */
public abstract class EmptyWorldUnloads<W, B> {
    // Only requests from the same world tick share preparation. No group
    // contains a list of worlds or a reference to any completed request.
    private static final class Group<B> {
        int size;
        B batch;
    }

    private static final class Request<W, B> {
        final int id;
        final W world;
        final Group<B> group;
        final long start = System.nanoTime();
        int ticks;
        boolean forgeJoined;

        Request(int id, W world, Group<B> group) {
            this.id = id;
            this.world = world;
            this.group = group;
            ++group.size;
        }
    }

    private final Map<Integer, Request<W, B>> pending = new LinkedHashMap<>();
    private Group<B> collecting;
    private Request<W, B> active;
    private final int limit;
    private final int perTick;
    private final boolean paceExpired;

    protected EmptyWorldUnloads(int ticks, int perTick) {
        this(ticks, perTick, Boolean.getBoolean("nut.paceExpiredUnloads"));
    }

    protected EmptyWorldUnloads(int ticks, int perTick, boolean paceExpired) {
        this.paceExpired = paceExpired && perTick > 0;
        limit = Math.max(0, Math.min(1200, ticks));
        this.perTick = perTick <= 0 ? Integer.MAX_VALUE : perTick;
    }

    public final boolean enabled() { return limit > 0; }

    public final void request(int id, W world) {
        Request<W, B> previous = pending.get(id);
        if (previous != null && previous.world == world) return;
        if (collecting == null) collecting = new Group<>();
        pending.put(id, new Request<>(id, world, collecting));
    }

    public final void cancel(int id) { pending.remove(id); }

    /**
     * A later Forge queue request can join a last-chunk request which
     * already waited a tick. Never create a request, extend its lifetime
     * or convert a standalone or reentrant explicit unload to an auto one.
     */
    public final boolean joinForge(int id, W world) {
        Request<W, B> request = pending.get(id);
        if (!enabled() || request == null || request.ticks == 0 || world == null || request.world != world
                || active != null || !stillEmpty(id, world) || !canWait(world)) return false;
        if (!request.forgeJoined) {
            request.forgeJoined = true;
            report(id, "joinForge", request.ticks, elapsed(request.start), 0);
        }
        return true;
    }

    // Bukkit listeners run synchronously and can make the original empty
    // world check stale. Scope the recheck to this exact automatic unload.
    // Explicit calls on other worlds and ordinary shutdown have no guard.
    public final boolean mayDetach(W world) {
        Request<W, B> current = active;
        return current == null || current.world != world
                || (stillEmpty(current.id, world) && !reading(world));
    }

    protected abstract boolean stillEmpty(int id, W world);
    protected abstract boolean canWait(W world);
    protected abstract boolean busy();
    protected abstract boolean reading(W world);
    protected abstract B createBatch();
    protected abstract boolean unload(W world, B batch);
    protected abstract void report(int id, String action, int ticks, long elapsedMs, long unloadMs);

    public final void tick() {
        Group<B> group = collecting;
        collecting = null;
        if (pending.isEmpty()) return;
        if (group != null && group.size > 1 && enabled()) group.batch = createBatch();
        int attempts = 0;
        // Bukkit callbacks may change another world, request it again, or
        // hotload a new instance with the same id. Never consume a new request.
        for (Request<W, B> request : new ArrayList<>(pending.values())) {
            int id = request.id;
            if (pending.get(id) != request) continue;
            W world = request.world;
            if (!stillEmpty(id, world)) {
                pending.remove(id, request);
                report(id, "cancel", request.ticks, elapsed(request.start), 0);
                continue;
            }
            // An expired request can still wait for a per-tick slot if
            // explicitly configured. The oldest eligible request does not
            // wait for an idle writer past its deadline. Never throttle
            // explicit requests or shutdown.
            boolean full = attempts >= perTick;
            boolean eligible = enabled() && canWait(world);
            boolean spread = eligible && full && request.ticks < limit;
            // A chunk read can be queued before the world has any loaded
            // chunks. Keep the world attached through stage 2 and callbacks.
            // If all callbacks are dropped, check again on the next tick.
            // Never force an unload at the deadline over an outstanding read.
            if (enabled() && !spread && reading(world)) {
                if (request.ticks >= limit) {
                    pending.remove(id, request);
                    report(id, "cancelRead", request.ticks, elapsed(request.start), 0);
                } else if (request.ticks++ == 0) {
                    report(id, "reading", 0, elapsed(request.start), 0);
                }
                continue;
            }
            boolean defer = eligible && (full || busy());
            if (defer && (request.ticks < limit || (paceExpired && full))) {
                int waited = request.ticks;
                if (waited < Integer.MAX_VALUE) ++request.ticks;
                if (waited == 0) report(id, full ? "spread" : "defer", 0, elapsed(request.start), 0);
                else if (waited == limit) report(id, "pace", waited, elapsed(request.start), 0);
                continue;
            }
            if (!pending.remove(id, request)) continue;
            ++attempts;
            long begin = System.nanoTime();
            Request<W, B> previous = active;
            boolean done;
            active = request;
            try {
                done = unload(world, request.group.batch);
            } finally {
                active = previous;
            }
            report(id, !done ? "declined" : defer ? "limit" : "unload",
                    request.ticks, elapsed(request.start), elapsed(begin));
        }
    }

    private static long elapsed(long start) { return (System.nanoTime() - start) / 1000000L; }
}
