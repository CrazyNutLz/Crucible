package io.github.crucible.nut;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.DeflaterOutputStream;

/**
 * Anvil type 2 compression for a single already-serialized chunk. The region
 * buffer is still closed (and published) exactly once by the original writer.
 * The bounded pool never receives chunks, NBT, streams or file handles.
 */
public final class ChunkDeflater extends OutputStream {
    static final int MIN = 64 * 1024;
    static final int MAX = 4 * 1024 * 1024;
    private static final boolean ENABLED = Boolean.getBoolean("nut.parallelChunks");
    private static final AtomicLong chunks = new AtomicLong();
    private static final AtomicLong retries = new AtomicLong();
    // One idle private array in each size class. 64 + 128 + 256 + 512 KiB.
    private static final AtomicReferenceArray<byte[]> BUFFERS =
            ENABLED && Boolean.getBoolean("nut.reuseChunkBytes") && ParallelGzip.workersEnabled()
                    ? new AtomicReferenceArray<byte[]>(4) : null;
    private static final AtomicLong hits = new AtomicLong();
    private static final AtomicLong returns = new AtomicLong();
    private static final AtomicLong unjoined = new AtomicLong();
    private final OutputStream target;
    private DeflaterOutputStream serial;
    private byte[] raw;
    private int rawLength, slot = -1;
    private boolean closed;

    public static OutputStream wrap(OutputStream target) {
        return ENABLED && ParallelGzip.workersEnabled()
                ? new ChunkDeflater(target) : new DeflaterOutputStream(target);
    }

    static String stats() {
        return (BUFFERS == null ? "" : "zlibReuseTotal=" + hits.get() + " zlibReturnTotal=" + returns.get()
                + " zlibUnjoinedTotal=" + unjoined.get() + " ")
                + "zlibChunksTotal=" + chunks.get() + " zlibRetriesTotal=" + retries.get();
    }

    private ChunkDeflater(OutputStream target) {
        this.target = target;
    }

    private void checkOpen() throws IOException {
        if (closed) throw new IOException("Region stream closed");
    }

    private DeflaterOutputStream serial() throws IOException {
        if (serial == null) {
            serial = new DeflaterOutputStream(target);
            if (raw != null) {
                serial.write(raw, 0, rawLength);
                raw = null;
            }
        }
        return serial;
    }

    @Override public void write(int value) throws IOException {
        checkOpen();
        serial().write(value);
    }

    @Override public void write(byte[] input, int offset, int length) throws IOException {
        checkOpen();
        if (offset < 0 || length < 0 || offset > input.length - length) throw new IndexOutOfBoundsException();
        if (length == 0) return;
        // GTNH's batched writer can reuse its scratch array after write().
        // A subsequent write replays the private bytes through vanilla zlib.
        if (serial == null && raw == null && length >= MIN && length <= MAX) {
            rawLength = length;
            if (BUFFERS == null || length > 512 * 1024) {
                raw = Arrays.copyOfRange(input, offset, offset + length);
            } else {
                int capacity = Integer.highestOneBit(length - 1) << 1;
                slot = Integer.numberOfTrailingZeros(capacity) - 16;
                raw = BUFFERS.getAndSet(slot, null);
                if (raw == null) raw = new byte[capacity];
                else hits.incrementAndGet();
                System.arraycopy(input, offset, raw, 0, length);
            }
        } else {
            serial().write(input, offset, length);
        }
    }

    @Override public void flush() throws IOException {
        if (!closed && serial != null) serial.flush();
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        if (raw != null) {
            ParallelGzip.RegionResult encoded;
            try {
                encoded = ParallelGzip.region(raw, rawLength);
            } catch (IOException cannotCompress) {
                encoded = null;
            }
            // Concurrent blocks may compress slightly worse. Near the Anvil
            // 255-sector marker, retain exactly the legacy compressor's result.
            if (encoded != null && (encoded.size() + 5) / 4096 + 1 < 255) {
                byte[] snapshot = raw;
                raw = null;
                encoded.writeTo(target);
                target.close();
                if (slot >= 0) {
                    if (!encoded.allJoined) unjoined.incrementAndGet();
                    else if (BUFFERS.compareAndSet(slot, null, snapshot)) returns.incrementAndGet();
                }
                chunks.incrementAndGet();
                return;
            }
            retries.incrementAndGet();
        }
        serial().close();
    }
}
