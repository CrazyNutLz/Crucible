package io.github.crucible.nut;

import java.util.Random;
import java.util.zip.CRC32;

public final class SharedChecksumTest {
    public static void main(String[] args) {
        Random random = new Random(0x1928L);
        byte[] source = new byte[4 * 1024 * 1024 + 128];
        random.nextBytes(source);
        CRC32 expected = new CRC32();
        int crc = 0;
        long total = 0;
        for (int i = 0; i < 10000; ++i) {
            int size = i < 23 ? 1 << i : i % 23 == 0 ? 0 : random.nextInt(13000);
            int off = random.nextInt(source.length - size);
            SharedChecksum prepared = new SharedChecksum();
            if (prepared.ready() != -1) throw new AssertionError("premature result");
            prepared.prepare(source, off, size);
            expected.update(source, off, size);
            total += size;
            crc = SharedChecksum.shift(crc, size) ^ (int) prepared.ready();
            if (crc != (int) expected.getValue()) throw new AssertionError("CRC mismatch at " + i);
        }
        // Verify lengths beyond one gzip trailer's modulo-2^32 ISIZE.
        for (int i = 0; i < 31; ++i) {
            long length = 1L << (31 + i);
            int twice = SharedChecksum.shift(SharedChecksum.shift(crc, length), length);
            if (twice != SharedChecksum.shift(crc, length << 1)) throw new AssertionError("length truncated");
        }
        try {
            SharedChecksum.shift(0, -1);
            throw new AssertionError("negative size");
        } catch (IllegalArgumentException expectedError) { }
        System.out.println("PASS: 10000 CRC-32 segments match JDK, " + total + " bytes, including empty slices");
    }
}
