package io.github.crucible.nut;

import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NutItemData;
import net.minecraft.util.NutRegistryLayout;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * One saveAllWorlds call or one group of simultaneous automatic unload
 * requests. Keep only strings, primitive IDs and sealed NBT bytes between
 * handoffs. A layout may additionally hold registry objects inside its local
 * batch only. Compare every input to serializeInto (including iteration order)
 * for each world. A count or hash alone is unsafe even within one tick.
 */
public final class RegistryBatch {
    private static final boolean DIRECT = Boolean.getBoolean("nut.directRegistryCheck");
    private static final boolean LAYOUT = Boolean.getBoolean("nut.registryLayout");
    private static final boolean SPLIT_IMAGE = Boolean.getBoolean("nut.splitItemImage");
    private boolean firstPacked;
    private NutItemData.Image image;
    private Order<Block> blocks;
    private Order<Item> items;
    private boolean attempted;
    private int hits;
    private int invalidations;
    private int generation;

    /** No game registries, world data, mod instances or mutable NBT are handed
     * off. Reset the counters and share only read-only order arrays and image.
     * Periodically exercise the original serializer even in a static pack. */
    RegistryBatch nextPass() {
        if (image == null || hits == 0 || invalidations != 0 || generation >= 7) return null;
        return copy(generation + 1);
    }

    // Only the internal, unpublished-to-callers slot can make these copies.
    // Borrowers never publish their changes or extend the lifetime of a slot.
    RegistryBatch borrow() {
        return copy(generation);
    }

    private RegistryBatch copy(int age) {
        RegistryBatch next = new RegistryBatch();
        next.blocks = new Order<>(blocks);
        next.items = new Order<>(items);
        next.image = image;
        next.generation = age;
        next.attempted = true;
        return next;
    }
    public boolean reused() { return hits > 0 && invalidations == 0; }

    private SaveLists unloadLists;

    /** Created lazily only for an explicitly matched automatic unload group. */
    public SaveLists unloadLists() {
        if (unloadLists == null) unloadLists = new SaveLists();
        return unloadLists;
    }

    public NBTTagList reuse() {
        if (image == null) return null;
        if (!blocks.matches(GameData.getBlockRegistry()) || !items.matches(GameData.getItemRegistry())) {
            ++invalidations;
            image = null; // use original FML for the rest of the pass
            return null;
        }
        ++hits;
        return image.newList();
    }

    /**
     * FML still owns the freshly built list. If both compression tasks
     * were accepted, let the first writer consume its own detachable view
     * of the sealed bytes. Only reuse() can validate a later handoff.
     */
    public NBTTagList captureForWrite(Map<String, Integer> mapping, NBTTagList original) {
        if (attempted) return original;
        capture(mapping, original);
        if (image == null || !image.split()) return original;
        firstPacked = true;
        return image.newList();
    }

    public void capture(Map<String, Integer> mapping, NBTTagList original) {
        if (attempted) return;
        attempted = true;
        if (mapping.isEmpty() || original.tagCount() != mapping.size()) return;
        Map<String, Integer> remaining = new HashMap<>(mapping);
        blocks = new Order<>(GameData.getBlockRegistry(), remaining);
        items = new Order<>(GameData.getItemRegistry(), remaining);
        if (!blocks.valid || !items.valid || !remaining.isEmpty()) return;
        try {
            image = new NutItemData.Image(original, SPLIT_IMAGE);
        } catch (IOException e) {
            LogManager.getLogger("NutSave").warn("Cannot pack ItemData, keeping normal FML serialization", e);
        }
    }

    public String stats() {
        return "itemDataHits=" + hits + " itemDataInvalidations=" + invalidations
                + " directRegistryChecks=" + (blocks == null || items == null ? 0 : blocks.direct + items.direct)
                + (LAYOUT ? " layoutChecks=" + (blocks == null || items == null ? 0 : blocks.indexed + items.indexed)
                    + " headLayouts=" + (blocks == null || items == null ? 0 : blocks.heads + items.heads)
                    + " dynamicEntries=" + (blocks == null || items == null ? 0 : blocks.dynamic + items.dynamic) : "")
                + (SPLIT_IMAGE ? " firstItemPacked=" + firstPacked : "")
                + " itemDataAge=" + generation + (unloadLists == null ? "" : unloadLists.stats());
    }

    private static final class Order<T> {
        final char prefix;
        final String[] names;
        final int[] ids;
        private NutRegistryLayout layout;
        int size, direct, indexed, heads, dynamic;
        boolean valid;

        Order(Order<T> source) {
            prefix = source.prefix;
            names = source.names;
            ids = source.ids;
            size = source.size;
            valid = source.valid;
        }

        Order(FMLControlledNamespacedRegistry<T> registry, Map<String, Integer> remaining) {
            prefix = registry.nutDiscriminator();
            names = new String[remaining.size()];
            ids = new int[names.length];
            for (T entry : registry.typeSafeIterable()) {
                String name = registry.getNameForObject(entry);
                Integer expected = remaining.remove(prefix + name);
                if (name == null || expected == null || expected != registry.getId(entry)) return;
                names[size] = name;
                ids[size++] = expected;
            }
            valid = true;
            if (LAYOUT) {
                layout = NutRegistryLayout.captureBatch(registry, names, ids, size);
                if (layout != null) dynamic = layout.dynamicEntries();
            }
        }

        boolean matches(FMLControlledNamespacedRegistry<T> registry) {
            if (registry.nutDiscriminator() != prefix) return false;
            if (LAYOUT && layout != null) {
                int match = layout.checkOrder(registry, names, ids, size);
                if (match >= 0) {
                    ++indexed;
                    if (layout.hasHeads()) ++heads;
                    return match == 1;
                }
                layout = null;
            }
            if (DIRECT && registry.getClass() == FMLControlledNamespacedRegistry.class) {
                int match = registry.nutMatchOrder(names, ids, size);
                if (match >= 0) {
                    ++direct;
                    return match == 1;
                }
            }
            int i = 0;
            for (T entry : registry.typeSafeIterable()) {
                if (i == size || ids[i] != registry.getId(entry) || !names[i].equals(registry.getNameForObject(entry)))
                    return false;
                ++i;
            }
            return i == size;
        }
    }
}
