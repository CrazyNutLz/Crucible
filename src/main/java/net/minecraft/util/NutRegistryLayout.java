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

    public boolean hasHeads() { return names != null; }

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
            if (pos == count || !IDENTITY.get(value.getClass())
                    || parent.getIDForObject(value) != ids[pos]
                    || !names[pos].equals(parent.getNameForObject(value))) return null;
            ++pos;
        }
        return pos == count && view.matches(registry) ? view : null;
    }

    /** A miss only disables the view. The caller compares through FML before
     * deciding whether to invalidate the packed image. Equal replacements are OK.
     */
    public boolean matches(FMLControlledNamespacedRegistry<?> registry) {
        if (owner != registry || owner.underlyingIntegerMap != index || slots != index.field_148748_b
                || reverse != index.field_148749_a || forward != owner.registryObjects
                || forward.inverse() != owner.field_148758_b || slots.size() != bySlot.length
                || reverse.size() != byObject.length || forward.size() != byObject.length)
            return false;
        for (int i = 0; i < bySlot.length; ++i)
            if (slots.get(i) != bySlot[i]) return false;
        // Replacing a value in an IdentityHashMap need not change its size or modCount.
        // Read all actual values, including those for IDs > 127, in table order.
        for (int i = 0; i < byObject.length; ++i)
            if (reverse.get(byObject[i]) != idValues[i]) return false;
        if (names != null) return names.unchanged(forward);
        int i = 0;
        for (Map.Entry<?, ?> row : forward.entrySet()) {
            if (i == nameKeys.length || row.getKey() != nameKeys[i] || row.getValue() != nameValues[i]) return false;
            ++i;
        }
        return i == nameKeys.length;
    }
}
