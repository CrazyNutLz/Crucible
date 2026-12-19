package io.github.crucible.nut;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class TickProfileTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void contains(List<String> lines, String text) {
        for (String line : lines) if (line.contains(text)) return;
        throw new AssertionError("Missing " + text + " in " + lines);
    }

    private static void keysAndOverflow() {
        ProfileWindow w = new ProfileWindow(2, 2, 4);
        w.world(Integer.MIN_VALUE, 200, 150, 2, new long[]{1, 2, 4, 1});
        w.world(-3, 10, 4, 1, new long[]{1, 2, 4, 1});
        w.world(Integer.MAX_VALUE, 600, 70, 1, new long[]{1, 2, 4, 1});
        w.world(-3, 300, 240, 2, new long[]{1, 2, 4, 1});
        // Equal Java hashes, negative dimensions and full-width integer coordinates.
        w.sample("Aa", 261, -3, -30000000, 256, -1, 8);
        w.sample("BB", 261, -3, -30000000, 256, -1, 6);
        w.sample("Aa", 261, 0, -30000000, 256, -1, 5);
        w.sample("Aa", 262, -3, -30000000, 256, -1, 4);
        w.sample("Aa", 261, -3, -30000000, 0, -1, 3);
        w.sample("Aa", 261, -3, -30000000, 256, -1, 9);
        List<String> lines = new ArrayList<>();
        w.publish(lines::add, 4, 1);
        contains(lines, "worlds=4 updates=6 samples=6 sampledNs=35");
        contains(lines, "overflowWorlds=1 overflowTypes=1 overflowPositions=1");
        check(lines.get(1).contains("dim=-3 calls=2 worldNs=310 peakNs=300 tileNs=244 updates=3"));
        contains(lines, "dim=-2147483648 calls=1");
        contains(lines, "worldNs=1110 tileNs=464 forgeNs=4 tickNs=8 entityNs=16 trackerNs=4");
        contains(lines, "updates=3 forgeNs=2 tickNs=4 entityNs=8 trackerNs=2");
        contains(lines, "type=Aa meta=261 samples=4 sampledNs=25 peakNs=9");
        contains(lines, "at=-3,-30000000,256,-1 type=Aa meta=261 samples=2 sampledNs=17");
        contains(lines, "at=0,-30000000,256,-1 type=Aa meta=261 samples=1 sampledNs=5");
        contains(lines, "at=-3,-30000000,256,-1 type=Aa meta=262 samples=1 sampledNs=4");
        contains(lines, "type=BB meta=261 samples=1 sampledNs=6");
        check(lines.size() == 9);
        w.clear();
        lines.clear();
        w.world(3, 0, 0, 0, null);
        w.sample("x", -1, 3, 0, 0, 0, 0);
        w.publish(lines::add, 1, 1);
        contains(lines, "worlds=1 updates=0 samples=1 sampledNs=0");
        contains(lines, "overflowWorlds=0 overflowTypes=0 overflowPositions=0");
        contains(lines, "dim=3 calls=1 worldNs=0 peakNs=0 tileNs=0 updates=0");
        check(lines.size() == 4 && !lines.get(0).contains("forgeNs="));
    }

    private static void sampling(int stride) throws Exception {
        List<String> lines = new ArrayList<>();
        String owner = Thread.currentThread().getName();
        AtomicBoolean foreign = new AtomicBoolean();
        TickProfile p = new TickProfile(2, stride, 2, 128, true, line -> {
            if (owner.equals(Thread.currentThread().getName())) foreign.set(true);
            lines.add(line);
        });
        for (int i = 1; i <= 2; i++) {
            p.beginWorld(-42);
            p.beginTiles();
            Thread wrong = new Thread(() -> {
                p.beginWorld(999);
                p.beginTiles();
                p.beforeTile(new Object(), 1, 2, 3);
                p.afterTile();
                p.endTiles();
                p.endWorld(500);
                p.endTick(90);
            });
            wrong.start();
            wrong.join();
            for (int j = 0; j < 256; j++) {
                p.beforeTile(p, 1, 3, -11);
                p.beginTiles();
                p.beforeTile(new Object(), 10, 10, 10);
                p.afterTile();
                p.endTiles();
                if (stride != 1 || j != 255) p.afterTile();
            }
            p.endTiles();
            p.endWorld(500);
            p.endTick(i);
        }
        p.close();
        check(p.await(5000) && !foreign.get());
        int incomplete = stride == 1 ? 2 : 0;
        contains(lines, "lastTick=2 stride=" + stride + " worlds=2 updates=512 samples=" + (512 / stride - incomplete));
        contains(lines, "incomplete=" + incomplete + " droppedWindows=0");
        contains(lines, "dim=-42 calls=2 worldNs=1000");
        contains(lines, "at=-42,1,3,-11 type=io.github.crucible.nut.TickProfile meta=-1");
        check(lines.size() == 4);
    }

    private static void slowSink() throws Exception {
        List<String> lines = new ArrayList<>();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TickProfile p = new TickProfile(1, 1, 1, 32, false, line -> {
            blocked.countDown();
            try {
                check(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            lines.add(line);
        });
        p.beginWorld(5);
        p.endWorld(42);
        p.endTick(1);
        check(blocked.await(5, TimeUnit.SECONDS));
        try {
            for (int tick = 2; tick <= 20; tick++) {
                p.beginWorld(1);
                p.endWorld(65000);
                p.endTick(tick);
            }
        } finally {
            release.countDown();
            p.close();
        }
        check(p.await(5000));
        check(lines.size() == 2);
        contains(lines, "window=1 dim=5 calls=1 worldNs=42");
        p.beginWorld(1);
        p.endWorld(600);
        p.endTick(21); // shutdown race must not escape onto the server thread
    }

    private static void replay() {
        ProfileWindow w = new ProfileWindow(2, 1, 1, true);
        List<String> lines = new ArrayList<>();
        int id = 0;
        for (long cost : new long[]{4, 4, 4, 4, 11})
            w.world(++id, cost, 2, 1, new long[]{0, 1, 2, 0});
        w.endTick();
        w.world(1, 3, 0, 0, new long[]{0, 3, 0, 0});
        w.endTick();
        w.endTick(); // empty tick
        w.publish(lines::add, 1, 1);
        contains(lines, "worldFloor2Ns=17 worldFloor4Ns=14 worldFloor8Ns=14 worldReplay4Ns=18");
        contains(lines, "tickFloor2Ns=6 tickFloor4Ns=5 tickFloor8Ns=4 tickReplay4Ns=5");
        contains(lines, "tileFloor2Ns=5 tileFloor4Ns=3 tileFloor8Ns=2 tileReplay4Ns=4");
        w.clear();
        lines.clear();
        w.world(3, 88, 8, 1, new long[]{0, 5, 20, 0});
        w.endTick();
        w.publish(lines::add, 1, 1);
        contains(lines, "worldFloor2Ns=88 worldFloor4Ns=88 worldFloor8Ns=88 worldReplay4Ns=88");
    }

    public static void main(String[] args) throws Exception {
        check(TickProfile.ACTIVE == null);
        keysAndOverflow();
        replay();
        for (int stride : new int[]{1, 2, 32, 256}) sampling(stride);
        slowSink();
        System.out.println("PASS tick profile isolation, stable ranks, arbitrary keys, overflow, nesting, stride, saturation");
    }
}
