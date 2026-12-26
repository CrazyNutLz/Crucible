import gnu.trove.iterator.TLongIterator;
import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;
import io.github.crucible.nut.ActiveChunkMap;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Random;

/** Include unoccupied Trove slots. The public key array is observable even on an empty map. */
public final class SparseStorageTest {
    private static final TLongShortHashMap a = ChunkMapTest.map(false, 3250);
    private static final TLongShortHashMap b = ChunkMapTest.map(true, 3250);
    private static Field storage, free;
    private static int phases;

    private static byte[] save(TLongShortHashMap map) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            map.writeExternal(out);
        }
        return bytes.toByteArray();
    }

    private static void read(byte[] bytes, TLongShortHashMap map) throws Exception {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            map.readExternal(in);
        }
    }

    private static void same(boolean yes, String reason) {
        if (!yes) throw new AssertionError(reason + " at checkpoint " + phases);
    }

    private static boolean exposed() throws Exception {
        return Arrays.equals(a._set, b._set) && Arrays.equals((short[]) storage.get(a), (short[]) storage.get(b));
    }

    private static void verify() throws Exception {
        ++phases;
        ChunkMapTest.compare(a, b, false);
        same(free.getInt(a) == free.getInt(b) && a.getNoEntryKey() == b.getNoEntryKey()
                && a.getNoEntryValue() == b.getNoEntryValue(), "bookkeeping");
        same(exposed(), "backing arrays, including free slots");
        same(Arrays.equals(a.keys(), b.keys()) && Arrays.equals(a.values(), b.values()), "array views");
        if (phases % 37 == 1) same(Arrays.equals(save(a), save(b)), "external payload");
    }

    private static void mutate(TLongShortHashMap map, int round) {
        if (round % 7 == 0) {
            TLongIterator keys = map.keySet().iterator();
            while (keys.hasNext()) if ((keys.next() & 7L) == 0) keys.remove();
        } else if (round % 5 == 0) {
            map.retainEntries((key, value) -> (value & 3) != 0);
        } else {
            TLongShortIterator it = map.iterator();
            while (it.hasNext()) {
                it.advance();
                if ((it.key() & 3L) == 2L) it.remove();
                else it.setValue((short) (it.value() + 5));
            }
        }
        if (round % 11 == 0) map.ensureCapacity(7000);
        if (round % 31 == 0) map.compact();
    }

    private static void populate(int count, Random rand) {
        for (int i = 0; i < count; ++i) {
            long k = i == 0 ? Long.MIN_VALUE : i == 1 ? 0 : i == 2 ? 2 : rand.nextLong();
            short val = i % 8 == 0 ? Short.MIN_VALUE : (short) rand.nextInt();
            same(a.put(k, val) == b.put(k, val), "put");
        }
    }

    public static void main(String[] args) throws Exception {
        storage = TLongShortHashMap.class.getDeclaredField("_values");
        free = gnu.trove.impl.hash.THash.class.getDeclaredField("_free");
        storage.setAccessible(true);
        free.setAccessible(true);
        same(b instanceof ActiveChunkMap, "unexpected test type");
        verify();
        a.clear();
        b.clear();
        if (args.length == 1 && args[0].equals("before")) {
            ChunkMapTest.compare(a, b, false);
            same(!exposed() && a._set[7] == Long.MIN_VALUE && b._set[7] == 0L, "negative control");
            System.out.println("PASS: baseline has identical occupancy but different untouched slots");
            return;
        }
        verify();
        // In this Trove build a value view can select a sentinel slot by
        // key/value alone. Compare the backing state again AFTER the clear.
        a.put(1234L, Short.MIN_VALUE);
        b.put(1234L, Short.MIN_VALUE);
        same(a.valueCollection().remove(Short.MIN_VALUE) == b.valueCollection().remove(Short.MIN_VALUE),
                "sentinel removal");
        same(Arrays.equals(a._states, b._states) && exposed(), "after value view");
        a.clear();
        b.clear();
        verify();
        Random random = new Random(140127L);
        for (int r = 0; r < 768; ++r) {
            if (r % 64 == 0) {
                // Exercise readExternal with arbitrary, non-zero no-entry sentinels.
                TLongShortHashMap source = new TLongShortHashMap(11, 0.7f, -33L-r, (short) (-72-r));
                source.setAutoCompactionFactor(0);
                for (int v = 0; v < r % 17; ++v) source.put(8L * v, (short) v);
                byte[] encoded = save(source);
                read(encoded, a);
                read(encoded, b);
                verify();
                a.clear();
                b.clear();
                verify();
            }
            populate((r % 32 < 6) ? 800 : r % 21, random);
            verify();
            mutate(a, r);
            mutate(b, r);
            verify();
            if (r % 4 == 0) {
                a.keySet().clear();
                b.keySet().clear();
            } else if (r % 4 == 1) {
                a.valueCollection().clear();
                b.valueCollection().clear();
            } else {
                a.clear();
                b.clear();
            }
            verify();
        }
        System.out.println("PASS: " + phases + " Trove storage, order, view and replacement checkpoints");
    }
}
