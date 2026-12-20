package io.github.crucible.nut;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public final class TickPacingTest {
    private static void need(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        TickPacing timing = new TickPacing(129);
        long origin = Long.MAX_VALUE - 100;
        long start = origin;
        List<String> lines = new ArrayList<>();
        long[] gaps = new long[129];
        for (int w = 1; w <= 3; w++) {
            for (int i = 0; i < gaps.length; ++i) {
                gaps[i] = i == 0 ? (w == 1 ? 0 : 143000001) : 50000000 + i;
                start += gaps[i];
                timing.add(start);
            }
            long end = start + 140000001L;
            timing.publish(end, end + 100, 100000L * w, end + 305, lines::add);
            need(lines.size() == 3 && lines.get(0).startsWith("[NutGap] window=" + w + " offset=0 "));
            int index = 0;
            for (int k = 0; k < 2; k++) {
                byte[] raw = Base64.getDecoder().decode(lines.get(k).split(" ns=", 2)[1]);
                ByteBuffer buf = ByteBuffer.wrap(raw);
                while (buf.hasRemaining()) need(gaps[index++] == buf.getLong());
            }
            need(index == gaps.length);
            need(lines.get(2).equals("[NutClock] window=" + w + " relativeStartNs=" + (start - origin)
                    + " epochMs=" + 100000L * w + " fromEndNs=202 widthNs=205"));
            lines.clear();
        }
        System.out.println("PASS: ordered tick starts, first after save, monotonic wrap and clock brackets");
    }
}
