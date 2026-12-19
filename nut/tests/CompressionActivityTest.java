package io.github.crucible.nut;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Deterministic timeline includes overlapping waits, mid-stream reads and clock wrap. */
public final class CompressionActivityTest {
    private static void has(String line, String token) {
        if (!line.contains(token)) throw new AssertionError(token + " not found in " + line);
    }

    private static void run(long origin) {
        AtomicLong clock = new AtomicLong(origin);
        CompressionActivity meter = new CompressionActivity(clock::get);
        meter.enter(false, 0, 0);
        clock.set(origin + 10);
        meter.enter(true, 600, origin + 3);
        clock.set(origin + 20);
        meter.enter(true, 400, origin + 19);
        clock.set(origin + 25);
        has(meter.stats(), "busyNs=15 jointNs=15 multiNs=5 overlapNs=15");
        clock.set(origin + 35);
        meter.exit(false);
        clock.set(origin + 50);
        meter.exit(true);
        clock.set(origin + 65);
        meter.exit(true);
        meter.waited(33);
        meter.waited(17);
        clock.set(origin + TimeUnit.SECONDS.toNanos(1));
        String text = meter.stats();
        has(text, "compressionJobs=2 compressionBytes=1000 compressionPeak=2");
        has(text, "queuedNs=8 workerNs=85 producerNs=35");
        has(text, "busyNs=55 jointNs=25 multiNs=30 overlapNs=40");
        has(text, "compressionWaits=2 waitNs=50");
    }

    public static void main(String[] args) {
        run(0);
        run(Long.MAX_VALUE - 17);
        System.out.println("PASS: bounded-interval compression overlap, waits, idle and clock wrap");
    }
}
