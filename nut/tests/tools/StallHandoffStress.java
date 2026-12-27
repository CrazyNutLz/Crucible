package io.github.crucible.nut;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static io.github.crucible.nut.StallWatch.*;

/**
 * Accelerate only event timestamps in a private JVM. Do not launch a game.
 * No disk consumer: race the exact producer and poll methods without timing IO.
 */
public final class StallHandoffStress {
    private static final int N = 200000;
    private static final Object type = new StallHandoffStress();
    private static final AtomicReference<Throwable> failed = new AtomicReference<>();
    private static final CountDownLatch ready = new CountDownLatch(1);
    private static volatile boolean done;
    private static volatile int seen;
    private static int snapshots;

    private static void need(boolean ok) {
        if (!ok) throw new AssertionError("unstable handoff");
    }

    private static Field field(String name) throws Exception {
        Field f = StallWatch.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void consume(StallWatch w) {
        try {
            int last = 0;
            ready.countDown();
            for (;;) {
                boolean end = done;
                Event e = w.poll();
                if (e != null) {
                    need(e.tick > last && e.tick <= N && e.id == e.tick && "end".equals(e.kind));
                    need(e.errors == 0 && e.nanos >= SLOW && e.costs.length == PHASES.length);
                    long sum = 0;
                    for (long value : e.costs) {
                        need(value >= 0);
                        sum += value;
                    }
                    need(sum == e.nanos);
                    if ((e.tick & 1) != 0) {
                        need(e.managers == 1 && e.packets == 1 && e.costs[PACKET] >= SLOW);
                        if (e.networkPhase == PACKET)
                            need(type.getClass().getName().equals(e.handler) && e.handler.equals(e.packet));
                    } else {
                        need(e.managers == 0 && e.packets == 0 && e.costs[WORLDS] >= SLOW);
                        need(e.networkPhase == -1 && e.packet == null && e.handler == null);
                    }
                    last = e.tick;
                    ++seen;
                } else if (end) break;
                else Thread.yield();
                Event s = w.capture(w.current(), (owner, item) -> {
                    if ((item.id & 15) == 0) Thread.yield();
                });
                if (s != null) {
                    ++snapshots;
                    need(s.id == s.tick && s.nanos >= 0);
                    if (s.phase == PACKET) need((s.tick & 1) != 0 && s.packet != null);
                    else need(s.packet == null && s.handler == null);
                }
            }
        } catch (Throwable t) {
            failed.set(t);
        }
    }

    public static void main(String[] args) throws Exception {
        need(ENABLED && Files.isRegularFile(Paths.get(".nut-stress-lab"))
                && !Files.exists(Paths.get("server.properties")));
        Constructor<StallWatch> c = StallWatch.class.getDeclaredConstructor(Thread.class);
        c.setAccessible(true);
        StallWatch w = c.newInstance(Thread.currentThread());
        Field live = field("live"), began = field("began"), since = field("since"), entries = field("events");
        need(live.get(null) == null);
        live.set(null, w);
        Thread reader = new Thread(() -> consume(w));
        reader.setDaemon(true);
        try {
            for (int tick = 1; tick <= N; ++tick) {
                if (tick == 65) {
                    need(w.dropped() == 48);
                    reader.start();
                    ready.await();
                }
                need(begin(tick) == w);
                if ((tick & 1) != 0) {
                    mark(ENTRY);
                    mark(CHANNEL);
                    mark(PACKET, type, type);
                } else mark(WORLDS);
                began.setLong(w, began.getLong(w) - SLOW);
                since.setLong(w, since.getLong(w) - SLOW);
                w.finish();
                // Periodically let a very slow consumer drain a batch. Without
                // this fixture pacing even a correct run may exercise one wrap.
                if (tick % 256 == 0) {
                    long want = tick - w.dropped();
                    while (seen < want && failed.get() == null) LockSupport.parkNanos(50000);
                }
            }
        } finally {
            done = true;
            reader.join(3000);
            stop();
        }
        if (failed.get() != null) throw new AssertionError(failed.get());
        need(!reader.isAlive() && seen > 10000 && seen + w.dropped() == N);
        for (Object e : (Object[]) entries.get(w)) need(e == null);
        need(field("packet").get(w) == null && field("handler").get(w) == null);
        System.out.println("PASS stress events=" + N + " consumed=" + seen
                + " countedDrops=" + w.dropped() + " coherentCaptures=" + snapshots);
    }
}
