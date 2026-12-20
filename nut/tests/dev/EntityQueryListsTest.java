import com.sun.management.ThreadMXBean;
import io.github.crucible.nut.EntityQueryLists;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import net.minecraft.command.IEntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.util.AxisAlignedBB;

public final class EntityQueryListsTest {
    private static final AxisAlignedBB BLOCK = AxisAlignedBB.getBoundingBox(-17, 0.5, 15, -16, 1.5, 16);
    private static final AxisAlignedBB WIDE = AxisAlignedBB.getBoundingBox(-17, 0.5, 15, -15.75, 1.5, 16);
    private static final Object[] LIVE = new Object[8192];
    private static final ThreadMXBean BEAN = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static ArrayList<?> query(int which) {
        switch (which) {
            case 0: return EntityQueryLists.excluding(null, BLOCK, IEntitySelector.selectInventories);
            case 1: return EntityQueryLists.typed(EntityItem.class, BLOCK, IEntitySelector.selectAnything);
            case 2: return EntityQueryLists.excluding(null, WIDE, IEntitySelector.selectInventories);
            case 3: return EntityQueryLists.typed(EntityItem.class, WIDE, IEntitySelector.selectAnything);
            case 4: return EntityQueryLists.excluding(null, BLOCK, null);
            case 5: return EntityQueryLists.typed(Entity.class, BLOCK, IEntitySelector.selectAnything);
            case 6: return EntityQueryLists.excluding(null, BLOCK, IEntitySelector.selectAnything);
            case 7: return EntityQueryLists.typed(EntityItem.class, BLOCK, IEntitySelector.selectInventories);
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

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void main(String[] args) {
        boolean enabled = Boolean.getBoolean("nut.smallEntityQueries");
        long oldA = size(8), oldB = size(9), lazy = size(10);
        if (lazy <= 0 || oldA <= lazy || oldB <= oldA) throw new AssertionError("counter unavailable");
        for (int k = 0; k < 8; ++k) {
            long expected = enabled && k < 2 ? lazy : ((k & 1) == 0 ? oldA : oldB);
            long actual = size(k);
            if (actual != expected) throw new AssertionError(k + " " + actual + " vs " + expected);
        }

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
