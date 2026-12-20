package io.github.crucible.nut;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.function.LongSupplier;

/** Optional main-thread counters for a verified lab switchback only. */
final class TrialAllocations {
    private final long[][] bytes;
    private final long[] totals = new long[2];
    private final LongSupplier counter;
    private long start = -1;

    static TrialAllocations create(int period) {
        if (!Boolean.getBoolean("nut.lab.trialAllocations")) return null;
        java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        if (!(threads instanceof com.sun.management.ThreadMXBean))
            throw new IllegalStateException("Lab has no allocation counter");
        com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean) threads;
        if (!memory.isThreadAllocatedMemorySupported() || !memory.isThreadAllocatedMemoryEnabled())
            throw new IllegalStateException("Lab thread allocation counter is not enabled");
        // Class initialization is not necessarily on the server thread.
        return new TrialAllocations(period, () -> memory.getThreadAllocatedBytes(Thread.currentThread().getId()));
    }

    TrialAllocations(int period, LongSupplier counter) {
        bytes = new long[][]{new long[period], new long[period]};
        this.counter = counter;
    }

    void begin() {
        if (start != -1) throw new IllegalStateException("Nested trial tick");
        start = counter.getAsLong();
        if (start < 0) throw new IllegalStateException("Unavailable trial counter");
    }

    void end(boolean save, int arm, int index) {
        long end = counter.getAsLong();
        if (start < 0 || end < start) throw new IllegalStateException("Invalid trial allocation delta");
        if (!save) {
            bytes[arm][index] = end - start;
            totals[arm] += end - start;
        }
        start = -1;
    }

    void append(StringBuilder out, String key, int arm, int n) {
        long[] samples = bytes[arm];
        Arrays.sort(samples, 0, n);
        out.append(key).append("Bytes=").append(totals[arm])
                .append(key).append("MedianBytes=").append(n == 0 ? 0 : samples[(n - 1) / 2])
                .append(key).append("P95Bytes=").append(n == 0 ? 0 : samples[(n * 95 - 1) / 100])
                .append(key).append("MaxBytes=").append(n == 0 ? 0 : samples[n - 1]);
        totals[arm] = 0;
    }
}
