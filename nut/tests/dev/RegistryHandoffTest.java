package io.github.crucible.nut;

import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.BlockStone;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Isolated JVM with real, initially empty FML maps. No running server. */
public final class RegistryHandoffTest {
    private static Method add;
    private static NBTTagList original;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static NBTTagList list(Map<String, Integer> entries) {
        NBTTagList result = new NBTTagList();
        for (Map.Entry<String, Integer> pair : entries.entrySet()) {
            NBTTagCompound row = new NBTTagCompound();
            row.setString("K", pair.getKey());
            row.setInteger("V", pair.getValue());
            result.appendTag(row);
        }
        return result;
    }

    private static final class ChangingItem extends Item {
        int calls;
        int hash = 1701;

        @Override public int hashCode() {
            ++calls;
            return hash;
        }
    }

    private static void mixed() throws Exception {
        ChangingItem special = new ChangingItem();
        add.invoke(GameData.getItemRegistry(), 23057, "lab:mixed", special);
        Map<String, Integer> entries = GameData.buildItemDataList().idMap;
        NBTTagList source = list(entries);
        RegistryBatch batch = new RegistryBatch();
        special.calls = 0;
        batch.capture(entries, source);
        check(special.calls == 1);
        check(batch.reuse().equals(source) && special.calls == 2);
        if (Boolean.getBoolean("nut.registryLayout") && Boolean.getBoolean("nut.registryHeads"))
            check(batch.stats().contains("layoutChecks=2 headLayouts=2 dynamicEntries=1 "));
        RegistryBatch next = batch.nextPass();
        check(next != null && next.reuse().equals(source) && special.calls == 3);
        if (Boolean.getBoolean("nut.registryLayout")) check(next.stats().contains("dynamicEntries=0 "));
        ++special.hash;
        check(batch.reuse() == null && special.calls == 4);
        check(batch.reuse() == null && special.calls == 4 && !batch.reused());
        check(batch.stats().contains("itemDataInvalidations=1 "));
        check(next.reuse() == null && special.calls == 5);
        --special.hash;
    }

    private static RegistryBatch seed(RegistryBatch batch) throws Exception {
        check(batch.reuse() == null);
        Map<String, Integer> entries = GameData.buildItemDataList().idMap;
        original = list(entries);
        check(entries.size() == 2);
        check(batch.captureForWrite(entries, original) == original); // small list
        NBTTagList foreign = new NBTTagList();
        // A second request or an unsuitable source must stay on its own path.
        check(batch.captureForWrite(entries, foreign) == foreign);
        RegistryBatch rejected = new RegistryBatch();
        check(rejected.captureForWrite(entries, foreign) == foreign);
        check(rejected.captureForWrite(entries, original) == original && rejected.reuse() == null);
        check(!batch.reused() && batch.stats().contains("itemDataHits=0 "));
        check(batch.nextPass() == null); // a one-world pass never confirmed its own image
        check(batch.reuse().equals(original));
        if (Boolean.getBoolean("nut.registryLayout")) {
            check(batch.stats().contains("layoutChecks=2 "));
            check(batch.stats().contains("headLayouts=" + (Boolean.getBoolean("nut.registryHeads") ? "2" : "0")));
        }
        return batch;
    }

    private static void largeList() throws Exception {
        boolean split = Boolean.getBoolean("nut.splitItemImage");
        Map<String, Integer> entries = GameData.buildItemDataList().idMap;
        NBTTagList big = list(entries);
        big.getCompoundTagAt(0).setByteArray("padding", new byte[524288]);
        RegistryBatch batch = new RegistryBatch();
        NBTTagList result = batch.captureForWrite(entries, big);
        boolean enabled = split && Integer.getInteger("nut.gzipWorkers", 0) >= 2;
        check(enabled == (result != big));
        check(!batch.reused() && batch.nextPass() == null && result.equals(big));
        if (enabled) {
            check(batch.stats().contains("firstItemPacked=true"));
            result.getCompoundTagAt(0).setString("K", "first copy only");
            check(!result.equals(big));
        }
        check(batch.reuse().equals(big));
        check(batch.captureForWrite(entries, big) == big);
    }

    private static void ownership() throws Exception {
        RegistryHandoff handoff = new RegistryHandoff();
        RegistryBatch cold = seed(new RegistryBatch());
        long start = Long.MAX_VALUE - 10;
        handoff.publish(cold, start);
        RegistryBatch warm = handoff.take(true, start + 24);
        check(warm != cold && warm.stats().contains("itemDataAge=1"));
        check(warm.stats().contains("itemDataHits=0 "));
        NBTTagList edited = warm.reuse();
        if (Boolean.getBoolean("nut.registryLayout"))
            check(warm.stats().contains("layoutChecks=0 "));
        edited.getCompoundTagAt(0).setInteger("V", -123);
        check(!edited.equals(original) && cold.reuse().equals(original) && warm.reuse().equals(original));
        check(handoff.take(true, start + 25).reuse() == null);
        handoff.publish(cold, 0);
        check(handoff.take(true, TimeUnit.MINUTES.toNanos(15)).reuse() == null);
        handoff.publish(cold, 1);
        check(handoff.take(true, 0).reuse() == null);
        handoff.publish(cold, 0);
        check(handoff.take(false, 0) == null && handoff.take(true, 0).reuse() == null);
        handoff.publish(cold, 0);
        FutureTask<Boolean> foreign = new FutureTask<>(() -> handoff.take(true, 1).reuse() == null);
        new Thread(foreign).start();
        check(foreign.get() && handoff.take(true, 2).reuse() == null);
        for (int i = 1; i < 8; i++) {
            handoff.publish(cold, 1);
            cold = handoff.take(true, 2);
            check(cold.reuse().equals(original) && cold.stats().contains("itemDataAge=" + i));
        }
        handoff.publish(cold, 1);
        check(handoff.take(true, 2).reuse() == null);
    }

    private static void timedBorrow() throws Exception {
        RegistryHandoff slot = new RegistryHandoff();
        RegistryBatch source = seed(new RegistryBatch());
        long start = Long.MAX_VALUE - 7;
        slot.publish(source, start);
        FutureTask<Boolean> foreign = new FutureTask<>(() -> slot.borrowUnload(start + 5) == null);
        new Thread(foreign).start();
        check(foreign.get());
        RegistryBatch a = slot.borrowUnload(start + 32), b = slot.borrowUnload(start + 33);
        check(a != null && b != null && a != b && a != source && b != source);
        NBTTagList modified = a.reuse();
        modified.getCompoundTagAt(0).setInteger("V", -777);
        check(!modified.equals(original) && b.reuse().equals(original));
        check(slot.borrowUnload(start + TimeUnit.SECONDS.toNanos(60)) == null);
        check(slot.borrowUnload(start + 10) == null);
        slot.publish(source, 1234);
        check(slot.borrowUnload(1233) == null);
        slot.publish(source, 5678);
        slot.discard();
        check(slot.borrowUnload(5679) == null);
    }

    private static void matchedUnloads() throws Exception {
        Object h = new Object(), info = new Object();
        FutureTask<Boolean> foreign = new FutureTask<>(() -> WorldSaveBatch.borrowUnload(h, info) == null);
        new Thread(foreign).start();
        check(foreign.get() && WorldSaveBatch.borrowUnload(null, info) == null);
        for (int i = 0; i < 256; i++) {
            try (WorldSaveBatch.UnloadScope s = WorldSaveBatch.borrowUnload(h, info)) {
                check(s != null && !s.reused() && WorldSaveBatch.borrowUnload(h, info) == null);
                check(WorldSaveBatch.registry(h, info) == null);
                try (WorldSaveBatch.MetadataScope wrong = WorldSaveBatch.enterMetadata(h, h)) {
                    check(WorldSaveBatch.registry(h, info) == null && WorldSaveBatch.registry(h, h) == null);
                    try (WorldSaveBatch.MetadataScope nested = WorldSaveBatch.enterMetadata(h, info)) {
                        check(WorldSaveBatch.registry(h, info) == null);
                    }
                }
                try (WorldSaveBatch.MetadataScope ok = WorldSaveBatch.enterMetadata(h, info)) {
                    check(ok != null && WorldSaveBatch.lists() == null && WorldSaveBatch.registry(info, h) == null);
                    try (WorldSaveBatch.MetadataScope nested = WorldSaveBatch.enterMetadata(h, info)) {
                        check(WorldSaveBatch.registry(h, info) == null);
                    }
                    RegistryBatch copy = WorldSaveBatch.registry(h, info);
                    check(copy != null && copy.reuse().equals(original) && s.reused());
                    check(WorldSaveBatch.registry(h, info) == null);
                }
                try (WorldSaveBatch.MetadataScope again = WorldSaveBatch.enterMetadata(h, info)) {
                    check(WorldSaveBatch.registry(h, info) == null);
                }
            }
            check(WorldSaveBatch.registry(h, info) == null);
        }
    }

    private static void lifecycle() throws Exception {
        boolean enabled = Boolean.getBoolean("nut.carryRegistry");
        boolean snapshot = Boolean.getBoolean("nut.unloadSnapshot");
        check(WorldSaveBatch.unloadSnapshots() == snapshot);
        Object h = new Object(), info = new Object();
        check(WorldSaveBatch.borrowUnload(h, info) == null);
        try (WorldSaveBatch a = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            a.complete();
        }
        try (WorldSaveBatch b = new WorldSaveBatch(true)) {
            check((WorldSaveBatch.registry().reuse() != null) == enabled);
            // Deliberately incomplete. No handoff even if there were valid hits.
        }
        check(WorldSaveBatch.borrowUnload(h, info) == null);
        try (WorldSaveBatch c = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            try (WorldSaveBatch nested = new WorldSaveBatch(true)) {
                seed(WorldSaveBatch.registry());
                nested.complete();
            }
            c.complete();
        }
        check(WorldSaveBatch.borrowUnload(h, info) == null);
        try (WorldSaveBatch d = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            d.complete();
        }
        try (WorldSaveBatch stop = new WorldSaveBatch(false)) {
            check(WorldSaveBatch.registry() == null);
            stop.complete();
        }
        check(WorldSaveBatch.borrowUnload(h, info) == null);
        try (WorldSaveBatch e = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            e.complete();
        }
        try (WorldSaveBatch.UnloadScope unload = new WorldSaveBatch.UnloadScope(
                WorldSaveBatch.forUnloadGroup(), new Object(), new Object());
                WorldSaveBatch f = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            f.complete();
        }
        try (WorldSaveBatch g = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            g.complete();
        }
        if (snapshot) matchedUnloads();
        else check(WorldSaveBatch.borrowUnload(h, info) == null);
        // Change a real registry between passes. The very first validation
        // must retire the old image even when an offered handoff is available.
        add.invoke(GameData.getItemRegistry(), 20481, "lab:new", new Item());
        if (snapshot) {
            try (WorldSaveBatch.UnloadScope s = WorldSaveBatch.borrowUnload(h, info);
                    WorldSaveBatch.MetadataScope ok = WorldSaveBatch.enterMetadata(h, info)) {
                RegistryBatch copy = WorldSaveBatch.registry(h, info);
                check(copy != null && copy.reuse() == null && !s.reused());
                check(copy.stats().contains("itemDataInvalidations=1"));
            }
            check(WorldSaveBatch.borrowUnload(h, info) == null);
        }
        try (WorldSaveBatch changed = new WorldSaveBatch(true)) {
            RegistryBatch batch = WorldSaveBatch.registry();
            check(batch.reuse() == null && batch.nextPass() == null);
            check(batch.stats().contains("itemDataInvalidations=" + (enabled ? 1 : 0)));
            changed.complete();
        }
    }

    public static void main(String[] args) throws Exception {
        add = FMLControlledNamespacedRegistry.class.getDeclaredMethod("addObjectRaw", int.class, String.class, Object.class);
        add.setAccessible(true);
        add.invoke(GameData.getBlockRegistry(), 81, "lab:stone", new BlockStone());
        add.invoke(GameData.getItemRegistry(), 17000, "lab:test", new Item());
        largeList();
        ownership();
        timedBorrow();
        lifecycle();
        mixed();
        System.out.println("PASS: verified registry handoff, first-world mutation, detach, age, nested, abort and shutdown");
    }
}
