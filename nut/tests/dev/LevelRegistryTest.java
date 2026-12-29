package net.minecraft.nbt;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;

/** Standalone synthetic levels only. Never needs a game directory. */
public final class LevelRegistryTest {
    private static void check(boolean b) {
        if (!b) throw new AssertionError();
    }

    private static NBTTagCompound root(int n, int edit, boolean extra, String parent) {
        NBTTagCompound result = new NBTTagCompound(), fml = new NBTTagCompound();
        NBTTagList entries = new NBTTagList();
        for (int i = 0; i < n; i++) {
            NBTTagCompound item = new NBTTagCompound();
            item.setString("K", "d:ore/Copper_" + i + "\u0000\u03b1\u4ef6");
            item.setInteger("V", i == edit ? -1024 : i);
            if (extra && i == n - 1) item.setString("other", "unknown");
            entries.appendTag(item);
        }
        fml.setTag("ItemData", entries);
        fml.setString("mod", "keep");
        result.setTag(parent, fml);
        result.setLong("after", -10000000023L);
        return result;
    }
    private static byte[] bytes(NBTTagCompound value) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        CompressedStreamTools.write(value, new DataOutputStream(buffer));
        return buffer.toByteArray();
    }
    private static void store(Path p, byte[] raw) throws Exception {
        try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(p))) {
            out.write(raw);
        }
    }
    private static NBTTagCompound read(Path p) throws Exception {
        return NutLevelInput.readLevel(p.toFile());
    }
    private static NBTTagList items(NBTTagCompound nbt) {
        return nbt.getCompoundTag("FML").getTagList("ItemData", 10);
    }

    private static void compare(Path p, NBTTagCompound source, boolean hit) throws Exception {
        byte[] raw = bytes(source);
        store(p, raw);
        long before = NutLevelInput.hits();
        NBTTagCompound result = read(p);
        check(NutLevelInput.hits() - before == (hit && Boolean.getBoolean("nut.readRegistry") ? 1 : 0));
        check(Arrays.equals(raw, bytes(result)) && source.equals(result));
    }

    private static void invalid(Path p, byte[] raw) throws Exception {
        store(p, raw);
        String baseline = null;
        for (int i = 0; i < 2; ++i) {
            boolean failed = false;
            try {
                if (i == 0) CompressedStreamTools.readCompressed(new FileInputStream(p.toFile()));
                else read(p);
            } catch (IOException | RuntimeException expected) {
                String type = expected.getClass().getName();
                if (i == 0) baseline = type;
                else check(type.equals(baseline));
                failed = true;
            }
            check(failed);
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile(Paths.get("."), "synthetic-level", ".dat");
        try {
            int count = 3072;
            NBTTagCompound original = root(count, -1, false, "FML");
            byte[] large = bytes(original);
            // A foreign shape or an incomplete outer root cannot seed the reader.
            compare(file, root(count, -1, true, "FML"), false);
            compare(file, root(30, -1, false, "FML"), false);
            invalid(file, Arrays.copyOf(large, large.length - 1));
            compare(file, original, false);
            compare(file, original, true);
            NBTTagCompound outside = root(count, -1, false, "Mod");
            outside.setTag("nested", original);
            compare(file, outside, false);
            for (int id : new int[]{0, 1, 512, 1311, count - 1}) {
                compare(file, root(count, id, false, "FML"), false);
            }
            compare(file, root(count + 1, -1, false, "FML"), false);
            compare(file, root(count - 1, -1, false, "FML"), false);
            compare(file, root(count, -1, true, "FML"), false);
            NBTTagCompound changed = root(count, -1, false, "FML");
            changed.setLong("after", Long.MAX_VALUE);
            changed.getCompoundTag("FML").setString("mod", "different");
            compare(file, changed, true);
            for (int end : new int[]{0, 1, 27, 8192, large.length - 32, large.length - 1})
                invalid(file, Arrays.copyOf(large, end));
            store(file, large);
            NBTTagCompound left = read(file), right = read(file);
            NBTTagList edited = items(left);
            NutLevelInput.beforeLoadCallbacks(left);
            java.lang.reflect.Field listField = NBTTagList.class.getDeclaredField("tagList");
            listField.setAccessible(true);
            check(listField.get(edited).getClass() == ArrayList.class);
            check((listField.get(items(right)) instanceof NutItemData) == Boolean.getBoolean("nut.readRegistry"));
            NutLevelInput.beforeLoadCallbacks(new NBTTagCompound());
            edited.getCompoundTagAt(0).setInteger("V", -7);
            edited.removeTag(1);
            edited.appendTag(new NBTTagCompound());
            check(items(right).getCompoundTagAt(0).getInteger("V") == 0);
            check(!Arrays.equals(bytes(left), large) && Arrays.equals(bytes(right), large));
            check(Arrays.equals(bytes(read(file)), large));
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Future<Boolean>> jobs = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    final int slot = i;
                    jobs.add(pool.submit(() -> {
                        NBTTagCompound value = read(file);
                        items(value).getCompoundTagAt(slot).setInteger("V", -1);
                        return items(read(file)).getCompoundTagAt(slot).getInteger("V") == slot;
                    }));
                }
                for (Future<Boolean> f : jobs) check(f.get());
            } finally {
                pool.shutdownNow();
                check(pool.awaitTermination(10, TimeUnit.SECONDS));
            }
            System.out.println("PASS complete level images, fallback, trailing data, truncation, independent edits and reads, hits=" + NutLevelInput.hits());
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
