package io.github.crucible.nut;

import java.io.IOException;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.file.Paths;
import java.util.concurrent.locks.LockSupport;
import org.apache.logging.log4j.LogManager;

import io.github.crucible.nut.StallWatch.Event;

/** Low frequency observer. All stack inspection, formatting and I/O happen here. */
final class StallHistory implements Runnable {
    static final String HEADER = "epochMs,runMs,id,tick,kind,elapsedNs,phase,phaseNs,networkPhase,networkNs,handler,packet,"
            + "managers,packets,errors,state,lock,dropped,writeFailures,sampleFailures,"
            + String.join("Ns,", StallWatch.PHASES) + "Ns,frames\n";
    private static final int[] OFFSETS_MS = {400, 800, 2000, 5000, 12000, 24000};
    private static final int DEPTH = 24;
    private final StallWatch watch;
    private final TickMetrics.History ring;
    private ThreadMXBean bean;
    private long id, due, writeFailures, sampleFailures;
    private int count;

    StallHistory(StallWatch watch) {
        this.watch = watch;
        ring = new TickMetrics.History(Paths.get("logs", "CrucibleNut"), 1024 * 1024, 4, "stalls-", HEADER);
    }

    public void run() {
        append(new Event("ready", 0, 0, 0));
        HotSamples samples = null;
        try {
            samples = HotSamples.create(watch, this::read);
        } catch (RuntimeException | LinkageError problem) {
            warning("periodic-init", problem);
        }
        for (;;) {
            boolean done = watch.closing() || !watch.owner.isAlive();
            if (!done) observe();
            Event e = watch.poll();
            if (e != null) append(e);
            else if (done) break;
            else {
                if (samples != null) samples.observe(System.nanoTime());
                LockSupport.parkNanos(samples == null ? 100_000_000L : samples.sleepNanos());
                Thread.interrupted(); // A stray interrupt must not spin the observer.
            }
        }
    }

    private void observe() {
        long section = watch.current();
        if (section == 0) return;
        if (section != id) {
            id = section;
            due = OFFSETS_MS[0] * 1_000_000L;
            count = 0;
        }
        long elapsed = watch.elapsed();
        if (elapsed < due || count == OFFSETS_MS.length) return;
        // Do not catch up in a burst after a long pause or a delayed write.
        if (++count < OFFSETS_MS.length)
            due = Math.max(elapsed + 400_000_000L, OFFSETS_MS[count] * 1_000_000L);
        try {
            Event e = watch.capture(id, this::read);
            if (e != null) append(e);
        } catch (RuntimeException | LinkageError unavailable) {
            if (++sampleFailures == 1) warning("stack", unavailable);
        }
    }

    interface Sampler {
        void read(Thread owner, Event e);
    }

    void read(Thread owner, Event e) {
        if (bean == null) bean = ManagementFactory.getThreadMXBean();
        ThreadInfo info = bean.getThreadInfo(owner.getId(), DEPTH);
        if (info == null) throw new IllegalStateException();
        e.state = info.getThreadState().name();
        LockInfo lock = info.getLockInfo();
        if (lock != null) e.lock = lock.getClassName();
        e.frames = frames(info.getStackTrace());
    }

    private void append(Event e) {
        try {
            ring.append(row(e, watch.runMs, watch.dropped(), writeFailures, sampleFailures));
        } catch (IOException | RuntimeException | LinkageError problem) {
            if (++writeFailures == 1 || writeFailures % 600 == 0) warning("write", problem);
        }
    }

    static void warning(String stage, Throwable problem) {
        warning(stage, symbol(problem.getClass().getName()));
    }

    static void warning(String stage, String reason) {
        try {
            LogManager.getLogger("NutStall").warn("[NutStall] unavailable=" + stage + " reason=" + reason);
        } catch (RuntimeException | LinkageError ignored) {
            // Logging may itself be unavailable during shutdown.
        }
    }

    // Accept JVM symbols only. No file names, module locations, channel names,
    // thread names, exception text, class loader labels or payload formatting.
    static String symbol(String name) {
        if (name == null || name.isEmpty()) return "-";
        int len = name.length();
        int hidden = name.indexOf("/0x");
        if (hidden > 0) len = hidden;
        if (len > 160) return "unknown";
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '$' || c == '.') continue;
            return "unknown";
        }
        return name.substring(0, len);
    }

    static String frames(StackTraceElement[] trace) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < trace.length && i < DEPTH; i++) {
            StackTraceElement f = trace[i];
            if (i != 0) out.append('|');
            String name = f.getMethodName();
            if ("<init>".equals(name)) name = "init";
            if ("<clinit>".equals(name)) name = "clinit";
            out.append(symbol(f.getClassName())).append('#').append(symbol(name))
                    .append(':').append(f.getLineNumber());
        }
        return out.length() == 0 ? "-" : out.toString();
    }

    static String row(Event e, long run, long dropped, long writes, long samples) {
        StringBuilder out = new StringBuilder();
        out.append(e.wallMs).append(',').append(run).append(',').append(e.id).append(',').append(e.tick)
                .append(',').append(e.kind).append(',').append(e.nanos).append(',')
                .append(e.phase >= 0 ? StallWatch.PHASES[e.phase] : "-").append(',').append(e.phaseNanos)
                .append(',').append(e.networkPhase >= 0 ? StallWatch.PHASES[e.networkPhase] : "-")
                .append(',').append(e.networkNanos).append(',').append(symbol(e.handler)).append(',').append(symbol(e.packet))
                .append(',').append(e.managers).append(',').append(e.packets).append(',').append(e.errors)
                .append(',').append(symbol(e.state)).append(',').append(symbol(e.lock))
                .append(',').append(dropped).append(',').append(writes).append(',').append(samples);
        for (int i = 0; i < StallWatch.PHASES.length; i++) out.append(',').append(e.costs == null ? -1 : e.costs[i]);
        return out.append(',').append(e.frames == null ? "-" : e.frames).append('\n').toString();
    }
}
