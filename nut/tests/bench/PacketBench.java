package io.github.crucible.nut;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.lang.management.ThreadInfo;
import java.util.Random;
import java.util.zip.Deflater;

/**
 * Synthetic in-memory pipeline, not a network or TPS benchmark. No sleeps.
 * 0 means ordinary immediate zlib. 1 offers and consumes immediately.
 * Wider windows simulate a backlog of already captured bulk packets.
 */
public final class PacketBench {
    private static final int COUNT = 80;
    private static final byte[][] INPUT = new byte[COUNT][];
    private static final byte[][] EXPECTED = new byte[COUNT][];
    private static volatile int sink;

    private static byte[] serial(Deflater codec, byte[] input) {
        codec.reset();
        codec.setInput(input);
        codec.finish();
        int n = input.length;
        byte[] buffer = new byte[n + (n >> 12) + (n >> 14) + (n >> 25) + 13];
        int len = codec.deflate(buffer);
        if (!codec.finished()) throw new AssertionError("zlib incomplete");
        return Arrays.copyOf(buffer, len);
    }

    private static int run(Deflater codec, int width) {
        PacketCompression.Ticket[] pending = new PacketCompression.Ticket[COUNT];
        int hits = 0, bytes = 0;
        for (int i = 0; i < width; i++) pending[i] = PacketCompression.offer(INPUT[i], 2);
        for (int i = 0; i < COUNT; i++) {
            byte[] data = pending[i] == null ? null : pending[i].take(INPUT[i], 2);
            if (data == null) data = serial(codec, INPUT[i]);
            else hits++;
            if (!Arrays.equals(EXPECTED[i], data)) throw new AssertionError("wrong bytes " + i);
            bytes += data.length;
            if (width > 0 && i + width < COUNT) pending[i + width] = PacketCompression.offer(INPUT[i + width], 2);
        }
        sink = bytes;
        return hits;
    }

    private static long[] workers(com.sun.management.ThreadMXBean memory) {
        long[] ids = memory.getAllThreadIds();
        ThreadInfo[] info = memory.getThreadInfo(ids);
        int n = 0;
        for (int i = 0; i < ids.length; ++i) {
            if (info[i] != null && info[i].getThreadName().startsWith("Nut-Packet-")) ids[n++] = ids[i];
        }
        if (n != Integer.getInteger("nut.packetWorkers", 0)) throw new AssertionError("workers not warmed up");
        return Arrays.copyOf(ids, n);
    }

    private static long allocated(com.sun.management.ThreadMXBean memory, long[] ids) {
        long total = 0;
        for (long id : ids) {
            long bytes = memory.getThreadAllocatedBytes(id);
            if (bytes < 0) throw new AssertionError("worker allocation unavailable");
            total += bytes;
        }
        return total;
    }

    public static void main(String[] args) {
        if (!PacketCompression.ENABLED) throw new IllegalStateException("enable packet workers");
        Random r = new Random(710);
        Deflater codec = new Deflater(2);
        try {
            for (int i = 0; i < COUNT; i++) {
                byte[] raw = INPUT[i] = new byte[262144];
                r.nextBytes(raw);
                for (int p = 0; p < raw.length; p += 4096) {
                    Arrays.fill(raw, p, p + 3072, (byte) (r.nextInt(8)));
                    for (int j = 3072; j < 3584; j++) raw[p + j] &= 3;
                }
                EXPECTED[i] = serial(codec, raw);
            }
            int[] modes = {0, 1, 2, 4};
            long[][] times = new long[4][7], alloc = new long[4][7], hits = new long[4][7];
            com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            long tid = Thread.currentThread().getId();
            long[][] workerAlloc = new long[4][7];
            long[] readers = null;
            for (int pass = -3; pass < 7; pass++) {
                if (pass == 0) readers = workers(memory);
                for (int i = 0; i < modes.length; i++) {
                    int m = (pass + i) & 3;
                    long baseline = pass >= 0 ? allocated(memory, readers) : 0;
                    long before = memory.getThreadAllocatedBytes(tid);
                    long start = System.nanoTime();
                    int ready = run(codec, modes[m]);
                    long elapsed = System.nanoTime() - start;
                    if (pass >= 0) {
                        times[m][pass] = elapsed;
                        alloc[m][pass] = memory.getThreadAllocatedBytes(tid) - before;
                        hits[m][pass] = ready;
                    }
                    long deadline = System.nanoTime() + 5000000000L;
                    while (!PacketCompression.idle()) {
                        if (System.nanoTime() - deadline >= 0) throw new AssertionError("pending workers");
                        Thread.yield();
                    }
                    if (pass >= 0) workerAlloc[m][pass] = allocated(memory, readers) - baseline;
                }
            }
            for (int m = 0; m < modes.length; m++) {
                Arrays.sort(times[m]);
                Arrays.sort(alloc[m]);
                Arrays.sort(hits[m]);
                Arrays.sort(workerAlloc[m]);
                System.out.printf(Locale.ROOT, "width=%d packets=%d elapsedMs=%.3f producerMiB=%.2f workerMiB=%.2f ready=%d bytes=%d%n",
                        modes[m], COUNT, times[m][3] / 1e6, alloc[m][3] / 1048576.0, workerAlloc[m][3] / 1048576.0, hits[m][3], sink);
            }
            System.out.println(PacketCompression.stats());
        } finally {
            codec.end();
            PacketCompression.close();
        }
    }
}
