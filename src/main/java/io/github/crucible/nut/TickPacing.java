package io.github.crucible.nut;

import java.util.function.Consumer;

/**
 * Optional lab observation of the time from one tick start to the next.
 * Derive intervals from MinecraftServer's existing monotonic readings. Take
 * a bracketed wall-clock marker once per window for matching local GC logs.
 * No tick scheduling or gameplay decision consults this data.
 */
final class TickPacing {
    private final TickSeries intervals;
    private long first, previous;
    private boolean started;
    private int window;

    TickPacing(int ticks) {
        intervals = new TickSeries(ticks);
    }

    void add(long start) {
        if (!started) {
            first = previous = start;
            started = true;
        }
        intervals.add(start - previous, false);
        previous = start;
    }

    void drain(long end, Consumer<String> logger) {
        long left = System.nanoTime();
        long epoch = System.currentTimeMillis();
        long right = System.nanoTime();
        publish(end, left, epoch, right, logger);
    }

    void publish(long end, long left, long epoch, long right, Consumer<String> logger) {
        long width = right - left;
        long fromEnd = left - end + width / 2;
        intervals.drain("NutGap", logger);
        logger.accept("[NutClock] window=" + (++window) + " relativeStartNs=" + (previous - first)
                + " epochMs=" + epoch + " fromEndNs=" + fromEnd + " widthNs=" + width);
    }
}
