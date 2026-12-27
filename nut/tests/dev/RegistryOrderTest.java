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

    private static final class Probe {
        final StringBuilder visits;
        final char label;
        int hash;
        Runnable action;

        Probe(StringBuilder visits, char label, int hash) {
            this.visits = visits;
            this.label = label;
            this.hash = hash;
        }

        @Override public int hashCode() {
            visits.append(label);
            if (action != null) action.run();
            return hash;
        }

        @Override public boolean equals(Object other) {
            visits.append(Character.toLowerCase(label));
            return this == other;
        }
    }

    // Execute mutations in a lookup, not just before entering the check.
    @SuppressWarnings("unchecked")
    String mixed(int op, boolean optimized) throws Exception {
        Object index = access(RegistryNamespaced.class, "underlyingIntegerMap").get(registry);
        List<Object> slots = (List<Object>) access(ObjectIntIdentityMap.class, "field_148748_b").get(index);
        IdentityHashMap<Object,Integer> reverse = (IdentityHashMap<Object,Integer>) access(
                ObjectIntIdentityMap.class, "field_148749_a").get(index);
        Map<Object,String> inverse = (Map<Object,String>) access(RegistryNamespaced.class, "field_148758_b").get(registry);
        Object first = slots.get(ids[0]), upcoming = slots.get(ids[2]);
        StringBuilder visits = new StringBuilder();
        Probe a = new Probe(visits, 'A', first.hashCode());
        Probe b = new Probe(visits, 'B', first.hashCode());
        for (int p : new int[]{1, 3}) {
            Object old = slots.set(ids[p], p == 1 ? a : b);
            Object replacement = slots.get(ids[p]);
            reverse.put(replacement, reverse.remove(old));
            inverse.put(replacement, inverse.remove(old));
        }
        require(reference());
        visits.setLength(0);
        NutRegistryLayout view = NutRegistryLayout.captureBatch(registry, names, ids, ids.length);
        require(visits.length() == 0);
        if (!Boolean.getBoolean("nut.registryHeads")) {
            require(view == null);
            return "fallback";
        }
        require(view != null && !view.matches(registry) && view.dynamicEntries() == 2);
        switch (op) {
            case 0: break;
            case 1: reverse.put(first, 999); break;
            case 2: a.action = () -> inverse.put(upcoming, "test:changed"); break;
            case 3: a.action = () -> reverse.put(upcoming, 1234); break;
            case 4: a.action = () -> slots.set(ids[2], null); break;
            case 5: a.action = () -> Collections.swap(slots, ids[2], ids[4]); break;
            case 6: a.action = () -> slots.add(null); break;
            case 7: a.action = () -> { throw new IllegalStateException("probe"); }; break;
            case 8: a.action = () -> inverse.put(first, "test:seen"); break;
            case 9: b.hash ^= 1; break;
            case 10: a.action = () -> {
                Object next = new Probe(visits, 'C', first.hashCode());
                slots.set(ids[2], next);
                reverse.put(next, reverse.remove(upcoming));
                inverse.put(next, inverse.remove(upcoming));
            }; break;
            case 11: inverse.put(upcoming, "test:changed"); break;
            case 12: a.action = () -> inverse.put(upcoming, new String(names[2])); break;
            case 13: a.action = () -> slots.set(ids[0], null); break;
            case 14: reverse.put(a, 888); break;
            case 15: a.action = () -> { slots.add(null); slots.remove(slots.size() - 1); }; break;
            case 16: b.action = () -> reverse.put(slots.get(ids[5]), 1234); break;
            case 17: a.action = () -> reverse.put(b, 4567); break;
            case 18: a.action = () -> reverse.put(first, 999); break;
            case 19: b.action = () -> inverse.put(slots.get(ids[5]), "test:changed"); break;
            case 20: a.action = () -> {
                try {
                    IdentityHashMap<Object,Integer> replacement = new IdentityHashMap<>(reverse);
                    replacement.put(upcoming, 1234);
                    access(ObjectIntIdentityMap.class, "field_148749_a").set(index, replacement);
                } catch (Exception error) {
                    throw new AssertionError(error);
                }
            }; break;
            case 21:
                reverse.put(upcoming, 1234);
                int[] incorrectSlot = ids.clone();
                incorrectSlot[2] = 1234;
                require(NutRegistryLayout.captureBatch(registry, names, incorrectSlot, ids.length) == null);
                break;
            default: throw new AssertionError();
        }
        int result = -1;
        try {
            if (optimized) result = view.checkOrder(registry, names, ids, ids.length);
            if (result == -1) {
                require(visits.length() == 0);
                result = reference() ? 1 : 0;
            }
        } catch (java.util.ConcurrentModificationException expected) {
            require(op == 6 || op == 15);
            result = 2;
        } catch (IllegalStateException expected) {
            require(op == 7 && "probe".equals(expected.getMessage()));
            result = 3;
        }
        return result + "/" + visits;
    }

    private static void callbacks() throws Exception {
        for (int op = 0; op <= 21; ++op) {
            String baseline = new RegistryOrderTest(6).mixed(op, false);
            String actual = new RegistryOrderTest(6).mixed(op, true);
            if (!baseline.equals(actual)) throw new AssertionError(op + " " + baseline + " vs " + actual);
            if (op == 0 && Boolean.getBoolean("nut.registryHeads")) require(actual.equals("1/AaB"));
        }
    }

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
        callbacks();
        if (args.length > 0) new RegistryOrderTest(15601).bench();
        System.out.println("PASS: real FML slot order, mixed callbacks, holes, same-hash replacement, changed reverse IDs and custom list");
    }
}
