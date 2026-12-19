package io.github.crucible.nut;

import java.util.function.LongSupplier;

/**
 * Optional wall-time accounting for raw compression only. Never hold the
 * monitor around a codec, queue submission, Future.get or file operation.
 * Intersecting intervals show concurrency, not simultaneous CPU residency.
 */
final class CompressionActivity {
    private final LongSupplier clock;
    private long last;
    private int workers, producers, peak;
    private long jobs, bytes, queued, waits, waitTime;
    private long workerTime, producerTime, busy, joint, multi, overlap;

    CompressionActivity(LongSupplier clock) {
        this.clock = clock;
        last = clock.getAsLong();
    }

    private long advance() {
        long now = clock.getAsLong();
        long elapsed = now - last;
        last = now;
        workerTime += elapsed * workers;
        producerTime += elapsed * producers;
        if (workers > 0) {
            busy += elapsed;
            if (producers > 0) joint += elapsed;
            if (workers > 1) multi += elapsed;
            if (workers + producers > 1) overlap += elapsed;
        }
        return now;
    }

    synchronized void enter(boolean worker, int length, long offered) {
        long now = advance();
        if (worker) {
            ++jobs;
            bytes += length;
            queued += now - offered;
            peak = Math.max(peak, ++workers);
        } else {
            ++producers;
        }
    }

    synchronized void exit(boolean worker) {
        advance();
        if (worker) --workers;
        else --producers;
    }

    synchronized void waited(long duration) {
        ++waits;
        waitTime += duration;
    }

    synchronized String stats() {
        advance();
        return " compressionJobs=" + jobs + " compressionBytes=" + bytes + " compressionPeak=" + peak
                + " queuedNs=" + queued + " workerNs=" + workerTime + " producerNs=" + producerTime
                + " busyNs=" + busy + " jointNs=" + joint + " multiNs=" + multi + " overlapNs=" + overlap
                + " compressionWaits=" + waits + " waitNs=" + waitTime;
    }
}
