package io.github.crucible.nut;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Simulate the original short-circuit chain without launching any world. */
public final class TileChecksTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static int calls;

    private static boolean gate(boolean pass, int reason) {
        ++calls;
        boolean actual = TickProfile.tileDecision(pass, reason);
        require(actual == pass);
        return actual;
    }

    private static void visit(int outcome) {
        TickProfile.visitingTile();
        if (outcome < 2) {
            gate(false, outcome);
            return;
        }
        if (gate(outcome != 2, TileChecks.NO_WORLD) && gate(outcome != 3, TileChecks.POLICY)
                && gate(outcome != 4, TileChecks.BLOCK)) {
            TickProfile p = TickProfile.ACTIVE;
            p.beforeTile(p, 1, 2, 3);
            p.afterTile();
        }
    }

    private static void excluded() {
        TickProfile.visitingTile();
        require(!TickProfile.tileDecision(false, TileChecks.POLICY));
        require(!TickProfile.tileTimeAvailable(false));
    }

    public static void main(String[] args) throws Exception {
        TickProfile p = TickProfile.ACTIVE;
        require(p != null);
        Field f = TickProfile.class.getDeclaredField("active");
        f.setAccessible(true);
        ProfileWindow w = (ProfileWindow) f.get(p);
        boolean enabled = Boolean.getBoolean("nut.profileTileChecks");
        int stride = Integer.getInteger("nut.profileStride", 32);
        for (int window = 0; window < 3; ++window) {
            calls = 0;
            excluded();
            for (int dim = -4; dim < 0; ++dim) {
                p.beginWorld(dim);
                excluded();
                p.beginTiles();
                Thread thread = new Thread(TileChecksTest::excluded);
                thread.start();
                thread.join();
                p.beginTiles();
                excluded();
                p.endTiles();
                for (int i = 0; i < 96; ++i) visit(i % 6);
                require(TickProfile.tileTimeAvailable(true));
                require(!TickProfile.tileTimeAvailable(false));
                p.endTiles();
                p.endWorld(1000000000);
            }
            require(calls == 4 * 16 * (1 + 1 + 1 + 2 + 3 + 3));
            List<String> rows = new ArrayList<>();
            w.publish(rows::add, 4, stride);
            require(w.updates == 64 && rows.size() >= 5);
            require(rows.get(0).contains("teVisited=") == enabled);
            if (enabled) {
                require(rows.get(0).contains("teNull=64 teInvalid=64 teNoWorld=64 tePolicy=64 teMissing=64"
                        + " teAdmitted=64 teVisited=384 teLimited=4 teCheckSamples=" + 384 / stride + " teCheckNs="));
                for (int j = 1; j <= 4; ++j) {
                    require(rows.get(j).contains("teAdmitted=16 teVisited=96 teLimited=1"));
                }
            }
            w.clear();
        }
        p.close();
        require(p.await(5000));
        System.out.println("PASS: tile decisions, short circuits, limits, thread and world isolation, reset " + enabled);
    }
}
