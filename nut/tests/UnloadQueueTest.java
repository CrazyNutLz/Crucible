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
        System.out.println("PASS: live Forge/CraftBukkit unload queue, signed coordinates and removal");
    }
}
