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

    static void resetExternal(TLongShortHashMap a, TLongShortHashMap b) throws Exception {
        // Re-read a smaller table into a logically empty object with a high tombstone.
        TLongShortHashMap fixture = map(false, 1);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes)) {
            fixture.writeExternal(out);
        }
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
    }

    private static void enterDenseMode(TLongShortHashMap a, TLongShortHashMap b) {
        for (int round = 0; round < 4; round++) {
            int size = a.capacity() / 16 + 2;
            for (int i = 0; i < size; i++) {
                long key = (i - 150) * 0x10001L;
                same(a.put(key, (short) i), b.put(key, (short) i));
            }
            compare(a, b, true);
            a.clear();
            b.clear();
            compare(a, b, false);
        }
    }

    private static boolean trackingEmpty(TLongShortHashMap map) throws Exception {
        Class<?> type = ActiveChunkMap.class;
        java.lang.reflect.Field bits = ActiveChunkMap.class.getDeclaredField("touched");
        bits.setAccessible(true);
        java.util.BitSet tracked = (java.util.BitSet) bits.get(map);
        if (!Boolean.getBoolean("nut.chunkWords")) return tracked.isEmpty();
        java.lang.reflect.Field words = type.getDeclaredField("cells");
        words.setAccessible(true);
        long[] cells = (long[]) words.get(map);
        long[] summary = new long[2];
        if (map.capacity() > 8192) {
            if (cells != null) throw new AssertionError("large table index");
        } else {
            if (cells == null || !tracked.isEmpty()) throw new AssertionError("incorrect word mode");
            same((map.capacity() + 63) >>> 6, cells.length);
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] != 0) summary[i >>> 6] |= 1L << (i & 63);
            }
        }
        for (int i = 0; i < 2; i++) {
            java.lang.reflect.Field mask = type.getDeclaredField(i == 0 ? "low" : "high");
            mask.setAccessible(true);
            same(summary[i], mask.getLong(map));
        }
        return tracked.isEmpty() && (summary[0] | summary[1]) == 0;
    }

    // The original Trove cursor only checks size. A re-entrant caller may
    // clear and rebuild a table of the same size while retaining a cursor.
    // Four dense clears switch off the side index until the next sparse clear.
    static void retainedSparseCursor() {
        for (boolean consume : new boolean[]{false, true}) {
            TLongShortHashMap a = map(false, 3250), b = map(true, 3250);
            for (long key : new long[]{0, 63, 65, 4095, 4159, 4160}) {
                same(a.put(key, (short) 1), b.put(key, (short) 1));
            }
            TLongShortIterator x = a.iterator(), y = b.iterator();
            if (consume) {
                x.advance();
                y.advance();
                same(x.key(), y.key());
            }
            a.clear();
            b.clear();
            enterDenseMode(a, b);
            for (long key : new long[]{0, 64, 128, 256, 4096, 4161}) {
                same(a.put(key, (short) 2), b.put(key, (short) 2));
            }
            for (int i = 0; x.hasNext(); ++i) {
                if (!y.hasNext()) throw new AssertionError("lost entry after same-size dense transition");
                x.advance();
                if (!ActiveChunkMap.advanceIfPresent(y)) throw new AssertionError("lost step");
                same(x.key(), y.key());
                same(x.value(), y.value());
                if ((i & 1) == 0) {
                    x.remove();
                    y.remove();
                }
            }
            if (y.hasNext()) throw new AssertionError("stale cursor");
            compare(a, b, false);
        }
        System.out.println("PASS: reentrant dense transition under a retained sparse cursor");
    }

    static void densityTransitions() throws Exception {
        for (int caseId = 0; caseId < 5; caseId++) {
            TLongShortHashMap a = map(false, 3250), b = map(true, 3250);
            enterDenseMode(a, b);
            if (caseId == 4) {
                // A new table, even if still logically empty, needs a fresh policy.
                resetExternal(a, b);
                if (trackingEmpty(b)) throw new AssertionError("tracking not reset on readExternal");
                continue;
            }
            for (int i = 1; i <= 9; i++) same(a.put(i * 177L, (short) i), b.put(i * 177L, (short) i));
            if (!trackingEmpty(b)) throw new AssertionError("still recording after consecutive dense clears");
            if (caseId == 1) {
                a.ensureCapacity(12000);
                b.ensureCapacity(12000);
            } else if (caseId == 2) {
                a.compact();
                b.compact();
            } else if (caseId == 3) {
                RuntimeException fault = new RuntimeException("planned callback failure");
                for (TLongShortHashMap m : new TLongShortHashMap[]{a, b}) {
                    try {
                        m.forEachEntry((key, value) -> { throw fault; });
                        throw new AssertionError("missing callback");
                    } catch (RuntimeException e) {
                        if (e != fault) throw e;
                    }
                }
            }
            compare(a, b, true);
            compare(a, b, false);
            a.clear();
            b.clear();
            compare(a, b, false);
            // compact may itself produce a dense table. One empty clear restores tracking.
            if (caseId == 2) { a.clear(); b.clear(); }
            same(a.put(19L, (short) 1), b.put(19L, (short) 1));
            if (trackingEmpty(b)) throw new AssertionError("tracking not restored");
            compare(a, b, false);
        }
        // Sweep both sides of the real 1/16 cutoff. Long runs and short bursts
        // have different transitions, including dense slots that became tombstones.
        TLongShortHashMap a = map(false, 3250), b = map(true, 3250);
        Random rng = new Random(88143);
        for (int t = 0; t < 1024; t++) {
            int limit = a.capacity() / 16;
            int n = (t % 16 < 7) ? limit + 40 : rng.nextInt(2 * limit);
            for (int i = 0; i < n; i++) {
                long key = rng.nextLong();
                same(a.adjustOrPutValue(key, (short) 1, (short) i), b.adjustOrPutValue(key, (short) 1, (short) i));
                if (i % 9 == 0) same(a.remove(key), b.remove(key));
            }
            compare(a, b, true);
            compare(a, b, false);
            a.clear();
            b.clear();
            compare(a, b, false);
        }
        System.out.println("PASS: 1024 mixed-density rounds, first sparse iteration, growth, compact, callback failure and readExternal");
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

    // Hammer collisions and obsolete hints. An open-addressing slot can be
    // reused after a tombstone or be out of range altogether after compact().
    private static void liveMembership() {
        TLongShortHashMap ref = map(false, 3250), test = map(true, 3250);
        java.util.Random r = new java.util.Random(1521);
        for (int i = 1; i <= 100000; i++) {
            long id = (r.nextInt(128) - 64L) * 16;
            if (i % 5000 == 0) { ref.clear(); test.clear(); }
            else if (i % 1703 == 0) { ref.compact(); test.compact(); }
            else if ((i & 3) == 0) { ref.remove(id); test.remove(id); }
            else if ((i & 3) == 1) { ref.keySet().remove(id); test.keySet().remove(id); }
            else { ref.put(id, (short) i); test.put(id, (short) i); }
            for (long q : new long[]{id, id - 16, 0, -1, Long.MIN_VALUE, Long.MAX_VALUE}) {
                if (ref.containsKey(q) != test.containsKey(q)) throw new AssertionError("stale slot " + q);
            }
            if (i % 400 == 0) compare(ref, test, false);
        }
    }

    public static void main(String[] args) throws Exception {
        liveMembership();
        verify();
        resetExternal(map(false, 3250), map(true, 3250));
        System.out.println("PASS: smaller external Trove table drops previous tombstones");
        retainedSparseCursor();
        densityTransitions();
        if (args.length > 0) benchmark();
    }
}
