package io.github.crucible.nut;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/**
 * Opt-in lab trace of the values already measured by TickWindow, in original
 * order. No game state, IDs or wall-clock timestamps. Negative values encode
 * the complement of a save duration so zero is unambiguous. Delay formatting
 * and output until the end of a reporting window.
 */
final class TickSeries {
    private static final int CHUNK = 128 * Long.BYTES;
    private final ByteBuffer values;
    private int window;

    TickSeries(int ticks) {
        values = ByteBuffer.allocate(Math.multiplyExact(ticks, Long.BYTES));
    }

    void add(long nanos, boolean save) {
        values.putLong(save ? ~nanos : nanos);
    }

    void drain(Consumer<String> logger) {
        drain("NutSeries", logger);
    }

    void drain(String name, Consumer<String> logger) {
        if (values.hasRemaining()) throw new IllegalStateException("Partial tick series");
        ++window;
        CRC32 crc = new CRC32();
        crc.update(values.array());
        values.flip();
        while (values.hasRemaining()) {
            int index = values.position() / Long.BYTES;
            byte[] data = new byte[Math.min(CHUNK, values.remaining())];
            values.get(data);
            logger.accept("[" + name + "] window=" + window + " offset=" + index + " crc32=" + crc.getValue()
                    + " ns=" + Base64.getEncoder().encodeToString(data));
        }
        values.clear();
    }
}
