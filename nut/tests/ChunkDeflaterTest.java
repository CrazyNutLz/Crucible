package io.github.crucible.nut;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

public final class ChunkDeflaterTest {
    private static volatile int sink;
    private static final boolean ENABLED = Boolean.getBoolean("nut.parallelChunks") && ParallelGzip.workersEnabled();

    static final class Target extends ByteArrayOutputStream {
        final Thread writer = Thread.currentThread();
        int closed;
        public void write(byte[] b, int offset, int length) {
            if (Thread.currentThread() != writer || closed != 0) throw new AssertionError("wrong writer");
            super.write(b, offset, length);
        }
        public void close() {
            if (Thread.currentThread() != writer || ++closed != 1) throw new AssertionError("wrong commit");
        }
    }

    static byte[] encode(byte[] bytes, boolean nut) throws IOException {
        Target out = new Target();
        OutputStream stream = new BufferedOutputStream(nut ? ChunkDeflater.wrap(out) : new DeflaterOutputStream(out));
        stream.write(bytes);
        stream.flush();
        if (out.closed != 0) throw new AssertionError("early commit");
        stream.close();
        stream.close();
        if (out.closed != 1) throw new AssertionError("missing commit");
        return out.toByteArray();
    }

    static void verify(byte[] source, byte[] packed) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(packed);
            byte[] copy = new byte[source.length + 1];
            int n = inflater.inflate(copy);
            if (!inflater.finished() || inflater.getRemaining() != 0 || n != source.length
                    || !Arrays.equals(source, Arrays.copyOf(copy, n))) throw new AssertionError("zlib mismatch");
        } finally {
            inflater.end();
        }
    }

    static void bufferedWrites() throws Exception {
        byte[] source = new byte[ChunkDeflater.MIN + 42];
        new Random(231).nextBytes(source);
        for (int extra = 0; extra <= 1; ++extra) {
            Target out = new Target();
            OutputStream stream = ChunkDeflater.wrap(out);
            byte[] reused = source.clone();
            stream.write(reused, 1, source.length - 2);
            Arrays.fill(reused, (byte) 0);
            stream.flush();
            if (extra != 0) stream.write(source[source.length - 1]);
            stream.close();
            stream.close();
            verify(Arrays.copyOfRange(source, 1, source.length - 1 + extra), out.toByteArray());
            try {
                stream.write(1);
                throw new AssertionError("write after close");
            } catch (IOException expected) { }
        }
        if (!ENABLED) return;
        Target broken = new Target();
        OutputStream fail = new OutputStream() {
            public void write(int b) throws IOException { throw new IOException("injected write fault"); }
            public void close() { broken.close(); }
        };
        try (OutputStream stream = ChunkDeflater.wrap(fail)) {
            stream.write(source);
        } catch (IOException expected) {
            if (!"injected write fault".equals(expected.getMessage()) || broken.closed != 0)
                throw new AssertionError("partial result committed", expected);
            return;
        }
        throw new AssertionError("lost write failure");
    }

    static void bench(byte[] bytes) throws Exception {
        long[][] times = new long[2][11];
        int[] sizes = new int[2];
        final int reps = 20;
        for (int run = -4; run < 11; run++) {
            for (int i = 0; i < 2; i++) {
                int mode = i ^ (run & 1);
                long start = System.nanoTime();
                for (int n = 0; n < reps; ++n) sink = encode(bytes, mode != 0).length;
                if (run >= 0) times[mode][run] = System.nanoTime() - start;
                sizes[mode] = sink;
            }
        }
        for (int i = 0; i < 2; ++i) {
            Arrays.sort(times[i]);
            verify(bytes, encode(bytes, i != 0));
            System.out.printf("zlib raw=%d parallel=%b bytes=%d median=%.4f ms/chunk%n",
                    bytes.length, i != 0, sizes[i], times[i][5] / 1e6 / reps);
        }
    }

    static void historyAndContention() throws Exception {
        if (!ENABLED) return;
        // Repeating a random motif ensures the first match in a new slice
        // can reference the preceding slice. A fresh decoder sees one stream.
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread[] writers = new Thread[6];
        for (int i = 0; i < writers.length; ++i) {
            final int seed = i;
            writers[i] = new Thread(() -> {
                try {
                    start.await();
                    Random random = new Random(1984 + seed);
                    for (int n = 0; n < 16; ++n) {
                        byte[] raw = new byte[ChunkDeflater.MIN + random.nextInt(300000)];
                        byte[] motif = new byte[1 + random.nextInt(8191)];
                        random.nextBytes(motif);
                        for (int k = 0; k < raw.length; ++k) raw[k] = motif[k % motif.length];
                        byte[] packed = encode(raw, true);
                        if ((packed[1] & 32) != 0) throw new AssertionError("external dictionary");
                        verify(raw, packed);
                    }
                } catch (Throwable t) {
                    failed.compareAndSet(null, t);
                }
            });
            writers[i].start();
        }
        start.countDown();
        for (Thread writer : writers) writer.join();
        if (failed.get() != null) throw new AssertionError(failed.get());
        byte[] source = new byte[256 * 1024];
        new Random(289).nextBytes(source);
        Thread.currentThread().interrupt();
        byte[] result = encode(source, true);
        if (!Thread.interrupted()) throw new AssertionError("lost interrupt");
        verify(source, result);
    }

    private static long counter(String name) {
        for (String part : ChunkDeflater.stats().split(" ")) {
            if (part.startsWith(name + "=")) return Long.parseLong(part.substring(name.length() + 1));
        }
        throw new AssertionError("missing " + name);
    }

    static void leasedInputs() throws Exception {
        if (!ENABLED || !Boolean.getBoolean("nut.reuseChunkBytes")) return;
        byte[] longer = new byte[131071], shorter = new byte[65537];
        new Random(87).nextBytes(longer);
        new Random(92).nextBytes(shorter);
        verify(longer, encode(longer, true));
        long before = counter("zlibReuseTotal");
        verify(shorter, encode(shorter, true));
        if (counter("zlibReuseTotal") != before + 1) throw new AssertionError("did not reuse size class");

        // Hold every worker so Future.get definitely observes interruption.
        // Neither the fallback nor cancellation transfers ownership to a new writer.
        java.lang.reflect.Field field = Class.forName("io.github.crucible.nut.ParallelGzip$Pool")
                .getDeclaredField("executor");
        field.setAccessible(true);
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
        CountDownLatch running = new CountDownLatch(pool.getCorePoolSize());
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < pool.getCorePoolSize(); ++i) {
                pool.execute(() -> {
                    running.countDown();
                    try { release.await(); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                });
            }
            if (!running.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("pool start");
            long returned = counter("zlibReturnTotal"), dropped = counter("zlibUnjoinedTotal");
            Thread.currentThread().interrupt();
            byte[] result = encode(longer, true);
            if (!Thread.interrupted()) throw new AssertionError("lost cancellation");
            verify(longer, result);
            if (counter("zlibReturnTotal") != returned || counter("zlibUnjoinedTotal") != dropped + 1)
                throw new AssertionError("recycled an unjoined snapshot");
        } finally {
            release.countDown();
        }
    }

    public static void main(String[] args) throws Exception {
        Random r = new Random(137);
        int min = ChunkDeflater.MIN, max = ChunkDeflater.MAX;
        for (int length : new int[]{0, 1, 8191, 8192, min - 1, min, min + 1, 98303, 98304, 98305,
                131071, 131072, 163840, 196608, 262144, 262145, 1048576, max, max + 1}) {
            byte[] bytes = new byte[length];
            for (int style = 0; style < 2; ++style) {
                if (style == 1) r.nextBytes(bytes);
                byte[] packed = encode(bytes, true);
                verify(bytes, packed);
                if ((!ENABLED || length < min || length > max || packed.length >= 254 * 4096)
                        && !Arrays.equals(encode(bytes, false), packed)) throw new AssertionError("fallback " + length);
            }
        }
        bufferedWrites();
        leasedInputs();
        historyAndContention();
        String stats = ChunkDeflater.stats();
        if (ENABLED && (stats.contains("zlibChunksTotal=0 ") || stats.endsWith("RetriesTotal=0")))
            throw new AssertionError(stats);
        System.out.println("PASS: Anvil zlib, single commit, buffer reuse, threshold fallback. " + stats);
        for (String file : args) bench(Files.readAllBytes(Paths.get(file)));
    }
}
