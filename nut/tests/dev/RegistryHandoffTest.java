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

    private static RegistryBatch seed(RegistryBatch batch) throws Exception {
        check(batch.reuse() == null);
        Map<String, Integer> entries = GameData.buildItemDataList().idMap;
        original = new NBTTagList();
        for (Map.Entry<String, Integer> pair : entries.entrySet()) {
            NBTTagCompound row = new NBTTagCompound();
            row.setString("K", pair.getKey());
            row.setInteger("V", pair.getValue());
            original.appendTag(row);
        }
        check(entries.size() == 2);
        batch.capture(entries, original);
        check(batch.nextPass() == null); // a one-world pass never confirmed its own image
        check(batch.reuse().equals(original));
        if (Boolean.getBoolean("nut.registryLayout")) {
            check(batch.stats().contains("layoutChecks=2 "));
            check(batch.stats().contains("headLayouts=" + (Boolean.getBoolean("nut.registryHeads") ? "2" : "0")));
        }
        return batch;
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

    private static void lifecycle() throws Exception {
        boolean enabled = Boolean.getBoolean("nut.carryRegistry");
        try (WorldSaveBatch a = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            a.complete();
        }
        try (WorldSaveBatch b = new WorldSaveBatch(true)) {
            check((WorldSaveBatch.registry().reuse() != null) == enabled);
            // Deliberately incomplete. No handoff even if there were valid hits.
        }
        try (WorldSaveBatch c = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            try (WorldSaveBatch nested = new WorldSaveBatch(true)) {
                seed(WorldSaveBatch.registry());
                nested.complete();
            }
            c.complete();
        }
        try (WorldSaveBatch d = new WorldSaveBatch(true)) {
            seed(WorldSaveBatch.registry());
            d.complete();
        }
        try (WorldSaveBatch stop = new WorldSaveBatch(false)) {
            check(WorldSaveBatch.registry() == null);
            stop.complete();
        }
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
        // Change a real registry between passes. The very first validation
        // must retire the old image even when an offered handoff is available.
        add.invoke(GameData.getItemRegistry(), 20481, "lab:new", new Item());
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
        ownership();
        lifecycle();
        System.out.println("PASS: verified registry handoff, first-world mutation, detach, age, nested, abort and shutdown");
    }
}
