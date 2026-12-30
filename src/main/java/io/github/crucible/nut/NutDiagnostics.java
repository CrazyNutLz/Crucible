package io.github.crucible.nut;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Optional observations for a local, read-only status bridge. A save batch completing
 * is not a barrier, and a past barrier cannot certify the current write queue.
 * Contains only bounded primitive results, never game data or futures.
 */
public final class NutDiagnostics {
    private static final String VERSION = "1.8.1-nsm.1";
    private static volatile Window lastWindow;
    private static final AtomicReference<Saves> SAVES =
            new AtomicReference<>(new Saves(0, 0, 0, null));
    // A new barrier invalidates prior evidence, even if it never reaches finish().
    private static final AtomicReference<Object> FLUSH = new AtomicReference<>();

    private NutDiagnostics() {}

    private static final class Window {
        final long at;
        final String fields;

        Window(long at, String fields) {
            this.at = at;
            this.fields = fields;
        }
    }

    static void window(long at, long number, int ticks, double tps, double mean, double p95,
                       double p99, double max, int hundred, int saves, long dropped) {
        lastWindow = new Window(at, ",\"window\":" + number + ",\"windowTicks\":" + ticks
                + ",\"windowAtMs\":" + at + ",\"meanMs\":" + mean + ",\"p95Ms\":" + p95
                + ",\"p99Ms\":" + p99 + ",\"maxMs\":" + max + ",\"tps\":" + tps
                + ",\"over100\":" + hundred + ",\"saveTicks\":" + saves
                + ",\"droppedWindows\":" + dropped);
    }

    private static final class Result {
        final boolean ok;
        final String fields;

        Result(boolean ok, String fields) {
            this.ok = ok;
            this.fields = fields;
        }
    }

    private static final class Saves {
        final long sequence;
        final int active, stopping;
        final Result last;

        Saves(long sequence, int active, int stopping, Result last) {
            this.sequence = sequence;
            this.active = active;
            this.stopping = stopping;
            this.last = last;
        }
    }

    /** Called only at the beginning of an outer WorldSaveBatch. A negative token marks shutdown. */
    public static long beginSave(boolean closing) {
        Saves old, next;
        do {
            old = SAVES.get();
            next = new Saves(old.sequence + 1, old.active + 1, old.stopping + (closing ? 1 : 0), old.last);
        } while (!SAVES.compareAndSet(old, next));
        return closing ? -next.sequence : next.sequence;
    }

    /** Also called on exceptional exit. Never let a reporting error hide the original failure. */
    public static void endSave(long token, boolean ok, long nanos, int worlds, int gtFailures,
                               int sweepRequests, int sweepFolded) {
        Result result = null;
        try {
            StringBuilder out = new StringBuilder(320);
            out.append(",\"lastSaveId\":").append(Math.abs(token))
                    .append(",\"lastSaveAtMs\":").append(System.currentTimeMillis())
                    .append(",\"lastSaveOk\":").append(ok).append(",\"worlds\":").append(worlds);
            if (nanos >= 0) {
                out.append(",\"lastSaveMs\":").append(nanos / 1e6);
                if (ok) ParallelGzip.snapshotTotals(out);
            }
            if (gtFailures >= 0) out.append(",\"gtStopFailures\":").append(gtFailures);
            if (sweepRequests >= 0) out.append(",\"ocSweepRequests\":").append(sweepRequests)
                    .append(",\"ocSweepFolded\":").append(sweepFolded);
            result = new Result(ok, out.toString());
        } catch (RuntimeException | LinkageError ignored) {
            // Never reuse an older success for a failed or unobservable batch.
        }
        Saves old, next;
        do {
            old = SAVES.get();
            next = new Saves(old.sequence, old.active - 1, old.stopping - (token < 0 ? 1 : 0), result);
        } while (!SAVES.compareAndSet(old, next));
    }

    static void flushStarted(FlushTiming.Sample sample) {
        FLUSH.set(sample);
    }

    static void flushCompleted(FlushTiming.Sample sample, long ns, boolean interrupted) {
        // The wait loop retries interruption. Record that fact separately from completion.
        FLUSH.compareAndSet(sample, ",\"lastFlushAtMs\":" + System.currentTimeMillis()
                + ",\"lastFlushMs\":" + ns / 1e6 + ",\"lastFlushOk\":true"
                + ",\"lastFlushInterrupted\":" + interrupted);
    }

    public static String nutSnapshotV1() {
        Window window = lastWindow;
        Saves saves = SAVES.get();
        Object flush = FLUSH.get();
        long now = System.currentTimeMillis();
        String phase = saves.stopping > 0 ? "stopping" : saves.active > 0 ? "saving"
                : saves.last == null ? "unknown" : saves.last.ok ? "idle" : "failed";
        StringBuilder b = new StringBuilder(768);
        b.append("{\"v\":1,\"source\":\"core\",\"version\":\"").append(VERSION)
                .append("\",\"sampledAtMs\":").append(now)
                .append(",\"savePhase\":\"").append(phase).append('"');
        if (saves.sequence > 0) b.append(",\"saveId\":").append(saves.sequence);
        if (saves.last != null) b.append(saves.last.fields);
        if (flush instanceof String) b.append((String) flush);
        if (window != null && now - window.at >= -1000 && now - window.at <= 180000) b.append(window.fields);
        return b.append('}').toString();
    }
}
