package io.github.crucible.nut;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * One gzip member or zlib stream, multiple concurrent raw DEFLATE blocks. Only the producer
 * touches NBT, CRC and the destination. Workers own sealed byte buffers. They
 * cannot publish a file, reorder writes or hold up an earlier save in a queue.
 */
public final class ParallelGzip extends OutputStream {
    static final int BLOCK = 128 * 1024;
    private static final int WORKERS = Math.max(0, Math.min(4, Integer.getInteger("nut.gzipWorkers", 0)));
    private static final int WINDOW = WORKERS + 1;
    private static final CompressionActivity ACTIVITY = WORKERS > 0 && Boolean.getBoolean("nut.workerTimings")
            ? new CompressionActivity(System::nanoTime) : null;
    private static final boolean LISTS = Boolean.getBoolean("nut.sharedListBlocks");
    private static final boolean SMALL = LISTS && Boolean.getBoolean("nut.compactGzipBuffers");
    private static final boolean CHECKSUMS = Boolean.getBoolean("nut.sharedChecksums");
    private static final int SHARED_MIN = LISTS ? 4096 : BLOCK;
    private static final ArrayBlockingQueue<Codec> REUSABLE = Boolean.getBoolean("nut.reuseDeflaters")
            && WORKERS > 0 ? new ArrayBlockingQueue<Codec>(WORKERS + 2) : null;
    private static final byte[] HEADER = {31, (byte) 139, 8, 0, 0, 0, 0, 0, 0, (byte) 255};
    private static final byte[] ZLIB = {0x78, (byte) 0x9c};
    private static final AtomicLong parallelFiles = new AtomicLong();
    private static final AtomicLong completed = new AtomicLong();
    private static final Fallbacks fallbacks = new Fallbacks();
    private static final AtomicLong regionBlocks = new AtomicLong();
    private static final Fallbacks regionFallbacks = new Fallbacks();
    private static final AtomicLong sharedWrites = new AtomicLong();
    private static final AtomicLong splitDeclined = new AtomicLong();
    private static final AtomicLong sharedJobs = new AtomicLong();
    private static final AtomicLong sharedCrcBytes = new AtomicLong();
    // At most one private gather buffer in the entire process. Concurrent
    // writers never wait for it and continue using the original writes.
    private static final AtomicReference<byte[]> GATHER = WORKERS > 0 && Boolean.getBoolean("nut.coalesceGzipWrites")
            ? new AtomicReference<>(new byte[256 * 1024]) : null;
    private static final AtomicLong gatheredFiles = new AtomicLong();
    private static final AtomicLong avoidedWrites = new AtomicLong();
    private static final AtomicLong busyFiles = new AtomicLong();

    // Count only blocks actually retried by the writer. A refused shared
    // payload may instead use the ordinary stream and is not such a retry.
    private static final class Fallbacks {
        final AtomicLong rejected = new AtomicLong();
        final AtomicLong interrupted = new AtomicLong();
        final AtomicLong timeout = new AtomicLong();
        final AtomicLong failed = new AtomicLong();

        String stats(String prefix) {
            // Derive the legacy total from these same reads, even if another
            // writer is progressing. No queue sampling or extra log messages.
            long r = rejected.get(), i = interrupted.get(), t = timeout.get(), f = failed.get();
            long total = r + i + t + f;
            String counts = " " + prefix + "FallbacksTotal=" + total;
            if (total == 0) return counts;
            return counts + " " + prefix + "RejectedTotal=" + r + " " + prefix + "InterruptedTotal=" + i
                    + " " + prefix + "TimeoutTotal=" + t + " " + prefix + "WorkerFailureTotal=" + f;
        }
    }

    private static final class Pool {
        static final AtomicInteger ids = new AtomicInteger();
        static final ThreadPoolExecutor executor = create();

        static ThreadPoolExecutor create() {
            // A split ItemData image plus the two smaller shared lists can
            // fill four slots before either waiting worker is scheduled.
            // Reserve one slot for the enclosing file's ordinary block.
            // Never wait in submit; a full queue still uses the caller.
            int capacity = WORKERS * 2;
            if (WORKERS == 2 && LISTS && Boolean.getBoolean("nut.gzipBurst")) capacity++;

            ThreadPoolExecutor pool = new ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<Runnable>(capacity), task -> {
                        Thread t = new Thread(task, "Nut-Gzip-" + ids.incrementAndGet());
                        t.setDaemon(true);
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        return t;
                    });
            pool.allowCoreThreadTimeOut(true);
            return pool;
        }
    }

    /** Scratch for a validated list before the separate immutable copy.
     * One bounded estimate avoids a chain of doubled temporary arrays.
     * Capacity is a hint only. Longer names still use normal stream growth. */
    public static ByteArrayOutputStream listBuffer(int count, int type) {
        if (!SMALL || count < 512) return new ByteArrayOutputStream();
        int expected = Math.min(count, 65536) * (type == 10 ? 56 : 40);
        return new ByteArrayOutputStream(Math.min(1024 * 1024, expected));
    }

    public static boolean enabledFor(OutputStream target) {
        // Leave packet buffers and mod-defined wrappers alone.
        return WORKERS > 0 && target.getClass() == FileOutputStream.class;
    }

    static boolean workersEnabled() { return WORKERS > 0; }

    static void snapshotTotals(StringBuilder out) {
        long r = fallbacks.rejected.get(), i = fallbacks.interrupted.get();
        long t = fallbacks.timeout.get(), f = fallbacks.failed.get();
        out.append(",\"gzipFallbacksTotal\":").append(r + i + t + f)
                .append(",\"gzipTimeoutTotal\":").append(t)
                .append(",\"gzipWorkerFailureTotal\":").append(f);
    }

    public static String stats() {
        return "gzipWorkers=" + WORKERS + " gzipFilesTotal=" + parallelFiles.get()
                + " gzipBlocksTotal=" + completed.get() + " gzipSharedJobsTotal=" + sharedJobs.get()
                + " gzipSharedWritesTotal=" + sharedWrites.get() + " " + ChunkDeflater.stats()
                + " zlibBlocksTotal=" + regionBlocks.get() + regionFallbacks.stats("zlib")
                + (CHECKSUMS ? " gzipCrcBytesTotal=" + sharedCrcBytes.get() : "")
                + (GATHER == null ? "" : " gzipGatherFilesTotal=" + gatheredFiles.get()
                        + " gzipAvoidedWritesTotal=" + avoidedWrites.get() + " gzipGatherBusyTotal=" + busyFiles.get())
                + (splitDeclined.get() == 0 ? "" : " gzipSplitDeclinedTotal=" + splitDeclined.get())
                + fallbacks.stats("gzip") + (ACTIVITY == null ? "" : ACTIVITY.stats());
    }

    @FunctionalInterface
    public interface Encoder {
        void write(DataOutputStream data) throws IOException;
    }

    /** Same ownership contract as CompressedStreamTools.writeCompressed. */
    public static void writeFile(OutputStream target, Encoder encoder) throws IOException {
        try (OutputStream out = target) {
            if (WORKERS == 0) {
                try (DataOutputStream data = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(out)))) {
                    encoder.write(data);
                }
                return;
            }
            ParallelGzip gzip = new ParallelGzip(out);
            try {
                DataOutputStream data = new EncoderStream(gzip);
                encoder.write(data);
                data.flush();
                gzip.finish();
            } finally {
                // Never flush an unfinished gzip member on an exceptional path.
                gzip.releaseGather();
                gzip.cancelPending();
            }
        }
    }

    // A positive get() for every slice is the ownership barrier. cancel(false)
    // can report success while a running task is still reading the input.
    static final class RegionResult extends ByteArrayOutputStream {
        boolean allJoined = true;
        RegionResult() { super(8192); }
    }

    /** One private snapshot, at most one slice per worker plus the caller's tail. */
    static RegionResult region(byte[] raw, int length) throws IOException {
        if (length < 0 || length > raw.length) throw new IndexOutOfBoundsException();
        int parts = Math.min(WINDOW, length / (32 * 1024));
        if (parts < 2) throw new IllegalArgumentException("Expected a large chunk");
        int stride = (length + parts - 1) / parts;
        Part[] jobs = new Part[parts - 1];
        RegionResult staged = new RegionResult();
        try {
            int offset = 0;
            for (int i = 0; i < jobs.length; ++i) {
                jobs[i] = new Part(raw, offset, stride, false);
                offset += stride;
            }
            Adler32 adler = new Adler32();
            adler.update(raw, 0, length);
            byte[] tail = deflate(raw, offset, length - offset, true);
            staged.write(ZLIB);
            for (Part job : jobs) {
                staged.write(job.bytes(true));
                staged.allJoined &= job.joined;
            }
            staged.write(tail);
            // RFC 1950 uses a big-endian Adler-32 over the original bytes.
            long value = adler.getValue();
            for (int i = 3; i >= 0; --i) staged.write((int) (value >>> (8 * i)));
            return staged;
        } finally {
            for (Part job : jobs) if (job != null) job.cancel();
        }
    }

    private void cancelPending() {
        if (pending != null) for (Part part : pending) part.cancel();
    }

    /**
     * The same validated ItemData is present in every dimension. Compress its
     * exact NBT bytes once per group, at a DEFLATE block boundary.
     * Only the immutable block is shared, never the preceding or following bytes.
     */
    public static final class Payload {
        private final Block original;
        private final Part shared, second;

        public Payload(ByteArrayOutputStream source) throws IOException {
            this(source, false);
        }

        public Payload(ByteArrayOutputStream source, boolean split) throws IOException {
            original = new Block(source.size());
            source.writeTo(original);
            int n = original.size();
            boolean ok = WORKERS > 0 && n >= SHARED_MIN && n <= 4 * 1024 * 1024;
            if (ok && split && WORKERS >= 2 && n >= 4 * BLOCK) {
                // Submit at most two jobs. Workers only read disjoint ranges
                // in the sealed private array and never wait for each other.
                int half = n >>> 1;
                Part first = original.slice(0, half);
                Part last = first.future == null ? null : original.slice(half, n - half);
                if (last != null && last.future != null) {
                    shared = first;
                    second = last;
                    sharedJobs.addAndGet(2);
                } else {
                    // Never publish a half-image. A previously submitted task
                    // may still finish reading the immutable backing array.
                    shared = second = null;
                    splitDeclined.incrementAndGet();
                }
            } else {
                Part part = ok ? original.seal(true) : null;
                shared = part != null && part.future != null ? part : null;
                second = null;
                if (shared != null) sharedJobs.incrementAndGet();
            }
        }

        public boolean split() { return second != null; }

        public DataInputStream open() {
            return original.open();
        }

        public boolean writeTo(DataOutput out) throws IOException {
            if (out instanceof EncoderStream && shared != null) {
                ((EncoderStream) out).append(shared);
                if (second != null) ((EncoderStream) out).append(second);
            } else if (out instanceof EncoderStream) {
                original.writeTo((DataOutputStream) out);
            } else if (out.getClass() == DataOutputStream.class) {
                // A plain DataOutputStream can delegate to an arbitrary mod
                // stream. Never let it retain the shared registry's backing array.
                out.write(original.toByteArray());
            } else {
                return false;
            }
            return true;
        }
    }

    private static final class EncoderStream extends DataOutputStream {
        private final ParallelGzip gzip;

        EncoderStream(ParallelGzip gzip) {
            super(new BufferedOutputStream(gzip, SMALL ? 2048 : 8192));
            this.gzip = gzip;
        }

        void append(Part part) throws IOException {
            flush();
            if (gzip.current.size() != 0) {
                gzip.enqueue(gzip.current.seal(false));
                // After a shared image the next field may be just a tag ID and name.
                gzip.current = new Block(SMALL ? 128 : LISTS ? 2048 : BLOCK);
            }
            gzip.enqueue(part);
            written = (int) Math.min(Integer.MAX_VALUE, (long) written + part.length);
        }
    }

    private static final class Block extends ByteArrayOutputStream {
        Block(int initialSize) { super(initialSize); }

        DataInputStream open() { return new DataInputStream(new ByteArrayInputStream(buf, 0, count)); }

        Part slice(int offset, int length) { return new Part(buf, offset, length, true); }

        Part seal(boolean shared) { return new Part(buf, 0, count, shared); }

        byte[] finish(CRC32 crc) throws IOException {
            crc.update(buf, 0, count);
            return deflate(buf, 0, count, true);
        }
    }

    /** One exclusive lease. Never return an unfinished or failed codec to the pool. */
    private static final class Codec {
        final Deflater zip = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        final byte[] scratch = new byte[8192];
        ByteArrayOutputStream output = new ByteArrayOutputStream(8192);

        void release() {
            zip.reset();
            if (output.size() > 65536) output = new ByteArrayOutputStream(8192);
            else output.reset();
            if (!REUSABLE.offer(this)) zip.end();
        }
    }

    private static byte[] deflate(byte[] buf, int offset, int length, boolean last) throws IOException {
        return encode(buf, offset, length, last, false, 0);
    }

    private static byte[] encode(byte[] buf, int offset, int length, boolean last, boolean worker, long queued)
            throws IOException {
        if (ACTIVITY == null) return compress(buf, offset, length, last);
        ACTIVITY.enter(worker, length, queued);
        try {
            return compress(buf, offset, length, last);
        } finally {
            ACTIVITY.exit(worker);
        }
    }

    private static byte[] compress(byte[] buf, int offset, int length, boolean last) throws IOException {
        Codec codec = REUSABLE == null ? null : REUSABLE.poll();
        if (codec == null) codec = new Codec();
        Deflater zip = codec.zip;
        boolean complete = false;
        try {
            // Only chunk slices have a nonzero offset. Seed the raw compressor
            // with bytes the decoder already saw in this same stream. Never
            // require an external dictionary or share history between files.
            int history = Math.min(offset, 8192);
            if (history != 0) zip.setDictionary(buf, offset - history, history);
            zip.setInput(buf, offset, length);
            if (last) zip.finish();
            ByteArrayOutputStream result = codec.output;
            byte[] temp = codec.scratch;
            for (;;) {
                // SYNC_FLUSH terminates a non-final block on a byte boundary.
                int n = last ? zip.deflate(temp) : zip.deflate(temp, 0, temp.length, Deflater.SYNC_FLUSH);
                result.write(temp, 0, n);
                if (last ? zip.finished() : zip.needsInput() && n < temp.length) break;
                if (n == 0) throw new IOException("Deflater made no progress");
            }
            if (zip.getBytesRead() != length) throw new IOException("Unconsumed DEFLATE input");
            byte[] detached = result.toByteArray();
            complete = true;
            return detached;
        } finally {
            if (complete && REUSABLE != null) codec.release();
            else zip.end();
        }
    }

    private static final class Part {
        final byte[] buf;
        final int offset, length;
        final boolean shared;
        Future<byte[]> future;
        private byte[] stored;
        private boolean joined; // accessed only by the single region writer
        final SharedChecksum prepared;

        Part(byte[] buf, int offset, int length, boolean shared) {
            this.buf = buf;
            this.offset = offset;
            this.length = length;
            this.shared = shared;
            SharedChecksum crc = CHECKSUMS && shared ? new SharedChecksum() : null;
            this.prepared = crc;
            if (LISTS && !shared && length <= 256) {
                // A non-final RFC 1951 stored block at a byte boundary avoids a
                // task and a compressor reset for the tiny gaps between lists.
                stored = new byte[5 + length];
                stored[1] = (byte) length;
                stored[2] = (byte) (length >>> 8);
                stored[3] = (byte) ~stored[1];
                stored[4] = (byte) ~stored[2];
                System.arraycopy(buf, offset, stored, 5, length);
                return;
            }
            try {
                long offered = ACTIVITY == null ? 0 : System.nanoTime();
                future = Pool.executor.submit(() -> {
                    byte[] result = encode(buf, offset, length, false, true, offered);
                    // The encoder owns only these immutable bytes. The writer
                    // never waits for a CRC and can always scan them itself.
                    if (crc != null) crc.prepare(buf, offset, length);
                    return result;
                });
            } catch (RejectedExecutionException full) {
                // The caller compresses this block in order. Never grow the queue.
            }
        }

        void cancel() {
            if (!shared && future != null) future.cancel(false);
        }

        byte[] bytes(boolean region) throws IOException {
            if (stored != null) return stored;
            AtomicLong reason;
            if (future != null) {
                boolean waiting = ACTIVITY != null && !future.isDone();
                long start = waiting ? System.nanoTime() : 0;
                try {
                    byte[] bytes = future.get(2, TimeUnit.SECONDS);
                    if (region) joined = true;
                    if (shared) sharedWrites.incrementAndGet();
                    else (region ? regionBlocks : completed).incrementAndGet();
                    return bytes;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    reason = (region ? regionFallbacks : fallbacks).interrupted;
                } catch (TimeoutException | ExecutionException failed) {
                    if (failed.getCause() instanceof Error) throw (Error) failed.getCause();
                    Fallbacks counts = region ? regionFallbacks : fallbacks;
                    reason = failed instanceof TimeoutException ? counts.timeout : counts.failed;
                } finally {
                    if (waiting) ACTIVITY.waited(System.nanoTime() - start);
                }
                cancel();
            } else {
                reason = (region ? regionFallbacks : fallbacks).rejected;
            }
            reason.incrementAndGet();
            return deflate(buf, offset, length, false);
        }
    }

    private final OutputStream target;
    private final boolean direct;
    private byte[] gather;
    private int buffered, pieces, writes;
    private Block current;
    private ArrayDeque<Part> pending;
    private CRC32 checksum;
    private long size, foldedAt;
    private int folded;

    private ParallelGzip(OutputStream target) {
        this.target = target;
        direct = target.getClass() == FileOutputStream.class || target.getClass() == ByteArrayOutputStream.class;
        current = new Block(SMALL ? 128 : 8192);
    }

    @Override public void write(int b) throws IOException {
        if (current.size() == BLOCK) dispatch();
        current.write(b);
    }

    @Override public void write(byte[] input, int off, int len) throws IOException {
        if (off < 0 || len < 0 || off > input.length - len) throw new IndexOutOfBoundsException();
        while (len > 0) {
            if (current.size() == BLOCK) dispatch();
            int n = Math.min(BLOCK - current.size(), len);
            current.write(input, off, n);
            off += n;
            len -= n;
        }
    }

    private void dispatch() throws IOException {
        enqueue(current.seal(false));
        current = new Block(BLOCK);
    }

    private void output(byte[] bytes) throws IOException {
        if (gather == null) {
            // The public encoder can also be used with a custom output in a
            // plugin. Do not expose HEADER or reusable compressed list bytes.
            target.write(direct ? bytes : bytes.clone());
            return;
        }
        ++pieces;
        if (bytes.length > gather.length - buffered) drainGather();
        if (bytes.length >= gather.length) {
            target.write(bytes);
            ++writes;
        } else {
            System.arraycopy(bytes, 0, gather, buffered, bytes.length);
            buffered += bytes.length;
        }
    }

    private void drainGather() throws IOException {
        if (buffered == 0) return;
        target.write(gather, 0, buffered);
        buffered = 0;
        ++writes;
    }

    private void releaseGather() {
        if (gather != null) {
            byte[] leased = gather;
            gather = null;
            GATHER.set(leased);
        }
    }

    private void enqueue(Part part) throws IOException {
        if (pending == null) {
            pending = new ArrayDeque<>(WINDOW);
            checksum = new CRC32();
            // Exact file streams only. No mod-provided target can retain this array.
            if (GATHER != null && target.getClass() == FileOutputStream.class) {
                gather = GATHER.getAndSet(null);
                if (gather == null) busyFiles.incrementAndGet();
            }
            output(HEADER);
        }
        if (pending.size() >= WINDOW) output(pending.removeFirst().bytes(false));
        long ready = part.prepared == null ? -1 : part.prepared.ready();
        if (ready < 0) {
            checksum.update(part.buf, part.offset, part.length);
        } else {
            // Complete the private bytes preceding this payload, then fold
            // the prepared segment. Keep the trailer in original wire order.
            int before = SharedChecksum.shift(folded, size - foldedAt) ^ (int) checksum.getValue();
            folded = SharedChecksum.shift(before, part.length) ^ (int) ready;
            checksum.reset();
            foldedAt = size + part.length;
            sharedCrcBytes.addAndGet(part.length);
        }
        size += part.length;
        pending.addLast(part);
    }

    private void finish() throws IOException {
        if (pending == null) {
            try (GZIPOutputStream small = new GZIPOutputStream(target, 8192)) {
                current.writeTo(small);
            }
            return;
        }
        size += current.size();
        // Keep the producer busy with the tail while earlier blocks run in parallel.
        byte[] last = current.finish(checksum);
        while (!pending.isEmpty()) output(pending.removeFirst().bytes(false));
        output(last);
        byte[] trailer = new byte[8];
        long crc32 = checksum.getValue();
        if (foldedAt != 0) crc32 ^= SharedChecksum.shift(folded, size - foldedAt) & 0xffffffffL;
        for (int i = 0; i < 4; i++) {
            trailer[i] = (byte) (crc32 >>> (8 * i));
            trailer[i + 4] = (byte) (size >>> (8 * i));
        }
        output(trailer);
        if (gather != null) {
            drainGather();
            gatheredFiles.incrementAndGet();
            avoidedWrites.addAndGet(pieces - writes);
        }
        parallelFiles.incrementAndGet();
    }
}
