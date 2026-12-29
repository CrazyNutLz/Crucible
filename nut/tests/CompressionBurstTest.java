package io.github.crucible.nut;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Simulate both workers already occupied when a registry split, two
 * additional lists and one ordinary block are published in a burst. */
public final class CompressionBurstTest {
    private static void check(boolean ok, Object message) {
        if (!ok) throw new AssertionError(message);
    }

    private static int count(String name) {
        for (String token : ParallelGzip.stats().split(" ")) {
            if (token.startsWith(name + "=")) return Integer.parseInt(token.substring(name.length() + 1));
        }
        return 0;
    }

    private static byte[] part(int n) {
        byte[] data = new byte[n];
        new Random(n).nextBytes(data);
        return data;
    }

    private static ParallelGzip.Payload payload(byte[] data, boolean halves) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(data.length);
        bytes.write(data);
        return new ParallelGzip.Payload(bytes, halves);
    }

    private static void exercise(ThreadPoolExecutor pool, boolean over, int capacity) throws Exception {
        int total = count("gzipFallbacksTotal");
        int admitted = count("gzipBlocksTotal");
        int shared = count("gzipSharedJobsTotal");
        CountDownLatch running = new CountDownLatch(2), go = new CountDownLatch(1);
        Future<?>[] workers = new Future<?>[2];
        byte[] large = part(691333), ids = part(24017), fluids = part(56900), field = part(2781);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(field);
        all.write(large);
        all.write(ids);
        all.write(fluids);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try {
            for (int i = 0; i < 2; ++i) {
                workers[i] = pool.submit(() -> {
                    running.countDown();
                    check(go.await(8, TimeUnit.SECONDS), "release");
                    return null;
                });
            }
            check(running.await(4, TimeUnit.SECONDS), "workers");
            final ParallelGzip.Payload first = payload(large, true);
            final ParallelGzip.Payload second = payload(ids, false);
            final ParallelGzip.Payload third = payload(fluids, false);
            check(first.split() && count("gzipSharedJobsTotal") == shared + 4, "shared tasks");
            check(pool.getQueue().size() == 4, "four pending tasks");
            if (over && capacity == 5) pool.submit(() -> {});
            check(pool.getQueue().remainingCapacity() == (over ? 0 : capacity - 4), "unexpected capacity");
            ParallelGzip.writeFile(compressed, data -> {
                data.write(field);
                // This flushes the independent header and queues both halves
                // before we let a worker take any pending task.
                first.writeTo(data);
                check(pool.getQueue().size() == capacity, "unbounded queue or missing work");
                go.countDown();
                second.writeTo(data);
                third.writeTo(data);
            });
        } finally {
            go.countDown();
            for (Future<?> worker : workers) if (worker != null) worker.get(8, TimeUnit.SECONDS);
        }
        GzipTest.verify(all.toByteArray(), compressed.toByteArray());
        int shouldReject = (capacity == 4 || over) ? 1 : 0;
        check(count("gzipRejectedTotal") == total + shouldReject, ParallelGzip.stats());
        check(count("gzipFallbacksTotal") == total + shouldReject, ParallelGzip.stats());
        check(count("gzipBlocksTotal") == admitted + 1 - shouldReject, ParallelGzip.stats());
        check(count("gzipSplitDeclinedTotal") == 0 && count("zlibFallbacksTotal") == 0, ParallelGzip.stats());
    }

    public static void main(String[] args) throws Exception {
        Field field = Class.forName("io.github.crucible.nut.ParallelGzip$Pool").getDeclaredField("executor");
        field.setAccessible(true);
        ThreadPoolExecutor pool = (ThreadPoolExecutor) field.get(null);
        int capacity = Boolean.getBoolean("nut.gzipBurst") ? 5 : 4;
        check(pool.getMaximumPoolSize() == 2 && pool.getQueue().remainingCapacity() == capacity, "pool");
        exercise(pool, false, capacity);
        exercise(pool, true, capacity);
        exercise(pool, false, capacity);
        System.out.println("PASS two workers, queue=" + capacity + " burst + saturation + recovery " + ParallelGzip.stats());
    }
}
