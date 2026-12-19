package io.github.crucible.nut;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.Deflater;

/**
 * Optional speculative zlib for bulk chunk packets. Never give workers a
 * packet, chunk, channel, config or mod-owned array. There is no worker wait
 * in the send path. Early writes use the original compressor immediately.
 */
public final class PacketCompression {
    static final int MIN = 64 * 1024, MAX = 1024 * 1024;
    private static final int WORKERS = Integer.getInteger("nut.packetWorkers", 0);
    public static final boolean ENABLED = WORKERS > 0 && WORKERS <= 2;
    private static final AtomicLong submitted = new AtomicLong(), hits = new AtomicLong();
    private static final AtomicLong busy = new AtomicLong(), early = new AtomicLong();
    private static final AtomicLong changed = new AtomicLong(), errors = new AtomicLong();
    private static final AtomicLong skipped = new AtomicLong();
    private static final Admission admission = ENABLED && Boolean.parseBoolean(
            System.getProperty("nut.packetBackoff", "true")) ? new Admission() : null;
    private static volatile boolean stopped;

    /**
     * A handoff is wasteful when encoding usually starts immediately. Eight
     * consecutive early sends reduce speculative copies to one probe in 16.
     * A ready result restores normal admission. This never delays a packet.
     */
    static final class Admission {
        private final AtomicInteger tooSoon = new AtomicInteger();
        private final AtomicInteger probes = new AtomicInteger();

        boolean offer() {
            return tooSoon.get() < 8 || (probes.incrementAndGet() & 15) == 0;
        }

        void early() {
            int n = tooSoon.get();
            if (n < 8) tooSoon.compareAndSet(n, n + 1);
        }

        void ready() {
            tooSoon.set(0);
        }
    }

    private PacketCompression() {}

    private static final class Pool {
        // Bound in-progress input copies and published, unclaimed results
        // separately. An unsent packet retains only a ticket, never its job.
        static final int LIMIT = WORKERS * 2;
        static final Semaphore credits = new Semaphore(LIMIT);
        static final AtomicReferenceArray<Job> results = new AtomicReferenceArray<>(LIMIT);
        static final AtomicInteger cursor = new AtomicInteger(), ids = new AtomicInteger();
        static final ThreadPoolExecutor executor = create();

        private static ThreadPoolExecutor create() {
            ThreadPoolExecutor pool = new ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<Runnable>(LIMIT), task -> {
                        Thread thread = new Thread(task, "Nut-Packet-" + ids.incrementAndGet());
                        thread.setDaemon(true);
                        thread.setPriority(Thread.NORM_PRIORITY - 1);
                        return thread;
                    });
            pool.allowCoreThreadTimeOut(true);
            return pool;
        }
    }

    /** -1 pending, -2 claimed by the sender, or a candidate result slot. */
    public static final class Ticket {
        private final AtomicInteger slot = new AtomicInteger(-1);

        private Ticket() {}

        public byte[] take(byte[] current, int level) {
            int index = slot.getAndSet(-2);
            if (index >= 0) {
                Job job = Pool.results.get(index);
                if (job != null && job.ticket == this && Pool.results.compareAndSet(index, job, null)) {
                    // A mod may have replaced or edited the packet since construction.
                    if (job.level != level || !Arrays.equals(current, job.input)) {
                        changed.incrementAndGet();
                        return null;
                    }
                    if (admission != null) admission.ready();
                    hits.incrementAndGet();
                    return job.output;
                }
            }
            if (index == -1 && admission != null) admission.early();
            early.incrementAndGet();
            return null;
        }
    }

    public static Ticket offer(byte[] bytes, int level) {
        if (!ENABLED || stopped || bytes.length < MIN || bytes.length > MAX || level < -1 || level > 9)
            return null;
        if (admission != null && !admission.offer()) {
            skipped.incrementAndGet();
            return null;
        }
        if (!Pool.credits.tryAcquire()) {
            busy.incrementAndGet();
            return null;
        }
        boolean accepted = false;
        try {
            Job job = new Job(bytes.clone(), level);
            Pool.executor.execute(job);
            accepted = true;
            submitted.incrementAndGet();
            return job.ticket;
        } catch (RejectedExecutionException | SecurityException unavailable) {
            busy.incrementAndGet();
            return null;
        } finally {
            if (!accepted) Pool.credits.release();
        }
    }

    private static final class Job implements Runnable {
        final Ticket ticket = new Ticket();
        final byte[] input;
        final int level;
        byte[] output;

        Job(byte[] input, int level) {
            this.input = input;
            this.level = level;
        }

        public void run() {
            try {
                if (stopped || ticket.slot.get() != -1) return;
                Deflater deflater = new Deflater(level);
                try {
                    deflater.setInput(input);
                    deflater.finish();
                    int n = input.length;
                    byte[] temp = new byte[n + (n >> 12) + (n >> 14) + (n >> 25) + 13];
                    int length = deflater.deflate(temp);
                    if (!deflater.finished() || deflater.getBytesRead() != n) {
                        errors.incrementAndGet();
                        return;
                    }
                    if (stopped || ticket.slot.get() != -1) return;
                    output = Arrays.copyOf(temp, length);
                } finally {
                    deflater.end();
                }
                // Overwriting an unclaimed slot only invalidates that ticket.
                // The exact ticket identity prevents ABA after index wrap.
                int index = (Pool.cursor.getAndIncrement() & Integer.MAX_VALUE) % Pool.LIMIT;
                Pool.results.set(index, this);
                if (stopped || !ticket.slot.compareAndSet(-1, index))
                    Pool.results.compareAndSet(index, this, null);
            } catch (RuntimeException failure) {
                errors.incrementAndGet();
            } finally {
                Pool.credits.release();
            }
        }
    }

    public static String stats() {
        return "packetWorkers=" + (ENABLED ? WORKERS : 0) + " packetSubmitted=" + submitted.get()
                + " packetHits=" + hits.get() + " packetBusy=" + busy.get() + " packetEarly=" + early.get()
                + " packetChanged=" + changed.get() + " packetErrors=" + errors.get() + " packetSkipped=" + skipped.get();
    }

    public static void close() {
        if (!ENABLED) return;
        stopped = true;
        Pool.executor.shutdown();
        for (int i = 0; i < Pool.LIMIT; i++) Pool.results.set(i, null);
    }

    static boolean idle() {
        return !ENABLED || Pool.credits.availablePermits() == Pool.LIMIT;
    }
}
