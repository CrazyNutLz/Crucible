package io.github.crucible.nut;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.github.crucible.nut.StallWatch.*;

/** CPU/allocation and thread-snapshot costs. No gameplay, networking or payloads. */
public final class StallCost {
    private static final com.sun.management.ThreadMXBean BEAN =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final Object TYPE = new StallCost();
    private static volatile long checksum;
    private static volatile boolean done;
    private static long bytes() { return BEAN.getThreadAllocatedBytes(Thread.currentThread().getId()); }

    private static void work(int n, int per) {
        for (int i = 0; i < n; ++i) {
            StallWatch w = begin(i + 1);
            mark(SCHEDULER);
            mark(WORLDS);
            mark(UNLOAD);
            mark(ENTRY);
            mark(LOCK);
            mark(SELECT);
            for (int j = 0; j < 8; ++j) {
                mark(CHANNEL);
                mark(OUTBOUND, TYPE, null);
                mark(TRANSITION, TYPE, null);
                mark(QUEUE);
                for (int p = 0; p < per; ++p) {
                    mark(PACKET, TYPE, TYPE);
                    mark(REPORT, TYPE, TYPE);
                    mark(QUEUE);
                }
                mark(HANDLER, TYPE, null);
                mark(FLUSH);
                mark(SELECT);
            }
            mark(JOIN);
            mark(EXIT);
            mark(PLAYERS);
            mark(TALLY);
            mark(SERVER_END);
            mark(TAIL);
            if (w != null) w.finish();
        }
        checksum = n;
    }

    static void timing(int per) {
        int batch = Math.max(300, 60000 / (1 + 8 * per));
        long[] time = new long[31], alloc = time.clone();
        for (int j = -15; j < time.length; ++j) {
            long before = bytes(), start = System.nanoTime();
            work(batch, per);
            long elapsed = System.nanoTime() - start, mem = bytes() - before;
            if (j >= 0) {
                time[j] = elapsed / batch;
                alloc[j] = mem / batch;
            }
        }
        Arrays.sort(time);
        Arrays.sort(alloc);
        System.out.println("COST packets=" + (8 * per) + " medianNs=" + time[15]
                + " p95batchNs=" + time[29] + " medianBytes=" + alloc[15] + " maxBytes=" + alloc[30]);
    }

    private static void busy(int levels) {
        if (levels > 0) busy(levels - 1);
        else {
            long t = checksum;
            for (int j = 0; j < 4096; ++j) t = t * 31 + j;
            checksum = t;
        }
    }

    private static void measureObserver(StallWatch watch) throws Exception {
        StallHistory reader = new StallHistory(watch);
        long[] costs = new long[200];
        CountDownLatch started = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                started.countDown();
                for (int i = -1; i < costs.length; ++i) {
                    Thread.sleep(6);
                    Event e = new Event("stack", 1, 1, 0);
                    long a = System.nanoTime();
                    reader.read(watch.owner, e);
                    long duration = System.nanoTime() - a;
                    if (e.frames == null || e.frames.isEmpty()) throw new AssertionError();
                    if (i >= 0) costs[i] = duration;
                    else System.out.println("FIRST captureNs=" + duration);
                }
            } catch (InterruptedException failed) {
                throw new AssertionError(failed);
            } finally {
                done = true;
            }
        });
        t.start();
        if (!started.await(3, TimeUnit.SECONDS)) throw new AssertionError();
        while (!done) busy(30);
        t.join(5000);
        Arrays.sort(costs);
        if (t.isAlive() || costs[0] == 0) throw new AssertionError("incomplete captures");
        System.out.println("CAPTURE count=200 medianNs=" + costs[99] + " p95Ns=" + costs[189]
                + " maxNs=" + costs[199]);
    }

    public static void main(String[] args) throws Exception {
        if (!ENABLED || !Files.isRegularFile(Paths.get(".nut-cost"))) throw new AssertionError("fixture only");
        Files.createDirectories(Paths.get("logs"));
        StallWatch w = begin(1);
        w.finish();
        for (int p : new int[]{1, 8, 0, 64}) timing(p);
        measureObserver(w);
        stop();
        System.out.println("PASS: marker and sampler cost");
    }
}
