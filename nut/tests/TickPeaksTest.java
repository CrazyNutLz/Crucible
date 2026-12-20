package io.github.crucible.nut;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public final class TickPeaksTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError("incorrect peak");
    }

    private static String value(String line, String key) {
        for (String token : line.split(" ")) if (token.startsWith(key + "=")) return token.substring(key.length() + 1);
        throw new AssertionError("missing " + key + " in " + line);
    }

    private static void flow(boolean expected) throws Exception {
        require(TickProfile.PEAKS == expected);
        List<String> peaks = new ArrayList<>();
        TickProfile profile = new TickProfile(100, 1, 4, 64, false, line -> {
            if (line.startsWith("[NutPeak]") && "Nut-Profile".equals(Thread.currentThread().getName()))
                peaks.add(line);
        });
        for (int tick = 1; tick <= 100; tick++) {
            profile.beginTick(System.nanoTime());
            require(profile.beginTask() == 0);
            profile.beginMain(TickProfile.SCHEDULER);
            long task = profile.beginTask();
            require((task != 0) == expected && profile.beginTask() == 0);
            profile.beginMain(TickProfile.QUEUE);
            require(profile.beginTask() == 0);
            profile.endMain();
            profile.endTask(task, "example.Run");
            profile.endMain();
            profile.beginMain(TickProfile.NETWORK);
            require(profile.beginTask() == 0);
            profile.endMain();
            profile.beginWorld(3);
            profile.beginTiles();
            profile.beforeTile(new Object(), 1, 2, 3);
            profile.afterTile();
            profile.endTiles();
            profile.endWorld(79999);
            profile.beginServer(true);
            long token = profile.beginServerListener(true);
            require(token != 0);
            profile.endServerListener(token - 500, "example.Test.end");
            profile.endServer();
            if (tick == 30) {
                Thread other = new Thread(() -> {
                    profile.beginTick(System.nanoTime());
                    profile.timedTick(System.nanoTime(), 5000000000L, false);
                });
                other.start();
                other.join();
            }
            profile.timedTick(System.nanoTime(), 1000000L * tick, tick == 100);
            profile.endTick(tick);
        }
        profile.close();
        require(profile.await(5000L));
        require(peaks.size() == (expected ? 5 : 0));
        if (expected) for (int i = 0; i < 5; i++) {
            String row = peaks.get(i);
            int tick = i == 4 ? 100 : 99 - i;
            require(Integer.parseInt(value(row, "tick")) == tick);
            require(Long.parseLong(value(row, "ns")) == 1000000L * tick);
            require(value(row, "syncTasks").equals("1"));
            require(Long.parseLong(value(row, "syncTaskNs")) <= Long.parseLong(value(row, "schedulerNs")));
            require(value(row, "updates").equals("1") && value(row, "dim").equals("3"));
            require(value(row, "scope").equals("server") && value(row, "handler").equals("example.Test.end"));
        }
        TickProfile.ACTIVE.close();
        System.out.println("PASS: optional peaks and sealed window handoff enabled=" + expected);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            flow(Boolean.parseBoolean(args[0]));
            return;
        }
        TickPeaks table = new TickPeaks();
        List<String> out = new ArrayList<>();
        table.finish(1, 2000000L, false, 5, 0);
        table.publish(out::add, 1, 0);
        require(out.isEmpty());
        table.begin(12000, 501);
        table.part(TickPeaks.SCHEDULER, 200);
        table.part(TickPeaks.QUEUE, 100);
        table.task("first.Task", 42);
        table.task("second.Task", 111);
        table.world(15, 7000, 980, 22, new long[]{1, 2, 3000, 4});
        table.world(-9, 8000, 2500, 1, new long[]{7, 8, 4000, 9});
        table.tile("example.Tile", 154, 15, -3, 55, 101, 900);
        table.tile("example.Tie", 333, -9, 4, 20, -40, 900);
        table.dispatch(true, 1650);
        table.dispatch(false, 1600);
        table.listener("event.world", false, true, -9, 124);
        table.listener("event.server", true, false, 100, 800);
        table.finish(12, 21000, false, 12001, 406);
        table.listener("event.invalid", false, false, 0, 9000);
        table.finish(13, 41000, true, 12002, 500);
        table.publish(out::add, 3, 500);
        require(out.size() == 1);
        String s = out.get(0);
        require(s.contains("tick=512 ns=21000 startMs=12000 endMs=12001 startLagNs=501 endLagNs=406"));
        require(s.contains("preNs=1600 postNs=1650 worldNs=15000 forgeNs=8 tickNs=10 entityNs=7000 trackerNs=13"));
        require(s.contains("tileNs=3480 updates=23 worldPeakNs=8000 dim=-9 samplePeakNs=900"));
        require(s.contains("schedulerNs=200 queueNs=100 chunkIoNs=0 networkNs=0 syncTasks=2 syncTaskNs=153"));
        require(s.endsWith("taskPeakNs=111 taskType=second.Task"));
        require(s.contains("tileType=example.Tile meta=154 tileDim=15 x=-3 y=55 z=101"));
        require(s.contains("handlerPeakNs=800 handler=event.server scope=server phase=START "));
        Random r = new Random(710);
        for (int w = 1; w <= 150; w++) {
            table.clear();
            List<Integer> normal = new ArrayList<>(), saves = new ArrayList<>();
            int n = w == 150 ? 12000 : w % 39;
            long[] times = new long[n];
            for (int i = 0; i < n; ++i) {
                boolean save = w % 5 == 3 || (w % 5 != 1 && r.nextInt(7) == 1);
                (save ? saves : normal).add(i);
                times[i] = r.nextInt(8);
                table.begin(i, 2);
                table.finish(i + 1, times[i], save, i + 1, 3);
            }
            normal.sort((a, b) -> Long.compare(times[b], times[a]));
            saves.sort((a, b) -> Long.compare(times[b], times[a]));
            int wanted = Math.min(normal.size(), TickPeaks.LIMIT);
            out.clear();
            table.publish(out::add, w, 10);
            require(out.size() == wanted + (saves.isEmpty() ? 0 : 1));
            for (int k = 0; k < out.size(); k++) {
                String line = out.get(k);
                boolean save = k == wanted;
                int at = save ? saves.get(0) : normal.get(k);
                require(value(line, "kind").equals(save ? "save" : "ordinary"));
                require(Integer.parseInt(value(line, "rank")) == (save ? 1 : k + 1));
                require(Integer.parseInt(value(line, "tick")) == at + 11);
                require(Long.parseLong(value(line, "ns")) == times[at]);
                require(!line.contains("handler=") && !line.contains("tileType="));
                require(value(line, "updates").equals("0") && value(line, "preNs").equals("0"));
            }
        }
        out.clear();
        table.clear();
        require(table.totals().endsWith("syncTasks=0 syncTaskNs=0"));
        table.begin(1, 2);
        table.listener("world.callback", false, true, -3, 124);
        table.finish(1, 126, true, 2, 1);
        table.publish(out::add, 6, 10);
        require(out.size() == 1 && out.get(0).contains("handler=world.callback scope=world phase=END handlerDim=-3 "));
        System.out.println("PASS: bounded tick peaks, stable tie order, save isolation, callback scope and clearing");
    }
}
