package net.minecraft.util;

import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;

import java.util.ArrayList;
import java.util.List;

/** Only validate the exact vanilla non-null slot order. Never expose the backing list. */
public final class NutRegistryCheck {
    private NutRegistryCheck() {}

    // -1: custom container, use its iterator. 0: changed. 1: every input matched.
    public static <T> int check(FMLControlledNamespacedRegistry<T> registry, Class<T> type,
                                String[] names, int[] ids, int count) {
        if (registry.getClass() != FMLControlledNamespacedRegistry.class) return -1;
        RegistryNamespaced parent = registry;
        ObjectIntIdentityMap index = parent.underlyingIntegerMap;
        if (index == null || index.getClass() != ObjectIntIdentityMap.class) return -1;
        List<?> slots = index.field_148748_b;
        if (slots == null || slots.getClass() != ArrayList.class) return -1;
        int pos = 0;
        int length = slots.size();
        for (int i = 0; i < length; ++i) {
            Object value = slots.get(i);
            if (value == null) continue;
            if (pos == count) return 0;
            T entry = type.cast(value);
            // Never infer an ID from the slot. A replacement can leave a
            // different reverse ID or name even when every slot is identical.
            if (ids[pos] != registry.getId(entry) || !names[pos].equals(registry.getNameForObject(entry)))
                return 0;
            ++pos;
        }
        return pos == count && length == slots.size() && parent.underlyingIntegerMap == index
                && index.field_148748_b == slots ? 1 : 0;
    }
}
