package io.github.crucible.nut;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.crucible.nut.StallWatch.*;

public final class StallWatchTest {
    private static final Path FILE = Paths.get("logs", "CrucibleNut", "stalls-0.csv");
    private static final String[] HEADER = StallHistory.HEADER.trim().split(",");
    private static final class Secret {
        String contents = "personalText";
        public String toString() { throw new AssertionError("inspected packet or handler"); }
        public int hashCode() { throw new AssertionError("hashed payload"); }
    }

    static void check(boolean v, String msg) {
        if (!v) throw new AssertionError(msg);
    }

    private static Field field(String name) throws Exception {
        Field f = StallWatch.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static void join(StallWatch w) throws Exception {
        Thread t = (Thread) field("worker").get(w);
        check(t.isDaemon() && t != Thread.currentThread(), "observer is not a daemon");
        t.join(5000);
        check(!t.isAlive(), "observer leaked");
    }

    private static void pauseCallback() throws Exception {
        Thread.sleep(1110);
    }

    private static Map<String, String> parse(String line) {
        check(!line.contains("personalText") && !line.contains("sensitiveName"), "private value");
        Map<String, String> row = new HashMap<>();
        String[] fields = line.split(",", -1);
        check(fields.length == HEADER.length, "width");
        for (int i = 0; i < fields.length; ++i)
            check(!fields[i].isEmpty() && row.put(HEADER[i], fields[i]) == null, "empty/duplicate");
        if ("end".equals(row.get("kind"))) {
            long sum = 0;
            for (String phase : PHASES) sum += Long.parseLong(row.get(phase + "Ns"));
            check(sum == Long.parseLong(row.get("elapsedNs")), "unstated or double counted time");
        }
        return row;
    }

    private static void lifecycle() throws Exception {
        Thread.currentThread().setName("sensitiveName");
        Secret msg = new Secret();
        StallWatch w = begin(11);
        check(w != null && w.current() != 0 && begin(12) == null, "nested start");
        mark(WORLDS);
        long id = w.current();
        mark(PACKET, msg, msg); // An unrelated manager is outside the scope.
        mark(-1);
        mark(PHASES.length);
        check(w.capture(id, (t, e) -> {}).phase == WORLDS, "bad scope");
        mark(ENTRY);
        mark(LOCK);
        mark(SELECT);
        mark(CHANNEL);
        mark(PACKET, msg, msg);
        Event stable = w.capture(id, (t, e) -> check(t == Thread.currentThread(), "wrong thread"));
        check(stable.phase == PACKET && stable.packet.endsWith("$Secret"), "packet not identified");
        final boolean[] refused = {false};
        Thread foreign = new Thread(() -> {
            mark(FLUSH);
            w.finish();
            refused[0] = begin(1) == null;
        });
        foreign.start();
        foreign.join();
        check(refused[0] && w.capture(id, (t, e) -> {}).phase == PACKET, "foreign marker");
        pauseCallback();
        // An ABA transition must invalidate the phase even for the identical class.
        Event moved = w.capture(id, (t, e) -> {
            mark(REPORT, msg, msg);
            mark(PACKET, msg, msg);
        });
        check(moved.phase == -1 && moved.packet == null && moved.handler == null, "attributed a moving target");
        mark(QUEUE);
        mark(HANDLER, msg, null);
        mark(FLUSH);
        mark(CHANNEL);
        mark(DISCONNECT);
        mark(FAILURE);
        mark(JOIN);
        mark(EXIT);
        mark(PLAYERS);
        w.finish();
        w.finish();
        check(w.current() == 0 && w.capture(id, (t, e) -> {}) == null, "stale capture");
        check(begin(12) == w, "did not reuse worker");
        mark(WORLDS);
        Thread.sleep(650);
        long second = w.current();
        check(w.capture(second, (t, e) -> {
            w.finish();
            begin(13);
        }) == null && w.current() != second, "stack from another tick");
        mark(ENTRY);
        mark(PACKET, msg, msg);
        Thread.sleep(35);
        mark(EXIT);
        mark(SAVE);
        Thread.sleep(270);
        w.finish();
        try {
            StallWatch started = begin(14);
            try {
                mark(ENTRY);
                mark(CHANNEL);
                mark(DISCONNECT);
                throw new IllegalArgumentException("personalText");
            } finally {
                started.finish();
            }
        } catch (IllegalArgumentException expected) {
            check(w.current() == 0, "failure was not unwound");
        }
        stop();
        stop();
        join(w);
        List<String> lines = Files.readAllLines(FILE, StandardCharsets.US_ASCII);
        check((lines.get(0) + "\n").equals(StallHistory.HEADER), "schema");
        int first = 0, worlds = 0, ready = 0, ends = 0;
        for (String line : lines.subList(1, lines.size())) {
            Map<String, String> row = parse(line);
            String kind = row.get("kind"), tick = row.get("tick"), phase = row.get("phase");
            check("0".equals(row.get("writeFailures")) && "0".equals(row.get("sampleFailures")), "observer issue");
            if ("ready".equals(kind)) ++ready;
            if ("stack".equals(kind)) {
                if ("11".equals(tick) && phase.equals("packet") && row.get("frames").contains("#pauseCallback:")) ++first;
                if ("12".equals(tick) && phase.equals("worlds")) ++worlds;
            }
            if ("end".equals(kind)) {
                ++ends;
                if ("11".equals(tick)) check("packet".equals(phase) && row.get("packet").endsWith("$Secret")
                        && "2".equals(row.get("managers")) && "2".equals(row.get("packets"))
                        && "1".equals(row.get("errors")), "totals");
                if ("12".equals(tick)) check("worlds".equals(phase) && "-".equals(row.get("handler"))
                        && "-".equals(row.get("packet")) && "-".equals(row.get("networkPhase")), "cross-tick label");
                if ("13".equals(tick)) check("save".equals(phase) && "packet".equals(row.get("networkPhase"))
                        && row.get("packet").endsWith("$Secret"), "slow packet buried by save");
            }
        }
        check(ready == 1 && first >= 1 && worlds >= 1 && ends == 3, "lost rows: " + lines.size());
        StallWatch next = begin(15);
        check(next != w && next.current() == 1, "worker restart");
        next.finish();
        stop();
        join(next);
        check(Files.readAllLines(FILE).size() == lines.size() + 1, "restart or fast tick");
    }

    private static void saturation() throws Exception {
        Constructor<StallWatch> c = StallWatch.class.getDeclaredConstructor(Thread.class);
        c.setAccessible(true);
        StallWatch w = c.newInstance(Thread.currentThread()); // No running consumer.
        Field section = field("section"), began = field("began"), since = field("since");
        for (int i = 1; i <= 40; ++i) {
            section.setLong(w, i);
            long start = System.nanoTime() - SLOW;
            since.setLong(w, start);
            began.setLong(w, start);
            w.finish();
        }
        check(w.dropped() == 24, "queue did not shed");
        for (int n = 1; n <= 16; ++n) check(w.poll().id == n, "reordered");
        check(w.poll() == null, "queue not empty");
    }

    private static void privacy() {
        StackTraceElement[] frames = new StackTraceElement[70];
        Arrays.fill(frames, new StackTraceElement("ok.Task$1/0x123abc", "run", "personalText", 123));
        String s = StallHistory.frames(frames);
        check(s.split("\\|").length == 24 && s.startsWith("ok.Task$1#run:123|")
                && !s.contains("personalText") && !s.contains("0x"), "leaked frame");
        for (String name : new String[]{"bad,field", "line\nx", "x/dir", "=sensitiveName", "name:1", "x|b"})
            check("unknown".equals(StallHistory.symbol(name)), "unexpected symbol");
    }

    public static void main(String[] args) throws Exception {
        if (!Boolean.parseBoolean(args[0])) {
            check(!ENABLED && begin(1) == null, "default must be off");
            mark(QUEUE);
            stop();
            check(!Files.exists(FILE), "created disabled output");
        } else {
            check(ENABLED, "switch");
            Files.createDirectories(Paths.get("logs"));
            privacy();
            saturation();
            lifecycle();
        }
        System.out.println("PASS: stall evidence, scopes, bounded handoff, restart, redaction, switches=" + args[0]);
    }
}
