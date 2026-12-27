package cpw.mods.fml.common.registry;

import net.minecraft.util.ObjectIntIdentityMap;
import net.minecraft.util.RegistryNamespaced;
import net.minecraft.util.NutRegistryLayout;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Exercise the real FML maps including independent changes to the reverse views. */
public final class RegistryOrderTest {
    private static volatile int sink;

    private static Field access(Class<?> type, String field) throws Exception {
        Field result = type.getDeclaredField(field);
        result.setAccessible(true);
        return result;
    }

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    private final FMLControlledNamespacedRegistry<Object> registry =
            new FMLControlledNamespacedRegistry<>(null, 65535, 0, Object.class, (char) 2);
    private final String[] names;
    private final int[] ids;

    RegistryOrderTest(int n) throws Exception {
        ids = new int[n];
        names = new String[n];
        Method add = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
                "addObjectRaw", int.class, String.class, Object.class);
        add.setAccessible(true);
        for (int i = 0; i < n; ++i) {
            ids[i] = 4 * i + 3;
            names[i] = i == 0 ? "test:Aa" : "test:part/" + i;
            add.invoke(registry, ids[i], names[i], new Object());
        }
    }

    boolean reference() {
        int i = 0;
        for (Object entry : registry.typeSafeIterable()) {
            if (i == ids.length || ids[i] != registry.getId(entry)
                    || !names[i].equals(registry.getNameForObject(entry))) return false;
            i++;
        }
        return i == ids.length;
    }

    private NutRegistryLayout snapshot() {
        NutRegistryLayout view = NutRegistryLayout.capture(registry, names, ids, ids.length);
        require(view != null && view.matches(registry));
        require(view.hasHeads() == Boolean.getBoolean("nut.registryHeads"));
        return view;
    }

    void check(boolean expected) {
        require(reference() == expected);
        require(registry.nutMatchOrder(names, ids, ids.length) == (expected ? 1 : 0));
    }

    @SuppressWarnings("unchecked")
    void mutate() throws Exception {
        Object index = access(RegistryNamespaced.class, "underlyingIntegerMap").get(registry);
        Field f = access(ObjectIntIdentityMap.class, "field_148748_b");
        List<Object> slots = (List<Object>) f.get(index);
        IdentityHashMap<Object,Integer> reverse = (IdentityHashMap<Object,Integer>) access(
                ObjectIntIdentityMap.class, "field_148749_a").get(index);
        Map<Object,String> inverse = (Map<Object,String>) access(RegistryNamespaced.class, "field_148758_b").get(registry);
        check(true);
        NutRegistryLayout original = snapshot();
        Object first = slots.get(ids[0]);
        inverse.put(first, "test:BB");
        require(!original.matches(registry));
        check(false);
        inverse.put(first, new String(names[0]));
        check(true);
        NutRegistryLayout resized = snapshot();
        slots.add(first);
        require(!resized.matches(registry));
        check(false);
        slots.remove(slots.size()-1);
        Random random = new Random(120);
        for (int i = 0; i < 250; i++) {
            int id = ids[random.nextInt(ids.length)];
            Object entry = slots.get(id);
            NutRegistryLayout view = snapshot();
            reverse.put(entry, id + 1);
            require(!view.matches(registry));
            check(false);
            reverse.put(entry, id);
            view = snapshot();
            Collections.swap(slots, id, id == 3 ? 7 : 3);
            require(!view.matches(registry));
            check(false);
            Collections.swap(slots, id, id == 3 ? 7 : 3);
            slots.set(id, null);
            require(!view.matches(registry));
            check(false);
            slots.set(id, entry);
            check(true);
        }
        NutRegistryLayout intact = snapshot();
        require(!intact.matches(new RegistryOrderTest(257).registry));
        f.set(index, new ArrayList<Object>(slots) {});
        require(!intact.matches(registry));
        require(NutRegistryLayout.capture(registry, names, ids, ids.length) == null);
        require(registry.nutMatchOrder(names, ids, ids.length) == -1);
        f.set(index, slots);
        check(true);
        // Same contents, different backing map, no structural reuse allowed.
        Field map = access(ObjectIntIdentityMap.class, "field_148749_a");
        map.set(index, new IdentityHashMap<>(reverse));
        require(!intact.matches(registry));
        map.set(index, reverse);
        // Exercise all mutation directions of the inverse and its views.
        for (int i = 0; i < 128; ++i) {
            Object key = slots.get(ids[i]);
            NutRegistryLayout old = snapshot();
            String name = inverse.remove(key);
            inverse.put(key, name + "mod");
            require(!old.matches(registry));
            check(false);
            inverse.put(key, name);
            check(true);
        }
        NutRegistryLayout view = snapshot();
        Map.Entry<Object, String> e = inverse.entrySet().iterator().next();
        String oldName = e.getValue();
        e.setValue(oldName + "x");
        require(!view.matches(registry));
        check(false);
        // Restore the name first. An unrelated invalid mapping must not be
        // able to hide a failed equality guard.
        inverse.put(e.getKey(), oldName);
        check(true);
        snapshot();
        Object custom = new Object() { @Override public int hashCode() { return 987; } };
        slots.set(ids[0], custom);
        inverse.remove(first);
        inverse.put(custom, names[0]);
        reverse.remove(first);
        reverse.put(custom, ids[0]);
        check(true);
        require(NutRegistryLayout.capture(registry, names, ids, ids.length) == null);
        Object inherited = new CustomChild();
        slots.set(ids[0], inherited);
        inverse.remove(custom);
        inverse.put(inherited, names[0]);
        reverse.remove(custom);
        reverse.put(inherited, ids[0]);
        check(true);
        require(NutRegistryLayout.capture(registry, names, ids, ids.length) == null);
    }

    public static class CustomParent {
        @Override public boolean equals(Object peer) { return this == peer; }
    }
    public static final class CustomChild extends CustomParent {}

    void bench() {
        long[][] values = new long[2][11];
        for (int pass = -8; pass < 11; pass++) {
            for (int j = 0; j < 2; j++) {
                int mode = j ^ (pass & 1);
                int hits = 0;
                long start = System.nanoTime();
                for (int k = 0; k < 64; k++)
                    if (mode == 0 ? reference() : registry.nutMatchOrder(names, ids, ids.length) == 1) hits++;
                if (pass >= 0) values[mode][pass] = System.nanoTime() - start;
                require(hits == 64);
                sink = hits;
            }
        }
        for (int i = 0; i < 2; ++i) {
            Arrays.sort(values[i]);
            System.out.printf("Registry entries=%d direct=%b median=%.4f ms/scan%n", ids.length, i != 0,
                    values[i][5] / 64e6);
        }
    }

    public static void main(String[] args) throws Exception {
        new RegistryOrderTest(0).check(true);
        new RegistryOrderTest(257).mutate();
        if (args.length > 0) new RegistryOrderTest(15601).bench();
        System.out.println("PASS: real FML slot order, holes, same-hash replacement, changed reverse IDs and custom list");
    }
}
