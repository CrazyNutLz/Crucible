package io.github.crucible.nut;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Single-worker isolated JVM. Exercise real bounded submission and the original join deadline. */
public final class CompressionFallbackTest {
    private static final byte[] source = new byte[ParallelGzip.BLOCK + 401];
    private static final String[] reasons = {"Rejected", "Interrupted", "Timeout", "WorkerFailure"};

    private static int count(String prefix, String name) {
        String key = prefix + name + "Total=";
        int found = -1;
        for (String field : ParallelGzip.stats().split(" ")) {
            if (!field.startsWith(key)) continue;
            if (found != -1) throw new AssertionError("duplicate " + key);
            found = Integer.parseInt(field.substring(key.length()));
        }
        return found;
    }

    private static void counters(int gzip, int zlib) {
        for (String key : new String[]{"gzip", "zlib"}) {
            int total = key.equals("gzip") ? gzip : zlib;
            if (count(key, "Fallbacks") != total) throw new AssertionError(ParallelGzip.stats());
            for (int i = 0; i < reasons.length; i++) {
                if (count(key, reasons[i]) != (total == 0 ? -1 : i < total ? 1 : 0))
                    throw new AssertionError(ParallelGzip.stats());
            }
        }
    }

    private static byte[] write(boolean region, boolean joined) throws Exception {
        if (region) {
            ParallelGzip.RegionResult bytes = ParallelGzip.region(source, source.length);
            if (bytes.allJoined != joined) throw new AssertionError("snapshot ownership changed");
            ChunkDeflaterTest.verify(source, bytes.toByteArray());
            return bytes.toByteArray();
        }
        byte[] gzip = GzipTest.encode(source, false);
        GzipTest.verify(source, gzip);
        return gzip;
    }

    // A failed worker is replaced only on a detached test part. No global hook in the encoder.
    private static void workerFailure(boolean region) throws Exception {
        Class<?> part = Class.forName("io.github.crucible.nut.ParallelGzip$Part");
        Constructor<?> ctor = part.getDeclaredConstructor(byte[].class, int.class, int.class, boolean.class);
        Method bytes = part.getDeclaredMethod("bytes", boolean.class);
        Field future = part.getDeclaredField("future");
        Field joined = part.getDeclaredField("joined");
        ctor.setAccessible(true);
        bytes.setAccessible(true);
        future.setAccessible(true);
        joined.setAccessible(true);
        Object job = ctor.newInstance(source, 0, 4096, false);
        byte[] expected = (byte[]) ((Future<?>)future.get(job)).get(5, TimeUnit.SECONDS);
        FutureTask<byte[]> fault = new FutureTask<>(() -> { throw new IOException("injected"); });
        fault.run();
        future.set(job, fault);
        if (!Arrays.equals(expected, (byte[])bytes.invoke(job, region)) || joined.getBoolean(job))
            throw new AssertionError("failed worker must retry exactly, without recycling input");
        AssertionError fatal = new AssertionError("propagate");
        FutureTask<byte[]> error = new FutureTask<>(() -> { throw fatal; });
        error.run();
        future.set(job, error);
        try {
            bytes.invoke(job, region);
            throw new AssertionError("lost worker Error");
        } catch (InvocationTargetException expectedError) {
            if (expectedError.getCause() != fatal) throw expectedError;
        }
    }

    public static void main(String[] args) throws Exception {
        new Random(147).nextBytes(source);
        Field executor = Class.forName("io.github.crucible.nut.ParallelGzip$Pool").getDeclaredField("executor");
        executor.setAccessible(true);
        ThreadPoolExecutor pool = (ThreadPoolExecutor)executor.get(null);
        if (pool.getMaximumPoolSize() != 1) throw new AssertionError("one worker required");
        byte[] gzip = write(false, true), zlib = write(true, true);
        counters(0, 0);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        Future<?> block = pool.submit(() -> {
            started.countDown();
            release.await();
            return null;
        });
        try {
            if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError("missing worker");
            Future<?> one = pool.submit(() -> {}), two = pool.submit(() -> {});
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            payload.write(source);
            new ParallelGzip.Payload(payload);
            counters(0, 0); // A declined shared payload has not retried a block.
            for (int n = 1; n <= 3; n++) {
                for (boolean region : new boolean[]{false, true}) {
                    if (n == 2) Thread.currentThread().interrupt();
                    byte[] result = write(region, false);
                    if (Thread.interrupted() != (n == 2)) throw new AssertionError("interruption changed");
                    if (!Arrays.equals(result, region ? zlib : gzip)) throw new AssertionError("different bytes");
                    counters(n, region ? n : n - 1);
                    pool.purge();
                }
                if (n == 1) {
                    one.cancel(false);
                    two.cancel(false);
                    pool.purge();
                }
            }
        } finally {
            release.countDown();
        }
        block.get(5, TimeUnit.SECONDS);
        workerFailure(false);
        counters(4, 3);
        workerFailure(true);
        if (!Arrays.equals(gzip, write(false, true)) || !Arrays.equals(zlib, write(true, true)))
            throw new AssertionError("worker recovery failed");
        counters(4, 4);
        System.out.println("PASS: gzip and zlib rejection, interruption, timeout, failure, Error and recovery. "
                + ParallelGzip.stats());
    }
}
