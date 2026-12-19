package io.github.crucible.nut;

import java.util.zip.CRC32;

/** CRC-32 of one immutable uncompressed payload. No compressor or file state. */
final class SharedChecksum {
    // -1 is outside the unsigned 32-bit result range.
    private volatile long value = -1;

    void prepare(byte[] data, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(data, offset, length);
        value = crc.getValue();
    }

    long ready() { return value; }

    /** CRC(A || B) = shift(CRC(A), bytes(B)) XOR CRC(B), for gzip CRC-32. */
    static int shift(int crc, long bytes) {
        if (bytes < 0) throw new IllegalArgumentException("negative length");
        for (int bit = 0; bytes != 0 && crc != 0; ++bit, bytes >>>= 1) {
            if ((bytes & 1) != 0) crc = apply(Powers.TABLE[bit], crc);
        }
        return crc;
    }

    private static int apply(int[] matrix, int value) {
        int result = 0;
        while (value != 0) {
            result ^= matrix[Integer.numberOfTrailingZeros(value)];
            value &= value - 1;
        }
        return result;
    }

    private static final class Powers {
        // Column i is the transformed bit 1 << i. Start with one zero
        // byte under the reflected IEEE polynomial, then double the length.
        static final int[][] TABLE = powers();

        static int[][] powers() {
            int[][] table = new int[63][32];
            for (int i = 0; i < 32; ++i) {
                int bit = 1 << i;
                for (int step = 0; step < 8; ++step)
                    bit = (bit >>> 1) ^ ((bit & 1) == 0 ? 0 : 0xedb88320);
                table[0][i] = bit;
            }
            for (int n = 1; n < table.length; ++n)
                for (int i = 0; i < 32; ++i)
                    table[n][i] = apply(table[n - 1], table[n - 1][i]);
            return table;
        }
    }
}
