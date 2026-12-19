package io.github.crucible.nut;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;

/** Real lab metadata, no file IO in the timed loop. Do not compare to tick timings. */
public final class GzipBench {
    private static volatile long blackhole;
    private static final int WORLDS = 261;

    private static final class Sink extends OutputStream {
        long bytes;
        public void write(int b) { bytes++; }
        public void write(byte[] b, int off, int len) { bytes += len; }
    }

    private static long pass(byte[][] parts, boolean verify) throws Exception {
        ParallelGzip.Payload[] images = new ParallelGzip.Payload[3];
        for (int i = 0; i < 3; i++) {
            ByteArrayOutputStream copy = new ByteArrayOutputStream();
            copy.write(parts[2 * i + 1]);
            images[i] = new ParallelGzip.Payload(copy);
        }
        Sink sink = new Sink();
        for (int i = 0; i < WORLDS; i++) {
            ByteArrayOutputStream packed = verify && i % 52 == 0 ? new ByteArrayOutputStream() : null;
            parts[0][0] = (byte) i; // vary bytes on both sides of the reused blocks
            parts[6][0] = (byte) ~i;
            ParallelGzip.writeFile(packed == null ? sink : packed, data -> {
                for (int k = 0; k < 3; k++) {
                    data.write(parts[2 * k]);
                    if (!images[k].writeTo(data)) throw new IOException("unexpected encoder");
                }
                data.write(parts[6]);
            });
            if (packed != null) {
                ByteArrayOutputStream plain = new ByteArrayOutputStream();
                for (byte[] part : parts) plain.write(part);
                GzipTest.verify(plain.toByteArray(), packed.toByteArray());
            }
        }
        return sink.bytes;
    }

    public static void main(String[] args) throws Exception {
        byte[][] parts = new byte[7][];
        try (DataInputStream in = new DataInputStream(Files.newInputStream(Paths.get(args[0])))) {
            for (int i = 0; i < parts.length; i++) {
                int n = in.readInt();
                if (n <= 0 || n > 4194304) throw new IOException("lab format");
                in.readFully(parts[i] = new byte[n]);
            }
        }
        com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        long[] times = new long[9], bytes = new long[times.length], sizes = new long[times.length];
        pass(parts, true);
        for (int i = -4; i < times.length; i++) {
            long before = memory.getThreadAllocatedBytes(tid);
            long start = System.nanoTime();
            long size = pass(parts, false);
            long elapsed = System.nanoTime() - start;
            long allocated = memory.getThreadAllocatedBytes(tid) - before;
            blackhole += size;
            if (i >= 0) {
                times[i] = elapsed;
                bytes[i] = allocated;
                sizes[i] = size;
            }
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        Arrays.sort(sizes);
        System.out.printf(Locale.ROOT, "%d files, lists=%s pool=%s medianMs=%.3f producerMiB=%.3f bytesPerFile=%.1f%n",
                WORLDS, Boolean.getBoolean("nut.sharedListBlocks"), Boolean.getBoolean("nut.reuseDeflaters"),
                times[4] / 1e6, bytes[4] / 1048576.0, sizes[4] * 1.0 / WORLDS);
        System.out.println(ParallelGzip.stats());
    }
}
