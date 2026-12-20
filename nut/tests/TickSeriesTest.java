package io.github.crucible.nut;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.CRC32;

public final class TickSeriesTest {
    private static void need(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void check(int n) {
        TickSeries series = new TickSeries(n);
        List<String> lines = new ArrayList<>();
        long[] source = new long[n];
        try {
            series.drain(lines::add);
            throw new AssertionError();
        } catch (IllegalStateException expected) {
            need(lines.isEmpty());
        }
        for (int window = 1; window <= 3; window++) {
            for (int i = 0; i < n; ++i) {
                boolean save = window == 1 ? i == n - 1 : window == 3 && i % 3 == 0;
                long value = i == 0 ? 0 : i == n - 1 ? Long.MAX_VALUE : window * 4000000007L + i;
                source[i] = save ? ~value : value;
                series.add(value, save);
            }
            series.drain(lines::add);
            need(lines.size() == (n + 127) / 128);
            ByteBuffer restored = ByteBuffer.allocate(n * 8);
            for (String line : lines) {
                need(line.startsWith("[NutSeries] window=" + window + " offset=" + restored.position() / 8 + " "));
                need(line.length() < 1500);
                restored.put(Base64.getDecoder().decode(line.split(" ns=", 2)[1]));
            }
            need(!restored.hasRemaining());
            CRC32 crc = new CRC32();
            crc.update(restored.array());
            for (String line : lines) need(line.contains(" crc32=" + crc.getValue() + " "));
            restored.flip();
            long[] got = new long[n];
            restored.asLongBuffer().get(got);
            need(Arrays.equals(source, got));
            lines.clear();
        }
    }

    public static void main(String[] args) {
        for (int n : new int[]{100, 127, 128, 129, 600, 6000, 12000}) check(n);
        System.out.println("PASS: ordered tick series, chunk boundaries, save markers, checksum and successive windows");
    }
}
