package io.github.crucible.nut;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Random;

/** In-memory producer cost only. Matches GTNH list and gap sizes, never uses a real world. */
public final class PayloadBench {
    private static final int COUNT = 261;
    private static final int[] SIZES = {111, 13715, 11, 687751, 47, 44633, 1719};
    private final byte[][] rows = new byte[SIZES.length][];
    private final ParallelGzip.Payload[] payloads = new ParallelGzip.Payload[SIZES.length];
    private static volatile int sink;

    PayloadBench() throws IOException {
        Random random = new Random(4632);
        for (int i = 0; i < SIZES.length; ++i) {
            rows[i] = new byte[SIZES[i]];
            random.nextBytes(rows[i]);
            if (i % 2 == 1) {
                ByteArrayOutputStream source = new ByteArrayOutputStream();
                source.write(rows[i]);
                payloads[i] = new ParallelGzip.Payload(source);
            }
        }
    }

    private void encode(DataOutputStream data) throws IOException {
        for (int i = 0; i < rows.length; i++) {
            if (payloads[i] == null) data.write(rows[i]);
            else if (!payloads[i].writeTo(data)) throw new AssertionError("no encoder");
        }
    }

    private void run() throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(), packed = new ByteArrayOutputStream();
        for (byte[] bytes : rows) raw.write(bytes);
        ParallelGzip.writeFile(packed, this::encode);
        GzipTest.verify(raw.toByteArray(), packed.toByteArray());
        OutputStream discard = new OutputStream() {
            @Override public void write(int n) { sink ^= n; }
            @Override public void write(byte[] data, int off, int len) {
                if (len == 8) sink = Arrays.hashCode(data);
            }
        };
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        long[] times = new long[11], allocations = new long[11];
        for (int run = -5; run < times.length; ++run) {
            long base = mx.getThreadAllocatedBytes(tid);
            long start = System.nanoTime();
            for (int j = 0; j < COUNT; ++j) ParallelGzip.writeFile(discard, this::encode);
            long elapsed = System.nanoTime() - start;
            if (run >= 0) {
                times[run] = elapsed;
                allocations[run] = (mx.getThreadAllocatedBytes(tid) - base) / COUNT;
            }
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        System.out.printf("small=%b crc=%b files=%d bytes/file=%d medianMs=%.3f signature=%d%n",
                Boolean.getBoolean("nut.compactGzipBuffers"), Boolean.getBoolean("nut.sharedChecksums"),
                COUNT, allocations[5], times[5] / 1e6, sink);
    }

    public static void main(String[] args) throws Exception {
        new PayloadBench().run();
    }
}
