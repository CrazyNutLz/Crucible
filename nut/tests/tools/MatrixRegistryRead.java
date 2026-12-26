package cpw.mods.fml.common.registry;

import com.sun.management.ThreadMXBean;
import io.github.crucible.nut.ParallelGzip;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NutItemData;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * Offline only. Supply one synthetic root containing only ItemData on stdin.
 * Use real registry containers, synthetic object identities and the exact saved
 * slot distribution. Does not try to recreate a running, transformed registry.
 */
public final class MatrixRegistryRead {
    private static final ThreadMXBean MEMORY = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long TID = Thread.currentThread().getId();
    private static volatile Object live;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("ItemData replay failed");
    }

    static final class Table {
        final FMLControlledNamespacedRegistry<Object> registry;
        final String[] names;
        final int[] ids;

        Table(char prefix, TreeMap<Integer, String> entries) throws Exception {
            registry = new FMLControlledNamespacedRegistry<>(null, 65535, 0, Object.class, prefix);
            names = new String[entries.size()];
            ids = new int[names.length];
            Method add = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
                    "addObjectRaw", int.class, String.class, Object.class);
            add.setAccessible(true);
            int i = 0;
            for (Map.Entry<Integer, String> e : entries.entrySet()) {
                Object o = new Object();
                add.invoke(registry, e.getKey(), e.getValue(), o);
                names[i] = registry.getNameForObject(o);
                ids[i++] = registry.getId(o);
            }
        }

        // Same per-entry predicates as RegistryBatch.Order.matches.
        boolean reference() {
            int i = 0;
            for (Object entry : registry.typeSafeIterable()) {
                if (i == names.length || ids[i] != registry.getId(entry)
                        || !names[i].equals(registry.getNameForObject(entry))) return false;
                ++i;
            }
            return i == names.length;
        }

        boolean direct() {
            int r = registry.nutMatchOrder(names, ids, names.length);
            check(r >= 0);
            return r == 1;
        }

        void mutations() {
            for (int i : new int[]{0, names.length / 2, names.length - 1}) {
                check(reference() && direct());
                ids[i] ^= 1;
                check(!reference() && !direct());
                ids[i] ^= 1;
                String v = names[i];
                names[i] = v + "!";
                check(!reference() && !direct());
                names[i] = v;
            }
        }
    }

    private final Table blocks;
    private final Table items;
    private final NBTTagList original;
    private final NutItemData.Image image;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(1024 * 1024);

    private NBTTagList build() {
        Map<String, Integer> ids = new HashMap<>();
        blocks.registry.serializeInto(ids);
        items.registry.serializeInto(ids);
        NBTTagList list = new NBTTagList();
        for (Map.Entry<String, Integer> e : ids.entrySet()) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setString("K", e.getKey());
            tag.setInteger("V", e.getValue());
            list.appendTag(tag);
        }
        return list;
    }

    private void encode(NBTTagList list, boolean gzip) throws Exception {
        buffer.reset();
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("ItemData", list);
        if (gzip) ParallelGzip.writeFile(buffer, out -> CompressedStreamTools.write(root, out));
        else CompressedStreamTools.write(root, new DataOutputStream(buffer));
        check(buffer.size() > 0);
    }

    private void same(NBTTagList list, boolean gzip, byte[] expected) throws Exception {
        encode(list, gzip);
        byte[] got = buffer.toByteArray();
        if (gzip) {
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(got)))) {
                got = new byte[expected.length];
                in.readFully(got);
                check(in.read() == -1);
            }
        }
        check(Arrays.equals(expected, got));
    }

    private MatrixRegistryRead(byte[] wire) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(wire));
        original = CompressedStreamTools.read(in).getTagList("ItemData", 10);
        check(in.read() == -1 && original.tagCount() == 15666);
        TreeMap<Integer, String> a = new TreeMap<>(), b = new TreeMap<>();
        for (int i = 0; i < original.tagCount(); i++) {
            NBTTagCompound tag = original.getCompoundTagAt(i);
            String k = tag.getString("K");
            char prefix = k.charAt(0);
            int id = tag.getInteger("V");
            check((prefix == 1 || prefix == 2) && id >= 0 && id <= 65535);
            check((prefix == 1 ? a : b).put(id, k.substring(1)) == null);
        }
        check(a.size() == 4281 && b.size() == 11385 && a.lastKey() == 11426 && b.lastKey() == 11458);
        blocks = new Table((char) 1, a);
        items = new Table((char) 2, b);
        blocks.mutations();
        items.mutations();
        image = new NutItemData.Image(original);
        same(build(), false, wire);
        same(original, false, wire);
        same(image.newList(), false, wire);
        same(original, true, wire);
        NBTTagList edited = image.newList();
        edited.getCompoundTagAt(0).setInteger("V", -1);
        for (int i = 0; i < 32; i++) same(image.newList(), true, wire);
        check(edited.getCompoundTagAt(0).getInteger("V") == -1);
        System.out.printf("PASS replay blocks=%d items=%d wire=%d packed=%d%n",
                a.size(), b.size(), wire.length, buffer.size());
    }

    private void step(int k) throws Exception {
        switch (k) {
            case 0: check(blocks.reference() && items.reference()); break;
            case 1: check(blocks.direct() && items.direct()); break;
            case 2: live = build(); break;
            case 3: encode(original, false); break;
            case 4: encode(image.newList(), false); break;
            case 5: encode(original, true); break;
            case 6: encode(image.newList(), true); break;
            default: throw new AssertionError();
        }
    }

    private void bench() throws Exception {
        check(MEMORY.isThreadAllocatedMemorySupported() && MEMORY.isThreadAllocatedMemoryEnabled());
        String[] labels = {"iterator", "direct", "rebuild", "plain", "plainImage", "gzip", "gzipImage"};
        int[] count = {32, 32, 3, 5, 16, 2, 32};
        int passes = 13;
        long[][] nanos = new long[count.length][passes], allocation = new long[count.length][passes];
        for (int j = -9; j < passes; ++j) {
            for (int i = 0; i < count.length; ++i) {
                int k = Math.floorMod(j + i * ((j & 1) == 0 ? 1 : -1), count.length);
                long initial = MEMORY.getThreadAllocatedBytes(TID);
                long start = System.nanoTime();
                for (int r = 0; r < count[k]; r++) step(k);
                long elapsed = System.nanoTime() - start;
                long bytes = MEMORY.getThreadAllocatedBytes(TID) - initial;
                if (j >= 0) {
                    nanos[k][j] = elapsed / count[k];
                    allocation[k][j] = bytes / count[k];
                }
            }
        }
        for (int k = 0; k < count.length; k++) {
            Arrays.sort(nanos[k]);
            Arrays.sort(allocation[k]);
            System.out.printf(Locale.ROOT, "%s medianNs=%d minNs=%d maxNs=%d callerBytes=%d%n",
                    labels[k], nanos[k][passes / 2], nanos[k][0], nanos[k][passes - 1], allocation[k][passes / 2]);
        }
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 0 && Integer.getInteger("nut.gzipWorkers", 0) == 2);
        byte[] input = new byte[691348];
        DataInputStream source = new DataInputStream(System.in);
        source.readFully(input);
        check(source.read() == -1);
        MatrixRegistryRead test = new MatrixRegistryRead(input);
        test.bench();
        test.same(test.image.newList(), true, input);
        String stats = ParallelGzip.stats();
        check(stats.contains("gzipSharedJobsTotal=1 ") && stats.contains("gzipSharedWritesTotal=737 "));
        System.out.println(stats);
    }
}
