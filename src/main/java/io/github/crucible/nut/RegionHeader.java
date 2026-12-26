package io.github.crucible.nut;

import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.BitSet;

/** Anvil header operations. Always owned by the RegionFile opening or writing the file. */
public final class RegionHeader {
    // Reading both tables together avoids 2,048 readInt calls on every cache miss.
    // The opt-out does not bypass span validation on partial or staged regions.
    public static final boolean BULK = Boolean.parseBoolean(System.getProperty("nut.bulkRegionHeaders", "true"));
    public static final boolean TIMINGS = Boolean.getBoolean("nut.regionTimings");
    private static long opens, bulkReads, created, partials, openTime, peak;
    private static final int SECTOR = 4096;
    private static final int HEADER = SECTOR * 2;

    private RegionHeader() {}

    public static synchronized void opened(long elapsed, boolean bulk, boolean empty, boolean partial) {
        ++opens;
        if (bulk) ++bulkReads;
        if (empty) ++created;
        if (partial) ++partials;
        openTime += elapsed;
        peak = Math.max(peak, elapsed);
    }

    /** Aggregate only. Never retain a path, cache entry, file handle or world. */
    public static synchronized String stats() {
        return "opens=" + opens + " bulk=" + bulkReads + " created=" + created
                + " partial=" + partials + " openNs=" + openTime + " peakNs=" + peak
                + " regionFailures=" + RegionCommit.failures() + RegionCommit.stats();
    }

    public static int sectors(long length) throws IOException {
        if (length < HEADER) throw new EOFException("Incomplete Anvil header (" + length + " bytes)");
        // Crucible addresses sectors with a signed shift of the packed offset.
        if (length > 0x800000L * SECTOR) throw new IOException("Anvil region exceeds addressable size");
        return (int) ((length + SECTOR - 1) / SECTOR);
    }

    /** Called at offset zero. A partial last sector always needs a full validation
     * before it can be used, even when the optional bulk read path is disabled. */
    public static void read(RandomAccessFile file, int[] offsets, int[] timestamps, long partial) throws IOException {
        byte[] bytes = new byte[HEADER];
        file.readFully(bytes);
        ByteBuffer.wrap(bytes).asIntBuffer().get(offsets).get(timestamps);
        if (partial != 0 || RegionCommit.ENABLED)
            validateSpans(file, offsets, partial != 0 ? partial : file.length());
    }

    // Only structural checks. Never fill missing payload bytes with zeroes or
    // rewrite the location table. The usual stream reader still checks the codec.
    private static void validateSpans(RandomAccessFile file, int[] offsets, long size) throws IOException {
        int count = sectors(size);
        BitSet used = new BitSet(count);
        for (int i = 0; i < offsets.length; ++i) {
            int offset = offsets[i];
            if (offset == 0) continue;
            int first = offset >>> 8;
            int length = offset & 255;
            long start = (long) first * SECTOR;
            if (first < 2 || length == 0 || start + 5 > size)
                throw new IOException("Invalid Anvil location at slot " + i);
            file.seek(start);
            int payload = file.readInt();
            if (payload <= 1 || payload > Integer.MAX_VALUE - SECTOR || start + 4 + payload > size)
                throw new EOFException("Incomplete Anvil payload at slot " + i);
            if (length == 255) length = (int) ((payload + 4L) / SECTOR + 1);
            int next = used.nextSetBit(first);
            if (payload + 4L > (long) length * SECTOR || first + length > count
                    || (next >= 0 && next < first + length))
                throw new IOException("Invalid or overlapping Anvil span at slot " + i);
            used.set(first, first + length);
        }
    }

    /** Pad only on the first write, at the verified EOF. Read-only opens never
     * repair files, cache partial metadata after a failure, or change a byte. */
    public static void padOnWrite(RandomAccessFile file, long size, byte[] zeros) throws IOException {
        if (file.length() != size) throw new IOException("Anvil length changed before first write");
        int remainder = (int) (size & (SECTOR - 1));
        if (remainder != 0) {
            file.seek(size);
            file.write(zeros, 0, SECTOR - remainder);
        }
    }
}
