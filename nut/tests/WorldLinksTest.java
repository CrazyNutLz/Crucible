package io.github.crucible.nut;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

public final class WorldLinksTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void read() {
        TickProfile.dimensionLookup(-1);
        TickProfile.dimensionLookup(55);
        TickProfile.worldRead(TileQueries.BLOCK, -1, true);
        TickProfile.worldRead(TileQueries.TILE, 55, true);
        TickProfile.worldRead(TileQueries.DATA, 0, false);
        TickProfile.worldRead(TileQueries.TILE, Integer.MIN_VALUE, true);
    }

    public static void main(String[] args) throws Exception {
        TickProfile p = TickProfile.ACTIVE;
        boolean enabled = Boolean.parseBoolean(args[0]);
        check(TickProfile.LINKS == enabled && !TickProfile.trackingWorld());
        Field f = TickProfile.class.getDeclaredField("active");
        f.setAccessible(true);
        ProfileWindow w = (ProfileWindow) f.get(p);
        for (int pass = 0; pass < 3; pass++) {
            read();
            p.beginWorld(-1);
            check(TickProfile.trackingWorld() == enabled);
            read();
            Thread worker = new Thread(WorldLinksTest::read);
            worker.start();
            worker.join();
            p.endWorld(3100);
            read();
            check(!TickProfile.trackingWorld());
            p.beginWorld(55);
            TickProfile.dimensionLookup(-1);
            p.endWorld(510);
            p.endTick(pass);
            List<String> rows = new ArrayList<>();
            w.publish(line -> { if (line.startsWith("[NutLink]")) rows.add(line); }, 1, 1);
            if (enabled) {
                check(rows.size() == 6);
                check(rows.get(0).endsWith("worlds=2 pairs=3 requests=7 local=1,1,0,0 unknown=0,0,1,0 overflow=0,0,0,0"));
                check(rows.get(1).endsWith("dim=-1 calls=1 worldNs=3100 tileNs=0 tickNs=0"));
                check(rows.get(2).endsWith("dim=55 calls=1 worldNs=510 tileNs=0 tickNs=0"));
                check(rows.get(3).endsWith("source=-1 target=55 reads=1,0,0,1"));
                check(rows.get(4).endsWith("source=-1 target=-2147483648 reads=0,0,0,1"));
                check(rows.get(5).endsWith("source=55 target=-1 reads=1,0,0,0"));
            } else check(rows.isEmpty());
            w.clear();
        }

        WorldLinks links = new WorldLinks();
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < 258; i++) links.observe(1000, i, WorldLinks.TILE, true);
            links.observe(1000, 0, WorldLinks.BLOCK, true);
            links.observe(1000, 257, WorldLinks.DATA, true);
            List<String> rows = new ArrayList<>();
            links.publish(rows::add, 4, w.worlds);
            check(rows.size() == 257 && rows.get(0).endsWith("overflow=0,0,1,2"));
            check(rows.get(1).endsWith("source=1000 target=0 reads=0,1,0,1"));
            links.clear();
        }
        p.close();
        System.out.println("PASS: directional world reads, overflow, unknown provider, reset, owner only links=" + enabled);
    }
}
