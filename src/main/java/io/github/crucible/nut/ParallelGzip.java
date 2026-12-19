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
import java.util.zip.Adler32;
import java.util.zip.Checksum;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * One gzip member or zlib stream, multiple independent raw DEFLATE blocks. Only the producer
 * touches NBT, CRC and the destination. Workers own sealed byte buffers. They
 * cannot publish a file, reorder writes or hold up an earlier save in a queue.
 */
public final class ParallelGzip extends OutputStream {
    static final int BLOCK = 128 * 1024;
    private static final int WORKERS = Math.max(0, Math.min(4, Integer.getInteger("nut.gzipWorkers", 0)));
    private static final int WINDOW = WORKERS + 1;
    private static final byte[] HEADER = {31, (byte) 139, 8, 0, 0, 0, 0, 0, 0, (byte) 255};
    private static final byte[] ZLIB = {0x78, (byte) 0x9c};
    private static final AtomicLong parallelFiles = new AtomicLong();
    private static final AtomicLong completed = new AtomicLong();
    private static final AtomicLong fallbacks = new AtomicLong();
    private static final AtomicLong regionBlocks = new AtomicLong();
    private static final AtomicLong regionFallbacks = new AtomicLong();
    private static final AtomicLong sharedWrites = new AtomicLong();
    private static final AtomicLong sharedJobs = new AtomicLong();

    private static final class Pool {
        static final AtomicInteger ids = new AtomicInteger();
        static final ThreadPoolExecutor executor = create();

        static ThreadPoolExecutor create() {
            ThreadPoolExecutor pool = new ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<Runnable>(WORKERS * 2), task -> {
                        Thread t = new Thread(task, "Nut-Gzip-" + ids.incrementAndGet());
                        t.setDaemon(true);
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        return t;
                    });
            pool.allowCoreThreadTimeOut(true);
            return pool;
        }
    }

    public static boolean enabledFor(OutputStream target) {
        // Leave packet buffers and mod-defined wrappers alone.
        return WORKERS > 0 && target.getClass() == FileOutputStream.class;
    }

    static boolean workersEnabled() { return WORKERS > 0; }

    public static String stats() {
        return "gzipWorkers=" + WORKERS + " gzipFilesTotal=" + parallelFiles.get()
                + " gzipBlocksTotal=" + completed.get() + " gzipSharedJobsTotal=" + sharedJobs.get()
                + " gzipSharedWritesTotal=" + sharedWrites.get() + " " + ChunkDeflater.stats()
                + " zlibBlocksTotal=" + regionBlocks.get() + " zlibFallbacksTotal=" + regionFallbacks.get()
                + " gzipFallbacksTotal=" + fallbacks.get();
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
            ParallelGzip gzip = new ParallelGzip(out, false);
            try {
                DataOutputStream data = new EncoderStream(gzip);
                encoder.write(data);
                data.flush();
                gzip.finish();
            } finally {
                gzip.cancelPending();
            }
        }
    }

    static ByteArrayOutputStream region(byte[] raw) throws IOException {
        if (WORKERS == 0 || raw.length <= BLOCK) throw new IllegalArgumentException("Expected a large chunk");
        ByteArrayOutputStream staged = new ByteArrayOutputStream(16384);
        ParallelGzip stream = new ParallelGzip(staged, true);
        try {
            stream.write(raw, 0, raw.length);
            stream.finish();
            return staged;
        } finally {
            stream.cancelPending();
        }
    }

    private void cancelPending() {
        if (pending != null) for (Part part : pending) part.cancel();
    }

    /**
     * The same validated ItemData is present in every dimension. Compress its
     * exact NBT bytes once, at a DEFLATE block boundary. No cross-save cache.
     * Only the immutable block is shared, never the preceding or following bytes.
     */
    public static final class Payload {
        private final Block original;
        private final Part shared;

        public Payload(ByteArrayOutputStream source) throws IOException {
            original = new Block(source.size());
            source.writeTo(original);
            int n = original.size();
            Part part = WORKERS > 0 && n >= BLOCK && n <= 4 * 1024 * 1024 ? new Part(original, true) : null;
            shared = part != null && part.future != null ? part : null;
            if (shared != null) sharedJobs.incrementAndGet();
        }

        public DataInputStream open() {
            return original.open();
        }

        public boolean writeTo(DataOutput out) throws IOException {
            if (out instanceof EncoderStream && shared != null) {
                ((EncoderStream) out).append(shared);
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
            super(new BufferedOutputStream(gzip));
            this.gzip = gzip;
        }

        void append(Part part) throws IOException {
            flush();
            if (gzip.current.size() != 0) gzip.dispatch();
            gzip.enqueue(part);
            written = (int) Math.min(Integer.MAX_VALUE, (long) written + part.block.size());
        }
    }

    private static final class Block extends ByteArrayOutputStream {
        Block(int initialSize) { super(initialSize); }

        DataInputStream open() { return new DataInputStream(new ByteArrayInputStream(buf, 0, count)); }

        void checksum(Checksum sum) { sum.update(buf, 0, count); }

        byte[] deflate(boolean last) throws IOException {
            Deflater zip = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            try {
                zip.setInput(buf, 0, count);
                if (last) zip.finish();
                ByteArrayOutputStream result = new ByteArrayOutputStream(16384);
                byte[] temp = new byte[16384];
                for (;;) {
                    // A non-final SYNC_FLUSH drains all output and ends on a byte
                    // boundary. A fresh deflater cannot reference earlier blocks.
                    int n = last ? zip.deflate(temp) : zip.deflate(temp, 0, temp.length, Deflater.SYNC_FLUSH);
                    result.write(temp, 0, n);
                    if (last ? zip.finished() : zip.needsInput() && n < temp.length) break;
                    if (n == 0) throw new IOException("Deflater made no progress");
                }
                if (zip.getBytesRead() != count) throw new IOException("Unconsumed DEFLATE input");
                return result.toByteArray();
            } finally {
                zip.end();
            }
        }
    }

    private static final class Part {
        final Block block;
        final boolean shared;
        Future<byte[]> future;

        Part(Block block, boolean shared) {
            this.block = block;
            this.shared = shared;
            try {
                future = Pool.executor.submit(() -> block.deflate(false));
            } catch (RejectedExecutionException full) {
                // The caller compresses this block in order. Never grow the queue.
            }
        }

        void cancel() {
            if (!shared && future != null) future.cancel(false);
        }

        byte[] bytes(boolean region) throws IOException {
            if (future != null) {
                try {
                    byte[] bytes = future.get(2, TimeUnit.SECONDS);
                    if (shared) sharedWrites.incrementAndGet();
                    else (region ? regionBlocks : completed).incrementAndGet();
                    return bytes;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (TimeoutException | ExecutionException failed) {
                    if (failed.getCause() instanceof Error) throw (Error) failed.getCause();
                }
                cancel();
            }
            (region ? regionFallbacks : fallbacks).incrementAndGet();
            return block.deflate(false);
        }
    }

    private final OutputStream target;
    private final boolean region;
    private Block current;
    private ArrayDeque<Part> pending;
    private Checksum checksum;
    private long size;

    private ParallelGzip(OutputStream target, boolean region) {
        this.target = target;
        this.region = region;
        current = new Block(region ? BLOCK : 8192);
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
        enqueue(new Part(current, false));
        current = new Block(BLOCK);
    }

    private void enqueue(Part part) throws IOException {
        if (pending == null) {
            pending = new ArrayDeque<>(WINDOW);
            checksum = region ? new Adler32() : new CRC32();
            target.write(region ? ZLIB : HEADER);
        }
        if (pending.size() >= WINDOW) target.write(pending.removeFirst().bytes(region));
        part.block.checksum(checksum);
        size += part.block.size();
        pending.addLast(part);
    }

    private void finish() throws IOException {
        if (pending == null) {
            try (GZIPOutputStream small = new GZIPOutputStream(target, 8192)) {
                current.writeTo(small);
            }
            return;
        }
        current.checksum(checksum);
        size += current.size();
        // Keep the producer busy with the tail while earlier blocks run in parallel.
        byte[] last = current.deflate(true);
        while (!pending.isEmpty()) target.write(pending.removeFirst().bytes(region));
        target.write(last);
        if (region) {
            // RFC 1950 uses a big-endian Adler-32, without an uncompressed size.
            long value = checksum.getValue();
            for (int i = 3; i >= 0; --i) target.write((int) (value >>> (8 * i)));
            return;
        }
        byte[] trailer = new byte[8];
        long crc32 = checksum.getValue();
        for (int i = 0; i < 4; i++) {
            trailer[i] = (byte) (crc32 >>> (8 * i));
            trailer[i + 4] = (byte) (size >>> (8 * i));
        }
        target.write(trailer);
        parallelFiles.incrementAndGet();
    }
}
