import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;
import io.github.crucible.nut.ActiveChunkMap;

import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.Random;

public final class ChunkMapTest {
    private static volatile long sink;

    static TLongShortHashMap map(boolean sparse, int capacity) {
        TLongShortHashMap m = sparse ? new ActiveChunkMap(capacity)
                : new TLongShortHashMap(capacity, 0.7f, Long.MIN_VALUE, Short.MIN_VALUE);
        m.setAutoCompactionFactor(0);
        return m;
    }

    static void same(long x, long y) {
        if (x != y) throw new AssertionError(x + " != " + y);
    }

    static void compare(TLongShortHashMap a, TLongShortHashMap b, boolean mutate) {
        same(a.capacity(), b.capacity());
        same(a.size(), b.size());
        TLongShortIterator expected = a.iterator(), actual = b.iterator();
        int n = 0;
        while (expected.hasNext()) {
            if (!actual.hasNext() || !actual.hasNext()) throw new AssertionError("short iteration");
            expected.advance();
            actual.advance();
            same(expected.key(), actual.key());
            same(expected.value(), actual.value());
            same(expected.value(), b.get(expected.key()));
            if (mutate && n % 7 == 0) {
                expected.remove();
                actual.remove();
            } else if (mutate && n % 11 == 0) {
                same(expected.setValue((short) -2), actual.setValue((short) -2));
            }
            n++;
        }
        if (actual.hasNext() || !Arrays.equals(a._states, b._states)) throw new AssertionError("state");
    }

    static void resetExternal() throws Exception {
        // Re-read a smaller table into a logically empty object with a high tombstone.
        TLongShortHashMap fixture = map(false, 1);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes)) {
            fixture.writeExternal(out);
        }
        TLongShortHashMap a = map(false, 3250), b = map(true, 3250);
        for (TLongShortHashMap m : new TLongShortHashMap[]{a, b}) {
            m.put(1737L, (short) 1);
            m.remove(1737L);
            try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(
                    new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
                m.readExternal(in);
            }
            m.clear();
            m.put(-1737L, (short) 9);
        }
        compare(a, b, false);
        System.out.println("PASS: smaller external Trove table drops previous tombstones");
    }

    static void verify() {
        Random r = new Random(88142);
        for (int initial : new int[]{1, 200, 3250}) {
            TLongShortHashMap a = map(false, initial), b = map(true, initial);
            for (int tick = 0; tick < 600; tick++) {
                a.clear();
                b.clear();
                compare(a, b, false);
                int size = tick % 23 == 0 ? 5000 : r.nextInt(300);
                for (int i = 0; i < size; i++) {
                    // Opposite signs, equal hash codes, no-entry key and many repeats.
                    long k = i == 0 ? Long.MIN_VALUE : (i % 3 == 0 ? r.nextLong() : (i % 78) * 0x100000001L);
                    short v = i % 13 == 0 ? Short.MIN_VALUE : (short) r.nextInt();
                    switch (r.nextInt(5)) {
                        case 0: same(a.remove(k), b.remove(k)); break;
                        case 1: same(a.putIfAbsent(k, v), b.putIfAbsent(k, v)); break;
                        case 2: same(a.adjustOrPutValue(k, (short) 1, v), b.adjustOrPutValue(k, (short) 1, v)); break;
                        default: same(a.put(k, v), b.put(k, v));
                    }
                }
                if (tick % 37 == 0) { a.compact(); b.compact(); }
                if (tick % 5 == 0) { a.ensureCapacity(3250); b.ensureCapacity(3250); }
                compare(a, b, true);
                compare(a, b, false);
            }
        }
        TLongShortHashMap m = map(true, 3250);
        TLongShortIterator it = m.iterator();
        m.put(-10, (short) 1);
        try {
            it.hasNext();
            throw new AssertionError("structural change not detected");
        } catch (ConcurrentModificationException expected) { }
        boolean enabled = Boolean.parseBoolean(System.getProperty("nut.sparseChunks", "false"));
        if (enabled != (ActiveChunkMap.create(100) instanceof ActiveChunkMap)) throw new AssertionError("switch");
        System.out.println("PASS: Trove order, values, removal, tombstones, collisions, growth, compaction, switch");
    }

    static long round(TLongShortHashMap[] worlds, int[] counts, int repeats) {
        long result = 0;
        for (int tick = 0; tick < repeats; tick++) {
            for (int d = 0; d < worlds.length; d++) {
                TLongShortHashMap m = worlds[d];
                m.clear();
                for (int i = 0; i < counts[d]; i++) {
                    long key = ((long) (d - 131) << 16) ^ (i + tick);
                    m.put(key, (short) i);
                }
                for (TLongShortIterator it = m.iterator(); it.hasNext();) {
                    it.advance();
                    result = 31 * result + it.key() + it.value();
                    if ((it.key() & 31) == 1) it.remove();
                }
            }
        }
        sink = result;
        return result;
    }

    static void benchmark() {
        final int samples = 9, repeats = 80;
        TLongShortHashMap[][] sets = new TLongShortHashMap[2][261];
        int[] counts = new int[261];
        for (int d = 0; d < counts.length; d++) {
            counts[d] = d < 5 ? 500 : d < 50 ? 64 : d % 6;
            for (int i = 0; i < 2; i++) sets[i][d] = map(i == 1, 3250);
        }
        long[][] elapsed = new long[2][samples];
        for (int run = -3; run < samples; run++) {
            long first = 0;
            for (int j = 0; j < 2; j++) {
                int i = j ^ (run & 1);
                long start = System.nanoTime();
                long check = round(sets[i], counts, repeats);
                long dt = System.nanoTime() - start;
                if (j == 0) first = check;
                else same(first, check);
                if (run >= 0) elapsed[i][run] = dt / repeats;
            }
        }
        for (int i = 0; i < 2; i++) {
            Arrays.sort(elapsed[i]);
            System.out.println((i == 0 ? "stock" : "sparse") + " ns/261 tables " + Arrays.toString(elapsed[i]));
        }
    }

    public static void main(String[] args) throws Exception {
        verify();
        resetExternal();
        if (args.length > 0) benchmark();
    }
}
