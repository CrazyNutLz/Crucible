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
 * Optional speculative zlib for bulk and single chunk packets. Never give workers a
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
    private static final boolean BUFFERS = ENABLED && Boolean.getBoolean("nut.packetBuffers");
    private static final AtomicLong bufferReuse = new AtomicLong(), codecReuse = new AtomicLong();
    private static final Admission admission = ENABLED && Boolean.parseBoolean(
            System.getProperty("nut.packetBackoff", "true")) ? new Admission() : null;
    public static final boolean SINGLES = ENABLED && Boolean.getBoolean("nut.packetSingles");
    // Early single writes must not suppress the bulk packet trial, or vice versa.
    private static final Admission singleAdmission = SINGLES && admission != null ? new Admission() : null;
    // At most LIMIT active jobs plus LIMIT published results. A sender
    // comparing a claimed result keeps its private slot until the check ends.
    private static final PacketInputs INPUTS = ENABLED && Boolean.getBoolean("nut.packetInputs")
            ? new PacketInputs(WORKERS * 4) : null;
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

    /** Nothing here is shared with a sender. A ticket only publishes an exact copy. */
    private static final class Worker extends Thread {
        private Deflater codec;
        private int currentLevel;
        private byte[] temp;

        Worker(Runnable task, String name) {
            super(task, name);
        }

        Deflater codec(int level) {
            if (codec == null || currentLevel != level) {
                release();
                codec = new Deflater(level);
                currentLevel = level;
            } else {
                codecReuse.incrementAndGet();
            }
            return codec;
        }

        byte[] buffer(int bound) {
            if (temp == null || temp.length < bound) temp = new byte[bound];
            else bufferReuse.incrementAndGet();
            return temp;
        }

        void release() {
            if (codec == null) return;
            Deflater old = codec;
            codec = null;
            old.end();
        }

        @Override public void run() {
            try {
                super.run();
            } finally {
                temp = null;
                release();
            }
        }
    }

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
                        String name = "Nut-Packet-" + ids.incrementAndGet();
                        Thread thread = BUFFERS ? new Worker(task, name) : new Thread(task, name);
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

        private final Admission feedback;

        private Ticket(Admission feedback) { this.feedback = feedback; }

        public byte[] take(byte[] current, int level) {
            int index = slot.getAndSet(-2);
            if (index >= 0) {
                Job job = Pool.results.get(index);
                if (job != null && job.ticket == this && Pool.results.compareAndSet(index, job, null)) {
                    try {
                        // A mod may have replaced or edited the packet since construction.
                        if (job.level != level || !Arrays.equals(current, job.input)) {
                            changed.incrementAndGet();
                            return null;
                        }
                        if (feedback != null) feedback.ready();
                        hits.incrementAndGet();
                        return job.output;
                    } finally {
                        job.release();
                    }
                }
            }
            if (index == -1 && feedback != null) feedback.early();
            early.incrementAndGet();
            return null;
        }
    }

    public static Ticket offerSingle(byte[] bytes) {
        return SINGLES && bytes != null ? offer(bytes, 4, singleAdmission) : null;
    }

    public static Ticket offer(byte[] bytes, int level) {
        return offer(bytes, level, admission);
    }

    private static Ticket offer(byte[] bytes, int level, Admission feedback) {
        if (!ENABLED || stopped || bytes.length < MIN || bytes.length > MAX || level < -1 || level > 9)
            return null;
        if (feedback != null && !feedback.offer()) {
            skipped.incrementAndGet();
            return null;
        }
        if (!Pool.credits.tryAcquire()) {
            busy.incrementAndGet();
            return null;
        }
        boolean accepted = false;
        PacketInputs.Copy copy = null;
        try {
            if (INPUTS != null) {
                copy = INPUTS.borrow(bytes);
                if (copy == null) {
                    busy.incrementAndGet();
                    return null;
                }
            }
            Job job = new Job(copy == null ? bytes.clone() : copy.bytes(), level, feedback, copy);
            Pool.executor.execute(job);
            accepted = true;
            submitted.incrementAndGet();
            return job.ticket;
        } catch (RejectedExecutionException | SecurityException unavailable) {
            busy.incrementAndGet();
            return null;
        } finally {
            if (!accepted) {
                if (copy != null) INPUTS.release(copy);
                Pool.credits.release();
            }
        }
    }

    private static final class Job implements Runnable {
        final Ticket ticket;
        final byte[] input;
        final int level;
        byte[] output;

        final PacketInputs.Copy copy;

        Job(byte[] input, int level, Admission feedback, PacketInputs.Copy copy) {
            this.copy = copy;
            this.ticket = new Ticket(feedback);
            this.input = input;
            this.level = level;
        }

        void release() {
            if (copy != null) INPUTS.release(copy);
        }

        public void run() {
            boolean published = false;
            Worker worker = BUFFERS && Thread.currentThread() instanceof Worker ? (Worker) Thread.currentThread() : null;
            try {
                if (stopped || ticket.slot.get() != -1) return;
                Deflater deflater = worker == null ? new Deflater(level) : worker.codec(level);
                try {
                    deflater.setInput(input);
                    deflater.finish();
                    int n = input.length;
                    int bound = n + (n >> 12) + (n >> 14) + (n >> 25) + 13;
                    byte[] temp = worker == null ? new byte[bound] : worker.buffer(bound);
                    int length = deflater.deflate(temp, 0, bound);
                    if (!deflater.finished() || deflater.getBytesRead() != n) {
                        if (worker != null) worker.release();
                        errors.incrementAndGet();
                        return;
                    }
                    if (stopped || ticket.slot.get() != -1) return;
                    output = Arrays.copyOf(temp, length);
                } finally {
                    if (worker == null) deflater.end();
                    else if (worker.codec != null) deflater.reset();
                }
                // Overwriting an unclaimed slot only invalidates that ticket.
                // The exact ticket identity prevents ABA after index wrap.
                int index = (Pool.cursor.getAndIncrement() & Integer.MAX_VALUE) % Pool.LIMIT;
                if (INPUTS == null) {
                    Pool.results.set(index, this);
                } else {
                    // After this exchange only the thread removing a result
                    // owns its input, whether by take, eviction or shutdown.
                    Job evicted = Pool.results.getAndSet(index, this);
                    published = true;
                    if (evicted != null) evicted.release();
                }
                if ((stopped || !ticket.slot.compareAndSet(-1, index))
                        && Pool.results.compareAndSet(index, this, null)) release();
            } catch (RuntimeException failure) {
                if (worker != null) worker.release();
                errors.incrementAndGet();
            } finally {
                if (!published) release();
                Pool.credits.release();
            }
        }
    }

    public static String stats() {
        return "packetWorkers=" + (ENABLED ? WORKERS : 0) + " packetSubmitted=" + submitted.get()
                + " packetHits=" + hits.get() + " packetBusy=" + busy.get() + " packetEarly=" + early.get()
                + " packetChanged=" + changed.get() + " packetErrors=" + errors.get() + " packetSkipped=" + skipped.get()
                + " packetBufferReuse=" + bufferReuse.get() + " packetCodecReuse=" + codecReuse.get()
                + (INPUTS == null ? "" : INPUTS.stats());
    }

    public static void close() {
        if (!ENABLED) return;
        stopped = true;
        Pool.executor.shutdown();
        if (INPUTS != null) INPUTS.close();
        for (int i = 0; i < Pool.LIMIT; i++) Pool.results.set(i, null);
    }

    static int borrowedInputs() {
        return INPUTS == null ? 0 : INPUTS.borrowed();
    }

    static boolean idle() {
        return !ENABLED || Pool.credits.availablePermits() == Pool.LIMIT;
    }
}
