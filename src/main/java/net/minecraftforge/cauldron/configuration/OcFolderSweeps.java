package net.minecraftforge.cauldron.configuration;

import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per outer autosave. OC 1.12.68 submits a global search for old empty
 * filesystem directories after each world. Its actual device state writes
 * live under state/ on the same single-thread executor. Only the specific
 * empty-folder runnable is eligible. Never enqueue work on another pool,
 * cancel a future, touch an OC file, or keep a reference to a world.
 */
final class OcFolderSweeps {
    private static final String SWEEP =
            "li.cil.oc.common.SaveHandler$$anonfun$onWorldSave$1$$anon$2";
    private Class<?> type;
    private ScheduledExecutorService owner;
    private Pending last;
    private int requests, folded;

    static boolean accepts(ScheduledExecutorService pool, Runnable work) {
        if (work == null || pool == null || !SWEEP.equals(work.getClass().getName())
                || pool.getClass() != ScheduledThreadPoolExecutor.class) return false;
        ScheduledThreadPoolExecutor exact = (ScheduledThreadPoolExecutor) pool;
        return exact.getCorePoolSize() == 1
                && exact.getRejectedExecutionHandler().getClass() == ThreadPoolExecutor.AbortPolicy.class;
    }

    Future<?> submit(ScheduledExecutorService pool, Runnable work) {
        // Retain the first sweep in place. Reset at a change of pool or
        // defining loader. A failed submission must never revoke its predecessor.
        if (pool != owner || work.getClass() != type) {
            Future<?> first = pool.submit(work);
            owner = pool;
            type = work.getClass();
            last = null;
            ++requests;
            return first;
        }
        Pending next = new Pending(work);
        Future<?> accepted = pool.submit(next);
        ++requests;
        // One winner. A running or finished scan cannot be interrupted. A
        // still-queued duplicate can yield only to a later accepted sweep.
        if (!accepted.isCancelled() && last != null && last.claim()) ++folded;
        last = next;
        return accepted;
    }

    int requests() { return requests; }
    int folded() { return folded; }

    String stats() {
        return " ocSweepRequests=" + requests + " ocSweepFolded=" + folded;
    }

    private static final class Pending implements Runnable {
        private final AtomicBoolean taken = new AtomicBoolean();
        private final Runnable original;
        Pending(Runnable original) { this.original = original; }
        boolean claim() { return taken.compareAndSet(false, true); }
        @Override public void run() {
            if (claim()) original.run();
        }
    }
}
