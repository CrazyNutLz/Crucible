package io.github.crucible.nut;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

public final class GzipTest {
    static int block = ParallelGzip.BLOCK;

    static byte[] encode(byte[] bytes, boolean split) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread owner = Thread.currentThread();
        ParallelGzip.writeFile(out, data -> {
            if (Thread.currentThread() != owner) throw new AssertionError("Encoder changed thread");
            if (!split) {
                data.write(bytes);
                return;
            }
            Random random = new Random(bytes.length);
            for (int p = 0; p < bytes.length;) {
                data.write(bytes[p++]);
                int n = Math.min(random.nextInt(24000), bytes.length - p);
                data.write(bytes, p, n);
                p += n;
            }
        });
        return out.toByteArray();
    }

    static void verify(byte[] source, byte[] packed) throws Exception {
        // Check for one valid raw stream followed by exactly one CRC/ISIZE.
        Inflater raw = new Inflater(true);
        try {
            raw.setInput(packed, 10, packed.length - 10);
            byte[] buf = new byte[8191];
            while (!raw.finished()) {
                int n = raw.inflate(buf);
                if (!raw.finished() && n == 0) throw new AssertionError("stalled inflater");
            }
            if (raw.getBytesWritten() != source.length || raw.getRemaining() != 8) throw new AssertionError("member");
        } finally {
            raw.end();
        }
        ByteArrayOutputStream restored = new ByteArrayOutputStream();
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) >= 0;) restored.write(buf, 0, n);
        }
        if (!Arrays.equals(source, restored.toByteArray())) throw new AssertionError("mismatch");
    }

    static void contention() throws Exception {
        int clients = 8;
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        Thread[] threads = new Thread[clients];
        for (int i = 0; i < clients; i++) {
            Random random = new Random(322 + i);
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                    for (int j = 0; j < 5; j++) {
                        byte[] bytes = new byte[block * 7 + random.nextInt(block)];
                        random.nextBytes(bytes);
                        verify(bytes, encode(bytes, true));
                    }
                } catch (Throwable t) {
                    error.compareAndSet(null, t);
                }
            });
            threads[i].start();
        }
        start.countDown();
        for (Thread t : threads) t.join();
        if (error.get() != null) throw new AssertionError(error.get());
    }

    static void failures() throws Exception {
        final Thread owner = Thread.currentThread();
        class BadDisk extends OutputStream {
            int count;
            boolean closed;
            public void write(int b) throws IOException {
                if (Thread.currentThread() != owner) throw new AssertionError("write thread");
                if (++count == 31) throw new IOException("disk full");
            }
            public void close() { closed = true; }
        }
        byte[] source = new byte[block * 7];
        BadDisk bad = new BadDisk();
        try {
            ParallelGzip.writeFile(bad, data -> data.write(source));
            throw new AssertionError("lost write failure");
        } catch (IOException expected) {
            if (!bad.closed || !"disk full".equals(expected.getMessage())) throw expected;
        }
        try {
            ParallelGzip.writeFile(new ByteArrayOutputStream(), data -> {
                data.write(source);
                throw new IOException("encoder failed");
            });
            throw new AssertionError("lost encoder failure");
        } catch (IOException expected) {
            if (!"encoder failed".equals(expected.getMessage())) throw expected;
        }
        Thread.currentThread().interrupt();
        byte[] packed = encode(source, false);
        if (!Thread.interrupted()) throw new AssertionError("interrupt status lost");
        verify(source, packed);
    }

    static void shared() throws Exception {
        Random r = new Random(710);
        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        byte[] source = new byte[block * 5 + 13];
        r.nextBytes(source);
        rows.write(source);
        ParallelGzip.Payload image = new ParallelGzip.Payload(rows);
        rows.reset();
        rows.write(0);
        OutputStream retaining = new OutputStream() {
            public void write(int b) { throw new AssertionError("unexpected single-byte write"); }
            public void write(byte[] buffer, int off, int len) { Arrays.fill(buffer, (byte) 0); }
        };
        if (!image.writeTo(new DataOutputStream(retaining))) throw new AssertionError("plain stream");
        byte[] copy = new byte[source.length];
        image.open().readFully(copy);
        if (!Arrays.equals(copy, source)) throw new AssertionError("shared bytes escaped");
        for (int n : new int[]{0, 1, 8191, 8192, 8193, block, block * 3 + 1}) {
            byte[] prefix = new byte[n];
            byte[] suffix = new byte[n == 0 ? 0 : n + 21];
            r.nextBytes(prefix);
            r.nextBytes(suffix);
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            plain.write(prefix);
            plain.write(source);
            plain.write(source);
            plain.write(suffix);
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            ParallelGzip.writeFile(packed, data -> {
                data.write(prefix);
                if (!image.writeTo(data) || !image.writeTo(data)) throw new AssertionError("payload");
                data.write(suffix);
                if (data.size() != plain.size()) throw new AssertionError("logical stream size");
            });
            verify(plain.toByteArray(), packed.toByteArray());
        }
        if (Integer.getInteger("nut.gzipWorkers", 0) > 0) {
            String stats = ParallelGzip.stats();
            if (!stats.contains("gzipSharedJobsTotal=1 gzipSharedWritesTotal=14 ")) throw new AssertionError(stats);
        }
    }

    static void listFragments() throws Exception {
        Random random = new Random(0x291701);
        int checks = 0;
        for (int n : new int[]{4095, 4096, 13715, 44633, block - 1}) {
            byte[] data = new byte[n];
            random.nextBytes(data);
            // Exercise a small list, oversize hints and expansion past an estimate.
            ByteArrayOutputStream rows = ParallelGzip.listBuffer(
                    n < 4096 ? 511 : n == 4096 ? Integer.MAX_VALUE : 512, n == 44633 ? 10 : 8);
            rows.write(data);
            ParallelGzip.Payload list = new ParallelGzip.Payload(rows);
            for (int gap : new int[]{0, 1, 11, 47, 111, 127, 128, 255, 256, 257, 2047, 8193, block + 17}) {
                byte[] prefix = new byte[gap];
                random.nextBytes(prefix);
                ByteArrayOutputStream plain = new ByteArrayOutputStream();
                for (int j = 0; j < 3; j++) {
                    plain.write(prefix);
                    plain.write(data);
                }
                ByteArrayOutputStream packed = new ByteArrayOutputStream();
                ParallelGzip.writeFile(packed, out -> {
                    for (int j = 0; j < 3; j++) {
                        out.write(prefix);
                        if (!list.writeTo(out)) throw new AssertionError("payload");
                    }
                    if (out.size() != plain.size()) throw new AssertionError("position");
                });
                verify(plain.toByteArray(), packed.toByteArray());
                checks++;
            }
        }
        if (Boolean.getBoolean("nut.sharedListBlocks") && ParallelGzip.workersEnabled()
                && !ParallelGzip.stats().contains("gzipSharedJobsTotal=5 gzipSharedWritesTotal=170 "))
            throw new AssertionError(ParallelGzip.stats());
        System.out.println("PASS: " + checks + " list thresholds and DEFLATE gap sizes");
    }

    private static void roundTrip(ParallelGzip.Payload payload, byte[] raw) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ParallelGzip.writeFile(out, data -> {
            data.writeByte(28);
            if (!payload.writeTo(data)) throw new AssertionError("missing payload");
            data.writeByte(38);
            if (data.size() != raw.length + 2) throw new AssertionError("payload length");
        });
        byte[] expected = new byte[raw.length + 2];
        expected[0] = 28;
        expected[expected.length - 1] = 38;
        System.arraycopy(raw, 0, expected, 1, raw.length);
        verify(expected, out.toByteArray());
    }

    private static void splitLists() throws Exception {
        boolean enabled = Integer.getInteger("nut.gzipWorkers", 0) >= 2;
        for (int length : new int[]{4 * block - 1, 4 * block, 691345, 4 << 20, (4 << 20) + 1}) {
            byte[] raw = new byte[length];
            if (length < (4 << 20)) new Random(length).nextBytes(raw);
            ByteArrayOutputStream buf = new ByteArrayOutputStream(length);
            buf.write(raw);
            ParallelGzip.Payload payload = new ParallelGzip.Payload(buf, true);
            if (payload.split() != (enabled && length >= 4 * block && length <= (4 << 20)))
                throw new AssertionError("unexpected split " + length);
            buf.reset();
            buf.write(new byte[length]);
            roundTrip(payload, raw);
            if (length == 691345) {
                java.util.concurrent.FutureTask<Void> reader = new java.util.concurrent.FutureTask<>(() -> {
                    roundTrip(payload, raw);
                    return null;
                });
                Thread other = new Thread(reader);
                other.start();
                roundTrip(payload, raw);
                reader.get(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
        if (!enabled) return;
        java.lang.reflect.Field field = Class.forName("io.github.crucible.nut.ParallelGzip$Pool")
                .getDeclaredField("executor");
        field.setAccessible(true);
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
        byte[] raw = new byte[4 * block + 1];
        new Random(176).nextBytes(raw);
        for (int free = 1; free >= 0; --free) {
            CountDownLatch running = new CountDownLatch(pool.getCorePoolSize());
            CountDownLatch release = new CountDownLatch(1);
            ParallelGzip.Payload payload;
            try {
                for (int i = 0; i < pool.getCorePoolSize(); ++i) pool.execute(() -> {
                    running.countDown();
                    try { release.await(); }
                    catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                });
                if (!running.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("pool busy");
                while (pool.getQueue().remainingCapacity() > free) pool.execute(() -> {});
                ByteArrayOutputStream buf = new ByteArrayOutputStream(raw.length);
                buf.write(raw);
                payload = new ParallelGzip.Payload(buf, true);
                if (payload.split() || pool.getQueue().remainingCapacity() != 0)
                    throw new AssertionError("partial result");
            } finally {
                release.countDown();
            }
            roundTrip(payload, raw);
        }
        if (!ParallelGzip.stats().contains(" gzipSplitDeclinedTotal=2 ")) throw new AssertionError(ParallelGzip.stats());
    }

    private static long crcBytes() {
        for (String part : ParallelGzip.stats().split(" ")) {
            if (part.startsWith("gzipCrcBytesTotal=")) return Long.parseLong(part.split("=")[1]);
        }
        throw new AssertionError("no CRC counter");
    }

    private static void lateChecksum() throws Exception {
        if (!Boolean.getBoolean("nut.sharedChecksums") || !ParallelGzip.workersEnabled()) return;
        java.lang.reflect.Field field = Class.forName("io.github.crucible.nut.ParallelGzip$Pool")
                .getDeclaredField("executor");
        field.setAccessible(true);
        java.util.concurrent.ThreadPoolExecutor executor = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
        CountDownLatch running = new CountDownLatch(executor.getCorePoolSize());
        CountDownLatch release = new CountDownLatch(1);
        byte[] source = new byte[block + 234];
        new Random(231).nextBytes(source);
        long before = crcBytes();
        try {
            for (int n = 0; n < executor.getCorePoolSize(); n++) {
                executor.execute(() -> {
                    running.countDown();
                    try { release.await(); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                });
            }
            if (!running.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("no workers");
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            buf.write(source);
            ParallelGzip.Payload list = new ParallelGzip.Payload(buf);
            buf.reset();
            buf.write(new byte[source.length]);
            for (int pass = 0; pass <= 1; pass++) {
                ByteArrayOutputStream packed = new ByteArrayOutputStream();
                ParallelGzip.writeFile(packed, data -> {
                    if (!list.writeTo(data)) throw new AssertionError("failed to append");
                    // First pass must already have consumed the original bytes.
                    release.countDown();
                });
                verify(source, packed.toByteArray());
                if (crcBytes() != before + pass * source.length) throw new AssertionError("wrong CRC path");
            }
        } finally {
            release.countDown();
        }
    }

    public static void main(String[] args) throws Exception {
        if (ParallelGzip.enabledFor(new ByteArrayOutputStream())) throw new AssertionError("memory stream");
        File f = File.createTempFile("nut-gzip", ".dat");
        try {
            try (FileOutputStream stream = new FileOutputStream(f)) {
                if (ParallelGzip.enabledFor(stream) != (Integer.getInteger("nut.gzipWorkers", 0) > 0))
                    throw new AssertionError("file switch");
            }
        } finally {
            Files.delete(f.toPath());
        }
        Random r = new Random(162783);
        int tests = 0;
        for (int size : new int[]{0, 1, 8191, 8192, 8193, block-1, block, block+1, 2*block, 3*block+1, 41*block-1}) {
            byte[] bytes = new byte[size];
            for (int kind = 0; kind < 3; kind++) {
                if (kind == 1) r.nextBytes(bytes);
                if (kind == 2) for (int i = 0; i < size; i += 3) bytes[i] = 0;
                verify(bytes, encode(bytes, false));
                verify(bytes, encode(bytes, true));
                tests += 2;
            }
        }
        shared();
        listFragments();
        lateChecksum();
        splitLists();
        failures();
        contention();
        String stats = ParallelGzip.stats();
        if (Integer.getInteger("nut.gzipWorkers", 0) > 0 && (stats.contains("gzipBlocksTotal=0 ")
                || stats.endsWith("gzipFallbacksTotal=0"))) throw new AssertionError("missing coverage " + stats);
        if (Boolean.getBoolean("nut.sharedChecksums") && ParallelGzip.workersEnabled()
                && (!stats.contains("gzipCrcBytesTotal=") || stats.contains("gzipCrcBytesTotal=0 ")))
            throw new AssertionError("no prepared checksum was used: " + stats);
        System.out.println("PASS: " + tests + " cases, failures, interrupt, 40 concurrent round trips. " + stats);
    }
}
