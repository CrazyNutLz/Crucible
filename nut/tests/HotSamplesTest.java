package io.github.crucible.nut;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.github.crucible.nut.StallWatch.*;

public final class HotSamplesTest {
    static final class Memory extends TickMetrics.History {
        final List<String[]> rows = new ArrayList<>();
        boolean fail;
        Memory() { super(Paths.get("."), 100, 1); }
        @Override void append(String row) throws IOException {
            if (fail) throw new IOException("no message belongs in evidence");
            String[] fields = row.trim().split(",");
            check(fields.length == HotSamples.HEADER.trim().split(",").length, "schema");
            rows.add(fields);
        }
    }

    static void check(boolean v, String msg) {
        if (!v) throw new AssertionError(msg);
    }

    static void read(Thread owner, StallWatch.Event e) {
        check(Thread.currentThread() == owner, "fixture thread");
        e.state = "RUNNABLE";
        e.frames = "a.b.C#work:35";
    }

    static void inventory(StallWatch w) {
        for (String key : new String[]{"-1", "0", "4", "301", "xyz"}) {
            System.setProperty("nut.hotSampleSeconds", key);
            check(HotSamples.create(w, HotSamplesTest::read) == null, "bad interval");
        }
        for (String key : new String[]{"5", "10", "300"}) {
            System.setProperty("nut.hotSampleSeconds", key);
            check(HotSamples.create(w, HotSamplesTest::read) != null, "good interval");
        }
        System.clearProperty("nut.hotSampleSeconds");
    }

    public static void main(String[] args) throws Exception {
        StallWatch w = begin(1);
        Memory ring = new Memory();
        final int[] mode = {0};
        HotSamples h = new HotSamples(w, (owner, e) -> {
            switch (mode[0]) {
                case 1: mark(SAVE); break;
                case 2: throw new SecurityException("no private data");
                case 3:
                    try { Thread.sleep(25); } catch (InterruptedException x) { throw new AssertionError(x); }
                    break;
                default: break;
            }
            read(owner, e);
        }, 10, 0L, ring);
        Set<Long> delays = new HashSet<>();
        for (int i = 0; i < 100; ++i) {
            long delay = h.sleepNanos();
            check(delay >= 86_000_000L && delay <= 114_000_000L, "delay");
            delays.add(delay);
        }
        check(delays.size() > 1, "constant observer clock");
        w.finish();
        long gap = 20_000_000_000L;
        h.observe(gap);
        begin(2);
        mark(ENTRY);
        h.observe(2 * gap);
        mark(SERVER_END);
        h.observe(2 * gap + 4_999_999_999L);
        check(ring.rows.isEmpty(), "selection or too early");
        h.observe(3 * gap);
        check(ring.rows.size() == 1 && "serverEnd".equals(ring.rows.get(0)[4]), "missing END");
        mode[0] = 1;
        h.observe(4 * gap);
        check(ring.rows.size() == 1, "crossing");
        mode[0] = 2;
        mark(WORLDS);
        h.observe(5 * gap);
        w.finish();
        begin(3);
        mark(WORLDS);
        mode[0] = 0;
        ring.fail = true;
        h.observe(6 * gap);
        ring.fail = false;
        h.observe(7 * gap);
        check(ring.rows.size() == 2, "did not recover");
        String[] record = ring.rows.get(1);
        check("worlds".equals(record[4]) && "7".equals(record[9]) && "2".equals(record[10])
                && "1".equals(record[11]) && "2".equals(record[12]), "bad counters");
        mode[0] = 3;
        w.finish();
        for (int n = 0; n < 5; ++n) {
            begin(4 + n);
            mark(SERVER_END);
            h.observe((8 + n) * gap);
            w.finish();
        }
        check(ring.rows.size() == 5, "did not suspend expensive sampling");
        stop();
        StallWatchTest.join(w);
        inventory(w);
        System.out.println("PASS: ordinary sampling jitter, phase gates, moving target, unavailable MXBean, IO and cutoff");
    }
}
