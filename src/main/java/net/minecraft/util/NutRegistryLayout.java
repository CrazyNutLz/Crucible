package net.minecraft.util;

import com.google.common.collect.HashBiMap;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recheck the three projections of a stock FML registry in their own storage
 * order. One short-lived view per save batch. Never release these references
 * to an NBT list, an IO worker or another batch.
 */
public final class NutRegistryLayout {
    private static final ClassValue<Boolean> IDENTITY = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try {
                if (Modifier.isPublic(type.getModifiers())) {
                    // Class.getMethod may link every declared method, including
                    // unrelated signatures from optional client dependencies.
                    // Resolve only the two virtual methods, without invoking them.
                    MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                    return lookup.revealDirect(lookup.findVirtual(type, "hashCode",
                            MethodType.methodType(int.class))).getDeclaringClass() == Object.class
                            && lookup.revealDirect(lookup.findVirtual(type, "equals",
                            MethodType.methodType(boolean.class, Object.class))).getDeclaringClass() == Object.class;
                }
                // Anonymous and package-private blocks are not public lookup targets.
                return type.getMethod("hashCode").getDeclaringClass() == Object.class
                        && type.getMethod("equals", Object.class).getDeclaringClass() == Object.class;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unknown) {
                return false;
            }
        }
    };

    private final RegistryNamespaced owner;
    private final ObjectIntIdentityMap index;
    private final List<?> slots;
    private final IdentityHashMap<?, ?> reverse;
    private final HashBiMap<?, ?> forward;
    private final Object[] bySlot;
    private final Object[] byObject, idValues;
    private final Object[] nameKeys, nameValues;
    private final NutRegistryNames names;
    private static final boolean HEADS = Boolean.getBoolean("nut.registryHeads");

    // Only a verified inverse map may skip individual name lookups. An
    // unrecognized entry costs another full head comparison after its call.
    private static final int MAX_DYNAMIC = 8;
    private Object[] stableEntries;
    private int[] limits;
    private int dynamic;

    public boolean hasHeads() { return names != null; }
    public int dynamicEntries() { return dynamic; }

    private NutRegistryLayout(RegistryNamespaced owner, ObjectIntIdentityMap index, HashBiMap<?, ?> forward) {
        this.owner = owner;
        this.index = index;
        this.forward = forward;
        slots = index.field_148748_b;
        reverse = index.field_148749_a;
        bySlot = slots.toArray();
        byObject = reverse.keySet().toArray();
        idValues = new Object[byObject.length];
        for (int i = 0; i < byObject.length; i++) idValues[i] = reverse.get(byObject[i]);
        names = HEADS ? NutRegistryNames.capture(forward) : null;
        if (names != null) {
            nameKeys = nameValues = null;
            return;
        }
        nameKeys = new Object[forward.size()];
        nameValues = new Object[forward.size()];
        int i = 0;
        for (Map.Entry<?, ?> row : forward.entrySet()) {
            nameKeys[i] = row.getKey();
            nameValues[i++] = row.getValue();
        }
    }

    /** Called only after the canonical serializer and the original order check.
     * Any non-stock container, mutable key equality or unexpected cardinality
     * retains the original comparison. No registration callback is intercepted.
     */
    public static NutRegistryLayout capture(FMLControlledNamespacedRegistry<?> registry,
                                            String[] names, int[] ids, int count) {
        return capture(registry, names, ids, count, false);
    }

    /** A batch can consume a mixed view only via checkOrder. */
    public static NutRegistryLayout captureBatch(FMLControlledNamespacedRegistry<?> registry,
                                                 String[] names, int[] ids, int count) {
        return capture(registry, names, ids, count, true);
    }

    private static NutRegistryLayout capture(FMLControlledNamespacedRegistry<?> registry,
                                             String[] names, int[] ids, int count, boolean mixed) {
        if (registry.getClass() != FMLControlledNamespacedRegistry.class || count < 1 || count > 65536)
            return null;
        RegistryNamespaced parent = registry;
        ObjectIntIdentityMap index = parent.underlyingIntegerMap;
        if (index == null || index.getClass() != ObjectIntIdentityMap.class
                || index.field_148748_b == null || index.field_148748_b.getClass() != ArrayList.class
                || index.field_148748_b.size() > 65536
                || index.field_148749_a == null || index.field_148749_a.getClass() != IdentityHashMap.class
                || index.field_148749_a.size() != count || parent.registryObjects == null
                || parent.registryObjects.getClass() != HashBiMap.class) return null;
        HashBiMap<?, ?> map = (HashBiMap<?, ?>) parent.registryObjects;
        if (map.inverse() != parent.field_148758_b || map.size() != count) return null;
        NutRegistryLayout view = new NutRegistryLayout(parent, index, map);
        int pos = 0;
        for (Object value : view.bySlot) {
            if (value == null) continue;
            if (pos == count || parent.getIDForObject(value) != ids[pos]) return null;
            if (!IDENTITY.get(value.getClass())) {
                if (!mixed || view.names == null || view.dynamic == MAX_DYNAMIC) return null;
                // Order already called this entry. Do not call again on capture.
                if (view.limits == null) view.limits = new int[MAX_DYNAMIC + 1];
                view.limits[view.dynamic++] = pos + 1;
            } else if (!names[pos].equals(parent.getNameForObject(value))) return null;
            ++pos;
        }
        return pos == count && view.captureIds(ids, count) && view.structureMatches(registry) ? view : null;
    }

    /**
     * Within a run of identity keys, visit the actual reverse IDs in the
     * map's storage order. Never validate past a possible mod callback.
     * Only use this partition when the real IDs also match the ordered
     * slots. The slot number alone is never proof of an ID.
     */
    private boolean captureIds(int[] ids, int count) {
        if (dynamic == 0) return true;
        if (reverse.size() != count || byObject.length != count) return false;
        stableEntries = new Object[count];
        for (int pos = 0; pos < count; pos++) {
            int id = ids[pos];
            if (id < 0 || id >= bySlot.length || bySlot[id] == null || (pos > 0 && id <= ids[pos - 1])) return false;
            stableEntries[pos] = bySlot[id];
        }
        limits[dynamic] = count;
        int[] next = new int[dynamic + 1];
        for (int i = 0; i < dynamic; ++i) {
            stableEntries[limits[i] - 1] = null; // force the original lookup
            next[i + 1] = limits[i];
        }
        for (Object key : reverse.keySet()) {
            Object boxed = reverse.get(key);
            if (!(boxed instanceof Integer)) return false;
            int slot = (Integer) boxed;
            if (slot < 0 || slot >= bySlot.length || bySlot[slot] != key || key == null) return false;
            int part = 0;
            while (part < dynamic && slot > ids[limits[part] - 1]) ++part;
            int offset = next[part]++;
            if (offset >= limits[part]) return false;
            byObject[offset] = key;
            idValues[offset] = boxed;
        }
        for (int i = 0; i <= dynamic; ++i) if (next[i] != limits[i]) return false;
        return true;
    }

    private boolean sameIds(int part) {
        int begin = part == 0 ? 0 : limits[part - 1];
        int end = limits == null ? byObject.length : limits[part];
        for (int i = begin; i < end; ++i)
            if (reverse.get(byObject[i]) != idValues[i]) return false;
        return true;
    }

    /** A miss only disables the view. The caller compares through FML before
     * deciding whether to invalidate the packed image. Equal replacements are OK.
     */
    public boolean matches(FMLControlledNamespacedRegistry<?> registry) {
        return stableEntries == null && structureMatches(registry);
    }

    /**
     * -1 requests the original walk BEFORE any callback. Once a call can
     * have occurred, finish the original walk in order. Never start over.
     * An exception, including an iterator's concurrent modification failure,
     * must propagate as it does in FML.
     */
    public <T> int checkOrder(FMLControlledNamespacedRegistry<T> registry, String[] expected, int[] ids, int count) {
        if (stableEntries == null) return structureMatches(registry) ? 1 : -1;
        if (stableEntries.length != count || !sameIndex(registry) || !sameNames()) return -1;
        int pos = 0, part = 0;
        boolean stable = sameIds(0);
        for (T value : registry.typeSafeIterable()) {
            if (pos == count) return 0;
            // For exact Guava 17 a default identity query cannot invoke the
            // stored key, even on a hash collision. A null here marks a real
            // callback. Replacements also take the original lookup.
            if (!stable || stableEntries[pos] != value) {
                if (registry.getId(value) != ids[pos] || !expected[pos].equals(registry.getNameForObject(value)))
                    return 0;
                // A callback may change IDs, names, slots or the entire index.
                // On any doubt finish normally from the current iterator.
                stable = stable && stableEntries[pos] == null && sameIndex(registry)
                        && sameNames() && sameIds(++part);
            }
            ++pos;
        }
        return pos == count ? 1 : 0;
    }

    private boolean sameNames() {
        return forward == owner.registryObjects && forward.inverse() == owner.field_148758_b
                && names.unchanged(forward);
    }

    private boolean sameIndex(FMLControlledNamespacedRegistry<?> registry) {
        return owner == registry && owner.underlyingIntegerMap == index && slots == index.field_148748_b
                && reverse == index.field_148749_a && slots.size() == bySlot.length && reverse.size() == byObject.length;
    }

    private boolean structureMatches(FMLControlledNamespacedRegistry<?> registry) {
        if (!sameIndex(registry) || forward != owner.registryObjects
                || forward.inverse() != owner.field_148758_b || forward.size() != byObject.length)
            return false;
        for (int i = 0; i < bySlot.length; ++i)
            if (slots.get(i) != bySlot[i]) return false;
        // Replacing a value in an IdentityHashMap need not change its size or modCount.
        // Read all actual values, including those for IDs > 127, in table order.
        for (int part = 0; part <= dynamic; ++part) if (!sameIds(part)) return false;
        if (names != null) return names.unchanged(forward);
        int i = 0;
        for (Map.Entry<?, ?> row : forward.entrySet()) {
            if (i == nameKeys.length || row.getKey() != nameKeys[i] || row.getValue() != nameValues[i]) return false;
            ++i;
        }
        return i == nameKeys.length;
    }
}
