package io.github.crucible.nut;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Optional copy-on-write inside one ordinary Anvil file. Called only while
 * holding RegionFile's writer lock. The old location remains allocated through
 * the last header write. This is not a journal or a power-loss guarantee.
 */
public final class RegionCommit {
    public static final boolean ENABLED = Boolean.getBoolean("nut.stageRegionWrites");
    public static final boolean GUARD = Boolean.getBoolean("nut.guardRegionCache");
    /** A reported I/O failure matters even with experimental algorithms disabled. */
    public static String mode() {
        return ENABLED ? "Staged" : GUARD ? "Guarded" : "Standard";
    }
    private static final int SECTOR = 4096;
    private static final Set<File> failedDirectories = new HashSet<>();
    private static boolean unknownFailure;
    private static long appends, reuses, guardedWrites, rebound;
    private static volatile long failures;

    public static long failures() { return failures; }

    private RegionCommit() {}

    // File IO queues may consume the exception. Retain the failure independently
    // of a cache eviction or flush, but never retain a world or open file.
    public static void failed(File region) {
        failDirectory(region.getAbsoluteFile().getParentFile());
    }

    /** The chunk loader can fail before it ever opens a RegionFile. */
    public static void failedChunk(File world) {
        failDirectory(world == null ? null : new File(world, "region"));
    }

    private static synchronized void failDirectory(File regionDirectory) {
        ++failures;
        if (unknownFailure) return;
        try {
            File directory = regionDirectory == null ? null : regionDirectory.getCanonicalFile();
            if (directory == null || failedDirectories.size() >= 256) unknownFailure = true;
            else failedDirectories.add(directory);
        } catch (IOException | SecurityException cannotIdentify) {
            unknownFailure = true;
        }
    }

    public static synchronized boolean mayDetach(File world) {
        if (unknownFailure) return false;
        if (failedDirectories.isEmpty()) return true;
        if (world == null) return false;
        try {
            return !failedDirectories.contains(new File(world, "region").getCanonicalFile());
        } catch (IOException | SecurityException cannotIdentify) {
            return false;
        }
    }

    private static synchronized void done(boolean append) {
        if (append) ++appends;
        else ++reuses;
    }

    public static synchronized void guarded(boolean replaced) {
        ++guardedWrites;
        if (replaced) ++rebound;
    }

    static synchronized String stats() {
        return (ENABLED ? " stageAppends=" + appends + " stageReuses=" + reuses + " stageFailed=" + failures : "")
                + (GUARD ? " guardedWrites=" + guardedWrites + " reboundWrites=" + rebound
                        + " guardFailures=" + failures : "");
    }

    private static void encode(byte[] bytes, int value) {
        bytes[0] = (byte) (value >>> 24);
        bytes[1] = (byte) (value >>> 16);
        bytes[2] = (byte) (value >>> 8);
        bytes[3] = (byte) value;
    }

    private static void word(RandomAccessFile file, int pos, int value, byte[] bytes) throws IOException {
        encode(bytes, value);
        file.seek(pos);
        file.write(bytes, 0, 4);
        if (file.getFilePointer() != pos + 4) throw new IOException("Short Anvil header write");
    }

    private static void restore(RandomAccessFile file, int pos, int value, byte[] bytes, IOException failure) {
        try {
            word(file, pos, value, bytes);
        } catch (IOException second) {
            if (second != failure) failure.addSuppressed(second);
        }
    }

    /** Returns the number of bytes appended. The allocation map is validated on open. */
    public static int write(RandomAccessFile file, List<Boolean> free, int[] offsets, int[] timestamps,
                            int slot, int previousSize, byte[] data, int length, int needed, int now,
                            byte[] zeros) throws IOException {
        int size = free.size();
        int old = offsets[slot] >>> 8;
        if (length <= 0 || length > data.length || length > Integer.MAX_VALUE - SECTOR - 5
                || needed != (length + 5) / SECTOR + 1 || size < 2 || file.length() != size * (long) SECTOR
                || (previousSize == 0 ? offsets[slot] != 0 : old < 2 || previousSize < 0 || previousSize > size - old))
            throw new IOException("Inconsistent Anvil allocation before staged write");

        int first = size;
        for (int i = 2, run = 0; i < size; ++i) {
            if (!free.get(i) || (i >= old && i < old + previousSize)) run = 0;
            else if (++run == needed) {
                first = i + 1 - needed;
                break;
            }
        }
        int end = first + needed;
        if (end > 0x800000) throw new IOException("Staged Anvil write exceeds region address space");
        boolean append = first == size;
        if (append && free instanceof ArrayList) ((ArrayList<?>) free).ensureCapacity(end);

        byte[] bytes = new byte[5];
        encode(bytes, length + 1);
        bytes[4] = 2; // Anvil zlib
        file.seek(first * (long) SECTOR);
        file.write(bytes, 0, 5);
        file.write(data, 0, length);
        if (append) file.write(zeros, 0, needed * SECTOR - length - 5);
        long after = append ? end * (long) SECTOR : first * (long) SECTOR + length + 5;
        if (file.getFilePointer() != after || file.length() != Math.max(end, size) * (long) SECTOR)
            throw new IOException("Short Anvil data write");

        int location = (first << 8) | Math.min(needed, 255);
        int pos = 4 * slot;
        boolean publishing = false;
        try {
            word(file, SECTOR + pos, now, bytes);
            publishing = true;
            word(file, pos, location, bytes);
        } catch (IOException failure) {
            // A partial header write can itself fail to roll back. Report both
            // errors and prevent the original handle from committing again.
            if (publishing) restore(file, pos, offsets[slot], bytes, failure);
            restore(file, SECTOR + pos, timestamps[slot], bytes, failure);
            throw failure;
        }

        offsets[slot] = location;
        timestamps[slot] = now;
        for (int i = first; i < end; ++i) {
            if (append) free.add(false);
            else free.set(i, false);
        }
        for (int i = 0; i < previousSize; ++i) free.set(old + i, true);
        done(append);
        return append ? needed * SECTOR : 0;
    }
}
