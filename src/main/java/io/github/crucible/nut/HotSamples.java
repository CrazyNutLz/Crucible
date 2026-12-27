package io.github.crucible.nut;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.Random;
import io.github.crucible.nut.StallWatch.Event;

/**
 * Optional wall-clock samples of ordinary world/Forge work. Lives entirely on the
 * stall observer, never in the tile or event loop. A skipped chance is not retried.
 */
final class HotSamples {
    static final String HEADER = "epochMs,runMs,id,tick,phase,elapsedNs,state,lock,captureNs,"
            + "chances,other,moving,failures,frames\n";
    private final StallWatch watch;
    private final StallHistory.Sampler reader;
    private final int intervalMs;
    private final Random jitter;
    private final TickMetrics.History ring;
    private long next, chances, other, moving, failures;
    private int costly;
    private boolean suspended;

    static HotSamples create(StallWatch watch, StallHistory.Sampler reader) {
        int seconds = Integer.getInteger("nut.hotSampleSeconds", 0);
        if (seconds < 5 || seconds > 300) return null;
        return new HotSamples(watch, reader, seconds, System.nanoTime(),
                new TickMetrics.History(Paths.get("logs", "CrucibleNut"), 2 * 1024 * 1024, 8, "samples-", HEADER));
    }

    HotSamples(StallWatch watch, StallHistory.Sampler reader, int seconds, long now, TickMetrics.History ring) {
        this.watch = watch;
        this.reader = reader;
        this.ring = ring;
        intervalMs = 1000 * seconds;
        // Independent of all server, mod, and world RNG streams.
        jitter = new Random(watch.runMs);
        schedule(now);
    }

    private void schedule(long now) {
        next = now + (intervalMs / 2 + jitter.nextInt(intervalMs)) * 1_000_000L;
    }

    // A fixed 100 ms poll could repeatedly land at the same point on a 20 TPS server.
    long sleepNanos() { return (86 + jitter.nextInt(29)) * 1_000_000L; }

    void observe(long now) {
        if (suspended || now - next < 0) return;
        schedule(now);
        ++chances;
        long id = watch.current();
        if (id == 0 || !watch.ordinary()) {
            ++other;
            return;
        }
        try {
            long before = System.nanoTime();
            Event e = watch.capture(id, reader);
            long cost = System.nanoTime() - before;
            // This measures the observer, not a JVM pause. Stop optional sampling
            // conservatively after three expensive requests in the same run.
            if (cost >= 20_000_000L && ++costly >= 3) {
                suspended = true;
                StallHistory.warning("periodic", "slowCaptures");
            }
            if (e == null || e.nanos >= StallWatch.SLOW || !selected(e.phase)) {
                ++moving;
                return;
            }
            ring.append(e.wallMs + "," + watch.runMs + "," + e.id + "," + e.tick + ","
                    + StallWatch.PHASES[e.phase] + "," + e.nanos + "," + e.state + ","
                    + StallHistory.symbol(e.lock) + "," + cost + "," + chances + "," + other + ","
                    + moving + "," + failures + "," + e.frames + "\n");
        } catch (IOException | RuntimeException | LinkageError problem) {
            if (++failures == 1 || failures % 60 == 0) StallHistory.warning("periodic", problem);
        }
    }

    static boolean selected(int phase) {
        return phase == StallWatch.WORLDS || phase == StallWatch.SERVER_END;
    }
}
