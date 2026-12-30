package io.github.crucible.nut;

import org.apache.logging.log4j.LogManager;

/**
 * Optional wall clocks for successful Anvil barriers. The single file pump
 * is the only producer. Never acquire its queue lock, hold a task reference,
 * or run a callback or logger under LOCK. No counters control saving.
 */
public final class FlushTiming {
    public static final boolean ENABLED = Boolean.getBoolean("nut.flushTimings");
    static final long SLOW_NS = 50_000_000L;

    private static final Object LOCK = new Object();
    private static long anvilNs, otherNs, anvilDone, otherDone, since;
    private static boolean busy, anvil;

    private FlushTiming() {}

    static boolean isAnvil(String name) {
        // Hodgepodge can enqueue a drain lambda from the loader instead of the loader itself.
        final String loader = "net.minecraft.world.chunk.storage.AnvilChunkLoader";
        return name.equals(loader) || name.startsWith(loader + "$$Lambda");
    }

    public static void enter(Object task) {
        boolean chunk = isAnvil(task.getClass().getName());
        synchronized (LOCK) {
            anvil = chunk;
            busy = true;
            since = System.nanoTime();
        }
    }

    public static void leave() {
        synchronized (LOCK) {
            long dt = System.nanoTime() - since;
            busy = false;
            if (anvil) {
                anvilNs += dt;
                ++anvilDone;
            } else {
                otherNs += dt;
                ++otherDone;
            }
        }
    }

    public static Sample start() {
        if (!ENABLED) return null;
        Sample sample = new Sample();
        NutDiagnostics.flushStarted(sample);
        sample.snapshot(true);
        return sample;
    }

    public static final class Sample {
        private long start, drain, chunkTime, otherTime, chunks, others;

        private Sample() {}

        // Include only the part of a callback overlapping this barrier,
        // even if the writer was already inside it when the wait started.
        private void snapshot(boolean first) {
            synchronized (LOCK) {
                long now = System.nanoTime();
                long chunk = anvilNs + (busy && anvil ? now - since : 0);
                long rest = otherNs + (busy && !anvil ? now - since : 0);
                if (first) {
                    start = now;
                    chunkTime = chunk;
                    otherTime = rest;
                    chunks = anvilDone;
                    others = otherDone;
                } else {
                    drain = now;
                    chunkTime = chunk - chunkTime;
                    otherTime = rest - otherTime;
                    chunks = anvilDone - chunks;
                    others = otherDone - others;
                }
            }
        }

        public void drained() {
            snapshot(false);
        }

        String line(long clearNs, boolean interrupted) {
            long waitNs = drain - start;
            if (waitNs + clearNs < SLOW_NS) return null;
            return "[NutFlush] waitNs=" + waitNs + " clearNs=" + clearNs
                    + " anvilCalls=" + chunks + " anvilNs=" + chunkTime
                    + " otherCalls=" + others + " otherNs=" + otherTime
                    + " interrupted=" + interrupted;
        }

        public void finish(boolean interrupted) {
            try {
                long now = System.nanoTime();
                NutDiagnostics.flushCompleted(this, now - start, interrupted);
                String line = line(now - drain, interrupted);
                if (line != null) LogManager.getLogger("NutFlush").info(line);
            } catch (RuntimeException | LinkageError ignored) {
                // Diagnostics must never turn a successful barrier into a failure.
            }
        }
    }
}
