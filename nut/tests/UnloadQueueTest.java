import io.github.crucible.nut.UnloadQueueView;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHash;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Random;
import java.util.Set;

public final class UnloadQueueTest {
    public static void main(String[] args) {
        popOrder();
        Random r = new Random(85356);
        Set<Long> reference = new HashSet<>();
        LongHashSet actual = new LongHashSet();
        Set<Long> view = new UnloadQueueView(actual);
        for (int i = 0; i < 5000; i++) {
            int x = i == 0 ? 0 : r.nextInt(3750000) - 1875000;
            int z = i == 0 ? 0 : r.nextInt(3750000) - 1875000;
            long vanilla = (x & 0xffffffffL) | ((long) z << 32);
            if ((i & 1) == 1) actual.add(x, z);
            else view.add(vanilla);
            reference.add(vanilla);
            if (!view.contains(vanilla) || !actual.contains(x, z) || view.add(vanilla)) throw new AssertionError(i);
            if (i % 5 == 0) {
                if (!view.remove(vanilla) || actual.contains(x, z)) throw new AssertionError("remove");
                reference.remove(vanilla);
            }
        }
        if (!view.equals(reference) || !reference.equals(view)) throw new AssertionError("directions");
        Iterator<Long> it = view.iterator();
        while (it.hasNext()) {
            long key = it.next();
            if ((key & 1) != 0) {
                reference.remove(key);
                it.remove();
            }
        }
        while (!actual.isEmpty()) {
            long key = actual.popFirst();
            if (!reference.remove((LongHash.msw(key) & 0xffffffffL) | ((long) LongHash.lsw(key) << 32)))
                throw new AssertionError("pop");
        }
        if (!reference.isEmpty() || !view.isEmpty()) throw new AssertionError("empty");
        for (int i = -50; i < 50; i++) if (actual.contains(i, ~i)) throw new AssertionError("drained");
        // In a 31-slot table 5 and the REMOVED sentinel start at index 15.
        // Probing a sentinel can observe a tombstone even when size is zero.
        LongHashSet unusual = new LongHashSet(31);
        if (unusual.contains(Long.MIN_VALUE) || !unusual.add(5) || !unusual.remove(5)
                || !unusual.isEmpty() || !unusual.contains(Long.MIN_VALUE))
            throw new AssertionError("legacy sentinel lookup");
        // A legacy removal of that sentinel can leave a real key at size 0.
        unusual.add(12);
        if (!unusual.remove(Long.MIN_VALUE) || !unusual.isEmpty() || !unusual.contains(12))
            throw new AssertionError("sentinel write");
        unusual.clear();
        if (unusual.contains(12) || unusual.contains(Long.MIN_VALUE) || !unusual.add(5)
                || !unusual.add(31) || !unusual.remove(5) || !unusual.contains(31))
            throw new AssertionError("collision after clear");
        System.out.println("PASS: live Forge/CraftBukkit unload queue, signed coordinates and removal");
    }

    private static void popOrder() {
        // Subclasses keep the original virtual remove and scan.
        class Plain extends LongHashSet {
            int removed;
            @Override public boolean remove(long key) {
                ++removed;
                return super.remove(key);
            }
        }
        Plain slow = new Plain();
        LongHashSet fast = new LongHashSet();
        Random r = new Random(1801);
        for (int step = 0; step < 120000; ++step) {
            long key = 1 + r.nextInt(4096);
            int action = r.nextInt(100);
            if (step % 4919 == 0) {
                slow.clear();
                fast.clear();
            } else if (action < 50) {
                if (slow.add(key) != fast.add(key)) throw new AssertionError("insert");
            } else if (action < 78) {
                if (slow.remove(key) != fast.remove(key)) throw new AssertionError("ticket");
            } else if (action == 78 && !slow.isEmpty()) {
                Iterator a = slow.iterator(), b = fast.iterator();
                if (!a.next().equals(b.next())) throw new AssertionError("iterator");
                a.remove();
                b.remove();
            } else if (slow.popFirst() != fast.popFirst()) throw new AssertionError("order " + step);
            if (slow.size() != fast.size()) throw new AssertionError("size");
            if (step % 1000 == 0 && !java.util.Arrays.equals(slow.toArray(), fast.toArray()))
                throw new AssertionError("layout");
        }
        if (slow.removed < 1000) throw new AssertionError("virtual remove");
        while (!slow.isEmpty()) if (slow.popFirst() != fast.popFirst()) throw new AssertionError("drain");
        if (fast.popFirst() != 0 || !fast.add(-7L) || fast.popFirst() != -7L) throw new AssertionError("refill");
        int before = slow.removed;
        slow.remove(5, 17);
        if (slow.removed != before + 1) throw new AssertionError("subclass");
        LongHashSet legacy = new LongHashSet(31);
        legacy.add(5L);
        legacy.remove(5L);
        legacy.remove(Integer.MIN_VALUE, Integer.MIN_VALUE);
        if (legacy.size() != -1) throw new AssertionError("tombstone write");
        legacy.add(12L);
        legacy.remove(0, Integer.MIN_VALUE + 12);
        if (legacy.contains(12L) || legacy.size() != -1) throw new AssertionError("legacy count");
    }
}
