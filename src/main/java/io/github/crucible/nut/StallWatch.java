package io.github.crucible.nut;

import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * One writer, the server thread inside the existing tick call.
 * No Netty queue access, packet inspection, handler calls or live game objects
 * in the hand-off. The separate observer only samples long-running sections.
 */
public final class StallWatch {
    public static final boolean ENABLED = Boolean.getBoolean("nut.stallWatch");
    public static final int ENTRY = 0, LOCK = 1, SELECT = 2, CHANNEL = 3, DISCONNECT = 4,
            OUTBOUND = 5, TRANSITION = 6, QUEUE = 7, PACKET = 8, REPORT = 9, HANDLER = 10,
            FLUSH = 11, FAILURE = 12, JOIN = 13, EXIT = 14,
            START = 15, SCHEDULER = 16, WORLDS = 17, UNLOAD = 18, PLAYERS = 19,
            SAVE = 20, TALLY = 21, SERVER_END = 22, TAIL = 23;
    static final String[] PHASES = {"entry", "lock", "select", "channel", "disconnect",
            "outbound", "transition", "queue", "packet", "report", "handler", "flush", "failure", "join", "exit",
            "start", "scheduler", "worlds", "unload", "players", "save", "tally", "serverEnd", "tail"};
    static final long SLOW = 250_000_000L;
    private static volatile StallWatch live;
    private static volatile boolean unavailable;

    final Thread owner;
    final long runMs = System.currentTimeMillis();
    private final StallHistory history;
    private final Thread worker;
    private final long[] costs = new long[PHASES.length];

    // Only the owner mutates these fields. A sampler brackets a capture with
    // the section ID and a per-step serial. All fields read by it are volatile.
    private volatile long section, step, began, since;
    private volatile int tick, phase;
    private volatile String packet, handler;
    private long serial, steps, peak, networkPeak;
    private int hottest, networkPhase, managers, packets, errors;
    private String slowPacket, slowHandler;

    // Single producer / single consumer. Neither side waits for the other.
    private final Event[] events = new Event[16];
    private volatile long sent, taken, dropped;
    private volatile boolean closing;

    private StallWatch(Thread owner) {
        this.owner = owner;
        history = new StallHistory(this);
        worker = new Thread(history, "Nut-StallWatch");
        worker.setDaemon(true);
        worker.setPriority(Thread.NORM_PRIORITY - 1);
    }

    private static synchronized StallWatch start(Thread here) {
        if (live == null && !unavailable) {
            try {
                StallWatch watch = new StallWatch(here);
                watch.worker.start();
                live = watch;
            } catch (RuntimeException | LinkageError denied) {
                unavailable = true; // Diagnostics are optional. Never retry on every tick.
            }
        }
        return live;
    }

    public static StallWatch begin(int tick) {
        if (!ENABLED || unavailable) return null;
        StallWatch w = live;
        Thread here = Thread.currentThread();
        if (w == null) w = start(here);
        if (w == null || here != w.owner || w.section != 0 || w.closing) return null;
        w.tick = tick;
        w.managers = w.packets = w.errors = 0;
        w.peak = w.networkPeak = 0;
        w.networkPhase = -1;
        w.hottest = START;
        Arrays.fill(w.costs, 0);
        w.phase = START;
        w.step = ++w.steps;
        w.since = w.began = System.nanoTime();
        w.section = ++w.serial;
        return w;
    }

    public static void mark(int phase) {
        if (ENABLED) mark(phase, null, null);
    }

    public static void mark(int phase, Object handler, Object packet) {
        if (!ENABLED) return;
        StallWatch w = live;
        if (w == null || Thread.currentThread() != w.owner || w.section == 0) return;
        if (phase < 0 || phase >= PHASES.length) return;
        // Ignore a mod driving a standalone manager outside the connection section.
        if (phase > ENTRY && phase <= EXIT && w.phase > EXIT) return;
        long now = System.nanoTime();
        w.account(now);
        w.step = 0;
        w.since = now;
        w.phase = phase;
        w.handler = handler == null ? null : handler.getClass().getName();
        w.packet = packet == null ? null : packet.getClass().getName();
        w.step = ++w.steps;
        if (phase == CHANNEL) ++w.managers;
        if (phase == PACKET) ++w.packets;
        if (phase == FAILURE) ++w.errors;
    }

    private void account(long now) {
        long elapsed = now - since;
        costs[phase] += elapsed;
        if (elapsed > peak) {
            peak = elapsed;
            hottest = phase;
        }
        // Keep the slowest connection step even when a longer save shares the tick.
        if (phase <= EXIT && elapsed > networkPeak) {
            networkPeak = elapsed;
            networkPhase = phase;
            slowHandler = handler;
            slowPacket = packet;
        }
    }

    /** Run in finally, including an exception from a disconnect or a local connection. */
    public void finish() {
        if (Thread.currentThread() != owner || section == 0) return;
        long now = System.nanoTime(), id = section;
        section = 0;
        account(now);
        if (now - began >= SLOW) {
            long i = sent;
            if (i - taken >= events.length) {
                ++dropped;
            } else {
                Event e = new Event("end", id, tick, now - began);
                e.phase = hottest;
                e.phaseNanos = peak;
                e.networkPhase = networkPhase;
                e.networkNanos = networkPeak;
                e.handler = slowHandler;
                e.packet = slowPacket;
                e.managers = managers;
                e.packets = packets;
                e.errors = errors;
                e.costs = costs.clone();
                events[(int) i & (events.length - 1)] = e;
                sent = i + 1;
            }
        }
        handler = packet = slowHandler = slowPacket = null;
    }

    public static synchronized void stop() {
        StallWatch w = live;
        live = null;
        if (w != null) {
            w.closing = true;
            LockSupport.unpark(w.worker);
        }
    }

    boolean closing() { return closing; }
    long dropped() { return dropped; }
    long current() { return section; }
    long elapsed() { return System.nanoTime() - began; }
    boolean ordinary() { return HotSamples.selected(phase) && elapsed() < SLOW; }

    Event poll() {
        long i = taken;
        if (i == sent) return null;
        int slot = (int) i & (events.length - 1);
        Event e = events[slot];
        events[slot] = null;
        taken = i + 1;
        return e;
    }

    Event capture(long id, StallHistory.Sampler sampler) {
        if (id == 0 || section != id || closing) return null;
        long before = step, now = System.nanoTime();
        Event e = new Event("stack", id, tick, now - began);
        e.phase = phase;
        e.phaseNanos = now - since;
        e.handler = handler;
        e.packet = packet;
        sampler.read(owner, e);
        if (before == 0 || step != before || e.phaseNanos < 0) {
            // A moving workload can still yield useful frames. Never associate
            // them with one callback when the stage changed during capture.
            e.phase = -1;
            e.phaseNanos = -1;
            e.handler = e.packet = null;
        }
        return section == id && !closing ? e : null;
    }

    static final class Event {
        final String kind;
        final long wallMs = System.currentTimeMillis(), id, nanos;
        final int tick;
        long[] costs;
        int phase = -1, networkPhase = -1, managers = -1, packets = -1, errors = -1;
        long phaseNanos = -1, networkNanos = -1;
        String handler, packet, state, lock, frames;
        Event(String kind, long id, int tick, long nanos) {
            this.kind = kind;
            this.id = id;
            this.tick = tick;
            this.nanos = nanos;
        }
    }
}
