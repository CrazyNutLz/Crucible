package cpw.mods.fml.common.registry;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NutItemData;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;
import io.github.crucible.nut.RegistryBatch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Runs with the MCP-named development jar, not inside a world. */
public final class ItemDataTest {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static NBTTagCompound entry(int id) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("K", "\u0001test:测试\000" + id);
        tag.setInteger("V", id);
        return tag;
    }

    static byte[] encode(NBTTagList list) throws Exception {
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("ItemData", list);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        CompressedStreamTools.write(root, new DataOutputStream(buf));
        return buf.toByteArray();
    }

    static NBTTagList read(byte[] bytes) throws Exception {
        return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(bytes))).getTagList("ItemData", 10);
    }

    static void copies() throws Exception {
        NBTTagList original = new NBTTagList();
        for (int i = 0; i < 15601; i++) original.appendTag(entry(i));
        byte[] source = encode(original);
        NutItemData.Image image = new NutItemData.Image(original);
        original.removeTag(1);
        NBTTagList other = image.newList();
        require(other.tagCount() == 15601 && other.func_150303_d() == 10);
        require(Arrays.equals(source, encode(other)));
        NBTTagList edited = image.newList();
        edited.getCompoundTagAt(0).setInteger("V", 90001);
        edited.func_150304_a(2, entry(80002));
        edited.removeTag(1);
        edited.appendTag(entry(70000));
        NBTTagList back = read(encode(edited));
        require(back.tagCount() == 15601 && back.getCompoundTagAt(0).getInteger("V") == 90001
                && back.getCompoundTagAt(1).getInteger("V") == 80002
                && back.getCompoundTagAt(15600).getInteger("V") == 70000);
        require(edited.equals(back) && edited.hashCode() == back.hashCode());
        NBTTagList copy = (NBTTagList) other.copy();
        copy.getCompoundTagAt(3).setString("K", "edited");
        require(!copy.equals(other) && other.equals(read(source)));
        require(Arrays.equals(source, encode(other)));
        ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 64; ++i) {
                final int id = i;
                tasks.add(() -> {
                    NBTTagList own = image.newList();
                    if ((id % 8) == 0) own.getCompoundTagAt(id).setInteger("V", -1);
                    return Arrays.equals(source, encode(own)) == ((id % 8) != 0);
                });
            }
            for (Future<Boolean> result : threads.invokeAll(tasks)) require(result.get());
        } finally {
            threads.shutdownNow();
        }
        System.out.println("PASS: original NBT bytes, copy, mutation, 64 concurrent world lists");
    }

    static final class Registry extends FMLControlledNamespacedRegistry<Integer> {
        final List<Integer> order = new ArrayList<>(Arrays.asList(0, 1, 2));
        final String[] names = {"test:Aa", "test:BB", "test:other"};
        final int[] ids = {8, 49152, 65535};
        Registry() { super(null, 65535, 0, Integer.class, (char) 1); }
        @Override public Iterable<Integer> typeSafeIterable() { return order; }
        @Override public String getNameForObject(Object item) { return names[(Integer) item]; }
        @Override public int getId(Integer item) { return ids[item]; }
    }

    static void validation() throws Exception {
        Registry r = new Registry();
        Map<String, Integer> remaining = new HashMap<>();
        r.serializeInto(remaining);
        Class<?> order = Class.forName("io.github.crucible.nut.RegistryBatch$Order");
        Constructor<?> ctor = order.getDeclaredConstructor(FMLControlledNamespacedRegistry.class, Map.class);
        ctor.setAccessible(true);
        Method matches = order.getDeclaredMethod("matches", FMLControlledNamespacedRegistry.class);
        matches.setAccessible(true);
        Object captured = ctor.newInstance(r, remaining);
        require(remaining.isEmpty() && (boolean) matches.invoke(captured, r));
        r.ids[1] = 8;
        require(!(boolean) matches.invoke(captured, r));
        r.ids[1] = 49152;
        // Same Java hash and size. A checksum-only guard would be insufficient.
        r.names[0] = "test:BB";
        require(!(boolean) matches.invoke(captured, r));
        r.names[0] = "test:Aa";
        Collections.swap(r.order, 0, 1);
        require(!(boolean) matches.invoke(captured, r));
        Collections.swap(r.order, 0, 1);
        r.order.remove(2);
        require(!(boolean) matches.invoke(captured, r));
        r.order.add(2);
        require((boolean) matches.invoke(captured, r));
        r.order.add(1);
        require(!(boolean) matches.invoke(captured, r));
        require(WorldSaveBatch.registry() == null);
        try (WorldSaveBatch outer = new WorldSaveBatch(true)) {
            Object batch = WorldSaveBatch.registry();
            require(batch != null);
            try (WorldSaveBatch shutdown = new WorldSaveBatch(false)) {
                require(WorldSaveBatch.registry() == null);
            }
            require(WorldSaveBatch.registry() == batch);
        }
        require(WorldSaveBatch.registry() == null);
        System.out.println("PASS: registry id, same-hash name, reorder, remove, add, nested pass");
    }

    public static void main(String[] args) throws Exception {
        copies();
        validation();
        unloadScope();
        unloadLists();
    }

    private static void unloadLists() throws Exception {
        RegistryBatch group = WorldSaveBatch.forUnloadGroup();
        boolean enabled = Boolean.getBoolean("nut.packUnloadLists") && Boolean.getBoolean("nut.packSaveLists")
                && group != null;
        Object h = new Object(), info = new Object();
        require(WorldSaveBatch.lists() == null && WorldSaveBatch.enterMetadata(h, info) == null);
        if (group == null) return;
        for (int i = 0; i < 2; i++) {
            try (WorldSaveBatch.UnloadScope owner = new WorldSaveBatch.UnloadScope(group, h, info)) {
                require(WorldSaveBatch.lists() == null);
                try (WorldSaveBatch.MetadataScope other = WorldSaveBatch.enterMetadata(new Object(), info)) {
                    require(WorldSaveBatch.lists() == null);
                    if (enabled) try (WorldSaveBatch.MetadataScope inner = WorldSaveBatch.enterMetadata(h, info)) {
                        require(WorldSaveBatch.lists() == null && WorldSaveBatch.registry(h, info) == null);
                    }
                }
                try (WorldSaveBatch.MetadataScope active = WorldSaveBatch.enterMetadata(h, info)) {
                    require((active != null) == enabled);
                    require(WorldSaveBatch.lists() == (enabled ? group.unloadLists() : null));
                    if (enabled) {
                        java.util.concurrent.FutureTask<Boolean> test = new java.util.concurrent.FutureTask<>(() ->
                                WorldSaveBatch.enterMetadata(h, info) == null && WorldSaveBatch.lists() == null);
                        new Thread(test).start();
                        require(test.get());
                        try (WorldSaveBatch.MetadataScope same = WorldSaveBatch.enterMetadata(h, info)) {
                            require(WorldSaveBatch.lists() == null && WorldSaveBatch.registry(h, info) == null);
                            throw new java.io.IOException("nested");
                        } catch (java.io.IOException expected) { }
                        try (WorldSaveBatch shutdown = new WorldSaveBatch(false)) {
                            require(WorldSaveBatch.lists() == null && WorldSaveBatch.enterMetadata(h, info) == null);
                        }
                        try (WorldSaveBatch auto = new WorldSaveBatch(true)) {
                            require(WorldSaveBatch.lists() != null && WorldSaveBatch.lists() != group.unloadLists());
                        }
                        RegistryBatch sibling = WorldSaveBatch.forUnloadGroup();
                        try (WorldSaveBatch.UnloadScope other = new WorldSaveBatch.UnloadScope(sibling, h, info)) {
                            require(WorldSaveBatch.lists() == null);
                            try (WorldSaveBatch.MetadataScope inner = WorldSaveBatch.enterMetadata(h, info)) {
                                require(WorldSaveBatch.lists() == sibling.unloadLists());
                            }
                        }
                    }
                    require(WorldSaveBatch.registry(h, info) == group);
                    require(WorldSaveBatch.lists() == (enabled ? group.unloadLists() : null));
                }
                try (WorldSaveBatch.MetadataScope second = WorldSaveBatch.enterMetadata(h, info)) {
                    require(WorldSaveBatch.lists() == null && WorldSaveBatch.registry(h, info) == null);
                }
            }
        }
        require(WorldSaveBatch.lists() == null);
        System.out.println("PASS: metadata callback identity, nesting, worker exclusion and one-use lists=" + enabled);
    }

    private static void unloadScope() throws Exception {
        RegistryBatch group = WorldSaveBatch.forUnloadGroup();
        boolean enabled = Boolean.getBoolean("nut.packUnloadItemData") && Boolean.getBoolean("nut.packItemData");
        require((group != null) == enabled);
        if (!enabled) return;
        Object handler = new Object();
        Object info = new Object();
        require(WorldSaveBatch.registry(handler, info) == null);
        try (WorldSaveBatch.UnloadScope outer = new WorldSaveBatch.UnloadScope(group, handler, info)) {
            require(WorldSaveBatch.registry(handler, new Object()) == null);
            require(WorldSaveBatch.registry(new Object(), info) == null);
            require(WorldSaveBatch.registry() == null);
            java.util.concurrent.FutureTask<RegistryBatch> other =
                    new java.util.concurrent.FutureTask<>(() -> WorldSaveBatch.registry(handler, info));
            new Thread(other).start();
            require(other.get() == null);
            try (WorldSaveBatch shutdown = new WorldSaveBatch(false)) {
                require(WorldSaveBatch.registry(handler, info) == null);
            }
            try (WorldSaveBatch auto = new WorldSaveBatch(true)) {
                require(WorldSaveBatch.registry(handler, info) == WorldSaveBatch.registry());
                require(WorldSaveBatch.registry(handler, info) != group);
            }
            RegistryBatch nested = WorldSaveBatch.forUnloadGroup();
            try (WorldSaveBatch.UnloadScope next = new WorldSaveBatch.UnloadScope(nested, handler, info)) {
                require(WorldSaveBatch.registry(handler, info) == nested && nested != group);
                throw new java.io.IOException("test");
            } catch (java.io.IOException expected) { }
            require(WorldSaveBatch.registry(handler, info) == group);
            require(WorldSaveBatch.registry(handler, info) == null);
        }
        try (WorldSaveBatch.UnloadScope cancelled = new WorldSaveBatch.UnloadScope(group, handler, info)) {
            // Unload listener vetoes the request before FML writes anything.
        }
        require(WorldSaveBatch.registry(handler, info) == null);
        System.out.println("PASS: one-use, owner-checked unload registry, nested, veto and exceptional cleanup");
    }
}
