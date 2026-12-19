import io.github.crucible.nut.EmptyWorldUnloads;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A deterministic clock, including actions a synchronous unload listener can take. */
public final class EmptyWorldUnloadsTest {
    static final class Fixture extends EmptyWorldUnloads<Object, Object> {
        final Map<Integer, Object> worlds = new HashMap<>();
        final List<Object> events = new ArrayList<>();
        final List<Object> groups = new ArrayList<>();
        final List<String> reports = new ArrayList<>();
        boolean empty = true, canWait = true, busy = true, reading, accept = true;
        Runnable listener;

        Fixture(int ticks) { this(ticks, 0); }
        Fixture(int ticks, int perTick) { super(ticks, perTick); }
        Fixture(int ticks, int perTick, boolean pace) { super(ticks, perTick, pace); }

        Object add(int id) {
            Object world = new Object();
            worlds.put(id, world);
            request(id, world);
            return world;
        }

        protected boolean stillEmpty(int id, Object world) { return worlds.get(id) == world && empty; }
        protected boolean busy() { return busy; }
        protected boolean reading(Object world) { return reading; }
        protected boolean canWait(Object world) { return canWait; }
        protected Object createBatch() { return new Object(); }
        protected boolean unload(Object world, Object group) {
            events.add(world);
            groups.add(group);
            if (listener != null) listener.run();
            return accept;
        }
        protected void report(int id, String action, int ticks, long elapsed, long unload) {
            reports.add(id + "/" + action + "/" + ticks);
        }
    }

    static void expect(boolean result) { if (!result) throw new AssertionError(); }

    public static void main(String[] args) {
        Fixture f = new Fixture(3);
        Object a = f.add(-17);
        for (int i = 0; i < 3; i++) {
            f.request(-17, a);
            f.tick();
            expect(f.events.isEmpty());
        }
        f.tick();
        f.tick();
        expect(f.events.size() == 1 && f.events.get(0) == a && f.reports.contains("-17/limit/3"));

        f.add(1);
        f.tick();
        f.empty = false;
        f.tick();
        f.empty = true;
        f.busy = false;
        f.tick();
        expect(f.events.size() == 1 && f.reports.contains("1/cancel/1"));
        f.add(1);
        f.worlds.put(1, new Object());
        f.tick();
        expect(f.events.size() == 1);
        f.add(2);
        f.cancel(2);
        f.tick();
        expect(f.events.size() == 1);

        Object b = f.add(3);
        f.busy = true;
        f.tick();
        f.busy = false;
        f.accept = false;
        f.tick();
        f.tick();
        expect(f.events.size() == 2 && f.events.get(1) == b && f.reports.contains("3/declined/1"));
        f.accept = true;
        f.add(3);
        f.add(4);
        f.listener = () -> {
            f.cancel(4);
            f.add(4);
            f.add(5);
            f.listener = null;
        };
        f.tick();
        expect(f.events.size() == 3);
        f.tick();
        expect(f.events.size() == 5 && f.events.get(3) == f.worlds.get(4) && f.events.get(4) == f.worlds.get(5));
        f.busy = true;
        f.canWait = false;
        f.add(6);
        f.tick();
        expect(f.events.size() == 6);
        Fixture disabled = new Fixture(-1);
        disabled.add(7);
        disabled.tick();
        expect(!disabled.enabled() && disabled.events.size() == 1);
        Fixture burst = new Fixture(20, 1);
        for (int i = 0; i < 8; ++i) burst.add(i);
        burst.tick();
        expect(burst.events.isEmpty());
        burst.busy = false;
        for (int i = 0; i < 8; ++i) {
            burst.tick();
            expect(burst.events.size() == i + 1 && burst.events.get(i) == burst.worlds.get(i));
            expect(burst.groups.get(i) != null && burst.groups.get(i) == burst.groups.get(0));
        }
        burst.add(8);
        burst.add(9);
        burst.tick();
        burst.add(10);
        burst.tick();
        burst.tick();
        expect(burst.groups.get(8) != burst.groups.get(0) && burst.groups.get(8) == burst.groups.get(9));
        expect(burst.groups.get(10) == null);
        Fixture grouped = new Fixture(1, 2);
        grouped.busy = false;
        for (int i = 0; i < 7; ++i) grouped.add(i);
        grouped.tick();
        expect(grouped.events.size() == 2 && grouped.reports.contains("2/spread/0"));
        grouped.tick();
        expect(grouped.events.size() == 7 && grouped.reports.contains("6/limit/1"));
        // With the opt-in budget a simultaneous deadline releases only
        // the configured count in FIFO order. Busy I/O cannot starve the head.
        Fixture paced = new Fixture(3, 2, true);
        for (int i = 0; i < 207; ++i) paced.add(i);
        for (int i = 0; i < 3; ++i) paced.tick();
        expect(paced.events.isEmpty());
        for (int i = 0; i < 104; ++i) {
            paced.tick();
            expect(paced.events.size() == Math.min(207, 2 * (i + 1)));
        }
        for (int i = 0; i < 207; ++i) expect(paced.events.get(i) == paced.worlds.get(i));
        expect(paced.reports.contains("0/limit/3") && paced.reports.contains("206/limit/106"));
        expect(java.util.Collections.frequency(paced.reports, "206/pace/3") == 1);

        Fixture current = new Fixture(1, 1, true);
        current.busy = false;
        for (int i = 1; i <= 5; i++) current.add(i);
        current.tick();
        current.tick();
        expect(current.events.size() == 2);
        current.worlds.put(3, new Object());
        current.reading = true;
        current.tick();
        expect(current.events.size() == 2 && current.reports.contains("3/cancel/2")
                && current.reports.contains("4/cancelRead/2") && current.reports.contains("5/cancelRead/2"));
        current.reading = false;
        current.add(6);
        current.add(7);
        current.add(8);
        current.tick();
        current.canWait = false; // shutdown or a world which can no longer wait
        current.tick();
        expect(current.events.size() == 5);
        Fixture unlimited = new Fixture(1, 0, true);
        for (int i = 0; i < 12; ++i) unlimited.add(i);
        unlimited.tick();
        unlimited.tick();
        expect(unlimited.events.size() == 12);
        Fixture inFlight = new Fixture(2);
        inFlight.busy = false;
        inFlight.reading = true;
        inFlight.add(1);
        inFlight.tick();
        inFlight.tick();
        inFlight.tick();
        expect(inFlight.events.isEmpty() && inFlight.reports.contains("1/cancelRead/2"));
        inFlight.add(2);
        inFlight.tick();
        inFlight.reading = false;
        inFlight.tick();
        expect(inFlight.events.size() == 1 && inFlight.events.get(0) == inFlight.worlds.get(2));
        Fixture late = new Fixture(3);
        late.busy = false;
        Object target = late.add(10);
        late.listener = () -> {
            expect(late.mayDetach(target));
            late.reading = true;
            expect(!late.mayDetach(target) && late.mayDetach(new Object()));
            late.reading = false;
            late.empty = false;
            expect(!late.mayDetach(target));
            late.empty = true;
            late.worlds.put(10, new Object());
            expect(!late.mayDetach(target));
            throw new IllegalStateException("listener failed");
        };
        try {
            late.tick();
            throw new AssertionError("listener missing");
        } catch (IllegalStateException expected) {
            expect("listener failed".equals(expected.getMessage()));
        }
        expect(late.mayDetach(target));
        late.listener = null;
        Object another = late.add(11);
        late.tick();
        late.empty = false;
        expect(late.mayDetach(another));
        Fixture join = new Fixture(3);
        expect(!join.joinForge(7, new Object()));
        Object pending = join.add(7);
        expect(!join.joinForge(7, pending));
        join.tick();
        expect(!join.joinForge(7, new Object()) && !join.joinForge(7, null));
        join.canWait = false;
        expect(!join.joinForge(7, pending));
        join.canWait = true;
        for (int i = 0; i < 3; ++i) {
            expect(join.joinForge(7, pending));
            join.tick();
        }
        expect(join.events.size() == 1 && join.events.get(0) == pending);
        expect(join.reports.size() == 3 && join.reports.contains("7/joinForge/1")
                && join.reports.contains("7/limit/3") && !join.joinForge(7, pending));
        Object next = join.add(8);
        join.tick();
        expect(join.joinForge(8, next));
        join.empty = false;
        expect(!join.joinForge(8, next));
        join.tick();
        join.empty = true;
        join.busy = false;
        join.tick();
        expect(join.events.size() == 1 && join.reports.contains("8/cancel/1"));
        join.busy = true;
        join.add(9);
        Object other = join.add(10);
        join.tick();
        join.busy = false;
        join.listener = () -> expect(!join.joinForge(10, other));
        join.tick();
        expect(join.events.size() == 3);
        System.out.println("PASS: duplicate Forge queue, active world, original deadline and one-time delivery");
        System.out.println("PASS: empty dimension deadline, reactivation, identity, cancellation, reentrant listeners");
    }
}
