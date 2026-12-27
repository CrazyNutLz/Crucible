import io.github.crucible.nut.UnloadQueueView;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHash;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Random;
import java.util.Set;

public final class UnloadQueueTest {
    public static void main(String[] args) {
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
}
