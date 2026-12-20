package io.github.crucible.nut;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

public final class TileQueriesTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void read() {
        TickProfile.query(TileQueries.FIRST, -1, 1);
        TickProfile.query(TileQueries.RECENT, 0, 0);
        TickProfile.query(TileQueries.TABLE, -1, 1);
        TickProfile.query(TileQueries.EMPTY, -1, -1);
        TickProfile.query(TileQueries.ABSENT, Integer.MIN_VALUE, 0);
        TickProfile.query(TileQueries.BLOCK, 0, 0);
        TickProfile.query(TileQueries.DATA, 0, 0);
        TickProfile.query(TileQueries.TILE, 0, 0);
        TickProfile.query(TileQueries.LOCAL, 4, 1);
    }

    public static void main(String[] args) throws Exception {
        TickProfile p = TickProfile.ACTIVE;
        boolean enabled = Boolean.getBoolean("nut.profileQueries");
        require(p != null && TickProfile.QUERIES == enabled);
        Field f = TickProfile.class.getDeclaredField("active");
        f.setAccessible(true);
        ProfileWindow w = (ProfileWindow) f.get(p);
        for (int pass = 0; pass < 3; pass++) {
            read();
            p.beginWorld(-1);
            TickProfile.query(TileQueries.TILE, 0, 0);
            p.beginTiles();
            p.beforeTile(new Object(), -1, 40, 16);
            read();
            Thread worker = new Thread(TileQueriesTest::read);
            worker.start();
            worker.join();
            p.afterTile();
            p.beforeTile(new Object(), -16, 40, 31);
            read();
            p.afterTile();
            p.beforeTile("different", 0, 1, 2);
            TickProfile.query(TileQueries.BLOCK, 0, 0);
            p.afterTile();
            // The interrupted sample belongs only to the whole-world totals.
            p.beforeTile("lost", 0, 0, 0);
            read();
            p.endTiles();
            p.endWorld(500000L);
            read();
            List<String> rows = new ArrayList<>();
            w.publish(rows::add, 4, 1);
            require(w.incomplete == 1 && w.updates == 4 && w.samples == 3);
            int types = 0;
            for (String row : rows) {
                if (!enabled || row.contains(" at=") || row.contains(" dim=")) {
                    require(!row.contains("qFirst="));
                } else if (row.contains(" ticks=")) {
                    require(row.endsWith("qFirst=3 qRecent=3 qTable=3 qEmpty=3 qAbsent=3 qBlock=4 qData=3 qTile=4 qLocal=3"));
                } else if (row.contains("type=java.lang.Object ")) {
                    require(row.endsWith("qFirst=2 qRecent=2 qTable=2 qEmpty=2 qAbsent=2 qBlock=2 qData=2 qTile=2 qLocal=2 qCross=8"));
                    ++types;
                } else {
                    require(row.contains("type=java.lang.String ") && row.endsWith("qBlock=1 qData=0 qTile=0 qLocal=0 qCross=0"));
                    ++types;
                }
            }
            require(types == (enabled ? 2 : 0));
            w.clear();
        }
        p.close();
        System.out.println("PASS: tile queries, signed chunk offsets, owner, aborted sample, reset, enabled=" + enabled);
    }
}
