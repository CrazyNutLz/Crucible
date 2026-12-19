package io.github.crucible.nut;

import cpw.mods.fml.common.ModContainer;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class SaveListsTest {
    private static void require(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    private static byte[] encode(NBTTagList values) throws Exception {
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("List", values);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CompressedStreamTools.write(root, new DataOutputStream(output));
        return output.toByteArray();
    }

    private static void strings() throws Exception {
        List<String> values = new ArrayList<>(Arrays.asList("Aa", "fluid.水\000", "X", "X"));
        SaveLists.Rows rows = new SaveLists.Rows(false);
        require(rows.encode(Collections.emptyList()).tagCount() == 0);
        NBTTagList first = rows.encode(values);
        byte[] expected = encode(first);
        first.removeTag(0);
        NBTTagList a = rows.encode(values), b = rows.encode(values);
        require(a.func_150303_d() == 8 && a.tagCount() == 4 && Arrays.equals(expected, encode(a)));
        require("fluid.水\000".equals(a.getStringTagAt(1)));
        a.func_150304_a(2, new NBTTagString("change"));
        a.appendTag(new NBTTagString("more"));
        a.removeTag(0);
        require(a.getStringTagAt(1).equals("change") && a.getStringTagAt(3).equals("more"));
        require(Arrays.equals(expected, encode(b)));
        NBTTagList copy = (NBTTagList) b.copy();
        copy.removeTag(3);
        require(b.tagCount() == 4 && copy.tagCount() == 3 && !copy.equals(b));
        values.set(0, "BB"); // same String.hashCode
        NBTTagList changed = rows.encode(values);
        require(!Arrays.equals(expected, encode(changed)) && changed.getStringTagAt(0).equals("BB"));
        require(b.getStringTagAt(0).equals("Aa"));
        Collections.swap(values, 0, 3);
        require(rows.encode(values).getStringTagAt(3).equals("BB"));
        require(rows.encode(Collections.emptyList()).tagCount() == 0);
    }

    private static void mods() throws Exception {
        List<String> calls = new ArrayList<>();
        String[] data = {"GT", "1.0"};
        ModContainer mod = (ModContainer) Proxy.newProxyInstance(SaveListsTest.class.getClassLoader(),
                new Class<?>[]{ModContainer.class}, (self, method, ignored) -> {
                    calls.add(method.getName());
                    return data[method.getName().equals("getModId") ? 0 : 1];
                });
        SaveLists lists = new SaveLists();
        NBTTagList first = lists.mods(Collections.singletonList(mod));
        byte[] expected = encode(first);
        first.getCompoundTagAt(0).setString("ModVersion", "edited");
        NBTTagList b = lists.mods(Collections.singletonList(mod));
        require(Arrays.equals(expected, encode(b)) && b.getCompoundTagAt(0).getString("ModVersion").equals("1.0"));
        data[1] = "2.0";
        NBTTagList c = lists.mods(Collections.singletonList(mod));
        require(c.getCompoundTagAt(0).getString("ModVersion").equals("2.0"));
        require(calls.equals(Arrays.asList("getModId","getVersion","getModId","getVersion","getModId","getVersion")));
        require(lists.stats().contains("modListHits=1") && lists.stats().contains("listChanges=1"));
        data[0] = null;
        try {
            lists.mods(Collections.singletonList(mod));
            throw new AssertionError();
        } catch (IllegalArgumentException expectedError) {
            require(calls.size() == 7);
        }
    }

    private static void cursors() {
        List<String> expected = Arrays.asList("Aa", "BB", "water");
        SaveLists.Values full = new SaveLists.Values(expected, 3);
        SaveLists.Values nested = new SaveLists.Values(expected, 3);
        full.add(expected.get(0));
        nested.add("BB");
        nested.add("Aa");
        nested.add("water");
        require(nested.finish().equals(Arrays.asList("BB", "Aa", "water")));
        full.add("BB");
        full.add("water");
        require(full.finish() == expected);
        SaveLists.Values changed = new SaveLists.Values(expected, 3);
        String other = new String("water");
        changed.add("Aa");
        changed.add("BB");
        changed.add(other);
        require(changed.finish().equals(expected) && changed.finish().get(2) == other);
        SaveLists.Values shortList = new SaveLists.Values(expected, 3);
        shortList.add("Aa");
        require(shortList.finish().equals(Collections.singletonList("Aa")));
        SaveLists.Values more = new SaveLists.Values(expected, 3);
        for (String value : expected) more.add(value);
        more.add("extra");
        require(more.finish().equals(Arrays.asList("Aa", "BB", "water", "extra")));
        try {
            more.add(null);
            throw new AssertionError("null accepted");
        } catch (IllegalArgumentException correct) { }
    }

    private static void fluidViewOrder() {
        com.google.common.collect.HashBiMap<Integer, Object> map = com.google.common.collect.HashBiMap.create();
        java.util.Random random = new java.util.Random(23);
        for (int step = 0; step < 2000; step++) {
            int id = random.nextInt(512);
            if ((step & 3) == 0) map.remove(id);
            else map.put(id, new Object());
            java.util.Iterator<Object> values = map.values().iterator();
            for (java.util.Map.Entry<Integer, Object> e : map.entrySet()) require(e.getValue() == values.next());
            require(!values.hasNext());
        }
    }

    public static void main(String[] args) throws Exception {
        cursors();
        fluidViewOrder();
        strings();
        mods();
        require(WorldSaveBatch.lists() == null);
        try (WorldSaveBatch outer = new WorldSaveBatch(true)) {
            SaveLists lists = WorldSaveBatch.lists();
            require(lists != null);
            try (WorldSaveBatch inner = new WorldSaveBatch(false)) {
                require(WorldSaveBatch.lists() == null);
            }
            require(WorldSaveBatch.lists() == lists);
        }
        require(WorldSaveBatch.lists() == null);
        System.out.println("PASS: mod versions, fluid names, nested saves, copy and edit isolation, nulls and collisions");
    }
}
