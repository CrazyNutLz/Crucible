package io.github.crucible.nut;

import java.util.Arrays;
import java.util.Locale;
import org.apache.logging.log4j.LogManager;

/** Optional main-thread observation, including Forge END. Never limits a tick. */
public final class TickWindow {
    private final long[] ordinary;
    private final TickSeries series;
    private final TickPacing pacing;
    private final TickMetrics history;
    private int count;
    private int saves;
    private long total, ordinaryTotal, saveTotal, peak;

    public static TickWindow create() {
        int ticks = Integer.getInteger("nut.tickReport", 0);
        return ticks < 100 || ticks > 12000 ? null : new TickWindow(ticks);
    }

    private TickWindow(int ticks) {
        ordinary = new long[ticks];
        history = TickMetrics.create(ticks);
        series = Boolean.getBoolean("nut.lab.tickSeries") ? new TickSeries(ticks) : null;
        pacing = series != null && Boolean.getBoolean("nut.lab.tickPacing") ? new TickPacing(ticks) : null;
    }

    public void record(long start, boolean autosave) {
        long end = System.nanoTime();
        long elapsed = end - start;
        if (TickProfile.PEAKS) TickProfile.ACTIVE.timedTick(end, elapsed, autosave);
        if (series != null) series.add(elapsed, autosave);
        if (pacing != null) pacing.add(start);
        if (history != null) history.sample(count + saves, end, elapsed, autosave);
        total += elapsed;
        peak = Math.max(elapsed, peak);
        if (autosave) {
            saves++;
            saveTotal += elapsed;
        } else {
            ordinary[count++] = elapsed;
            ordinaryTotal += elapsed;
        }
        TickTrial.record(elapsed, autosave, count + saves == ordinary.length);
        if (count + saves < ordinary.length) return;
        if (history != null) history.publish(saves, saveTotal);
        if (pacing != null) pacing.drain(end, LogManager.getLogger("NutPacing")::info);
        Arrays.sort(ordinary, 0, count);
        LogManager.getLogger("NutTick").info(String.format(Locale.ROOT,
                "[NutTick] ticks=%d meanMs=%.4f peakMs=%.4f ordinary=%d ordinaryMs=%.4f "
                + "medianMs=%.4f p95Ms=%.4f p99Ms=%.4f saves=%d saveTickMs=%.4f",
                ordinary.length, total / 1e6 / ordinary.length, peak / 1e6, count,
                count == 0 ? 0 : ordinaryTotal / 1e6 / count, percentile(50), percentile(95), percentile(99),
                saves, saves == 0 ? 0 : saveTotal / 1e6 / saves) + slowTicks(ordinary, count));
        if (series != null) series.drain(LogManager.getLogger("NutSeries")::info);
        count = saves = 0;
        total = ordinaryTotal = saveTotal = peak = 0;
    }

    // A single outlier can disappear even at P99 in a 6000-tick window.
    // Read only the sorted slow tail. Never compare a live tick to a budget.
    static String slowTicks(long[] sorted, int n) {
        int over = 0, hundred = 0, second = 0;
        long excess = 0L;
        for (int i = n - 1; i >= 0 && sorted[i] > 50000000L; --i) {
            ++over;
            if (sorted[i] > 100000000L) ++hundred;
            if (sorted[i] > 1000000000L) ++second;
            excess += sorted[i] - 50000000L;
        }
        return String.format(Locale.ROOT, " ordinaryPeakMs=%.4f over50=%d over100=%d over1000=%d excessMs=%.4f",
                n == 0 ? 0 : sorted[n - 1] / 1e6, over, hundred, second, excess / 1e6);
    }

    public void close() {
        if (history != null) history.close();
    }

    private double percentile(int pct) {
        return count == 0 ? 0 : ordinary[(count * pct - 1) / 100] / 1e6;
    }
}
