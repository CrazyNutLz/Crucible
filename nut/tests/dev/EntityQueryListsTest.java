package nut.tests;

import com.sun.management.ThreadMXBean;
import io.github.crucible.nut.EntityQueryLists;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import java.util.List;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.command.IEntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.util.AxisAlignedBB;

public final class EntityQueryListsTest {
    private static final AxisAlignedBB BLOCK = AxisAlignedBB.getBoundingBox(-17, 0.5, 15, -16, 1.5, 16);
    private static final AxisAlignedBB WIDE = AxisAlignedBB.getBoundingBox(-17, 0.5, 15, -15.75, 1.5, 16);
    private static final Object[] LIVE = new Object[8192];
    private static final ThreadMXBean BEAN = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static final WorldQueryFixture WORLD = new WorldQueryFixture();
    private static ArrayList<?> query(int which) {
        switch (which) {
            case 0: return (ArrayList<?>) WORLD.getEntitiesWithinAABBExcludingEntity(null, BLOCK, IEntitySelector.selectInventories);
            case 1: return (ArrayList<?>) WORLD.selectEntitiesWithinAABB(EntityItem.class, BLOCK, IEntitySelector.selectAnything);
            case 2: return (ArrayList<?>) WORLD.getEntitiesWithinAABBExcludingEntity(null, WIDE, IEntitySelector.selectInventories);
            case 3: return (ArrayList<?>) WORLD.selectEntitiesWithinAABB(EntityItem.class, WIDE, IEntitySelector.selectAnything);
            case 4: return (ArrayList<?>) WORLD.getEntitiesWithinAABBExcludingEntity(null, BLOCK, null);
            case 5: return (ArrayList<?>) WORLD.selectEntitiesWithinAABB(Entity.class, BLOCK, IEntitySelector.selectAnything);
            case 6: return (ArrayList<?>) WORLD.getEntitiesWithinAABBExcludingEntity(null, BLOCK, IEntitySelector.selectAnything);
            case 7: return (ArrayList<?>) WORLD.selectEntitiesWithinAABB(EntityItem.class, BLOCK, IEntitySelector.selectInventories);
            case 8: return new ArrayList<Object>(30);
            case 9: return new ArrayList<Object>(40);
            case 10: return new ArrayList<Object>();
            default: throw new AssertionError();
        }
    }

    private static long size(int which) {
        long tid = Thread.currentThread().getId();
        long best = Long.MAX_VALUE;
        for (int attempt = 0; attempt < 5; ++attempt) {
            long base = BEAN.getThreadAllocatedBytes(tid);
            for (int n = 0; n < LIVE.length; ++n) LIVE[n] = query(which);
            long allocated = BEAN.getThreadAllocatedBytes(tid) - base;
            if (attempt > 0) best = Math.min(best, allocated / LIVE.length);
        }
        return best;
    }

    private static final class Direct extends ArrayList<Object> {
        int reserves;
        @Override public void ensureCapacity(int n) {
            if (n != 30) throw new AssertionError();
            reserves++;
            super.ensureCapacity(n);
        }
    }

    private static final class Marker extends RuntimeException {}

    private static void scopes(boolean enabled) throws Exception {
        Direct direct = new Direct();
        Chunk real = WORLD.chunk;
        List<?>[] outer = new List<?>[1];
        WORLD.chunk = new Chunk(null, -2, 0) {
            @Override
            public void getEntitiesWithinAABBForEntity(Entity excluded, AxisAlignedBB box, List out,
                                                       IEntitySelector selector) {
                if (EntityQueryLists.defer(out) != enabled) throw new AssertionError();
                outer[0] = out;
                WORLD.chunk = real;
                real.getEntitiesWithinAABBForEntity(null, BLOCK, direct, selector);
                ArrayList<?> inner = query(0);
                if (inner == out || EntityQueryLists.defer(inner) || EntityQueryLists.defer(out) != enabled)
                    throw new AssertionError("nested query did not restore outer result");
                boolean[] foreign = {true};
                Thread t = new Thread(() -> foreign[0] = EntityQueryLists.defer(out));
                t.start();
                try {
                    t.join();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                if (foreign[0]) throw new AssertionError("cross-thread marker");
                throw new Marker();
            }
        };
        try {
            query(0);
            throw new AssertionError("missing chunk exception");
        } catch (Marker expected) {
            if (outer[0] == null || EntityQueryLists.defer(outer[0]) || direct.reserves != 1)
                throw new AssertionError("leaked scope or caller list changed");
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.getBoolean("nut.smallEntityQueries");
        long oldA = size(8), oldB = size(9), lazy = size(10);
        if (lazy <= 0 || oldA <= lazy || oldB <= oldA) throw new AssertionError("counter unavailable");
        for (int k = 0; k < 8; ++k) {
            long expected = enabled && k < 2 ? lazy : ((k & 1) == 0 ? oldA : oldB);
            long actual = size(k);
            if (actual != expected) throw new AssertionError(k + " " + actual + " vs " + expected);
        }

        scopes(enabled);
        // Grow well beyond both old capacities. Retained outer and inner
        // results must stay independent before, during and after a nested call.
        Random random = new Random(7);
        for (int k = 0; k < 1000; k++) {
            ArrayList actual = query(k & 1);
            ArrayList expected = new ArrayList((k & 1) == 0 ? 30 : 40);
            if (actual.getClass() != ArrayList.class || !actual.isEmpty()) throw new AssertionError();
            int n = random.nextInt(300);
            for (int i = 0; i < n; ++i) {
                Object value = i % 11 == 0 ? null : Integer.valueOf(random.nextInt(37));
                expected.add(value);
                actual.add(value);
                ArrayList nested = query((i ^ k) & 1);
                if (nested == actual || !nested.isEmpty()) throw new AssertionError();
                nested.add(value);
                nested.clear();
            }
            Collections.reverse(actual);
            Collections.reverse(expected);
            if (!actual.equals(expected) || !actual.subList(n / 2, n).equals(expected.subList(n / 2, n)))
                throw new AssertionError();
        }
        System.out.println("PASS: one-block queries enabled=" + enabled + " empty bytes=" + size(0) + "/"
                + size(1) + ", original=" + oldA + "/" + oldB + ", mutable nested results and dense growth");
    }
}
