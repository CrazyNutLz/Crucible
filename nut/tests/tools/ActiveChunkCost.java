import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;

import java.util.Arrays;
import java.util.Locale;

/**
 * Offline end-to-end table cost. Unlike TickTrial, A is a real stock Trove map
 * with no write barrier for tracking slots. This does not simulate world tick time.
 * Compile together with ChunkMapTest.java, then run without any lab properties.
 */
public final class ActiveChunkCost {
    private static final int WORLDS = Integer.getInteger("nut.lab.tables", 86);
    private static final int TICKS = 32;
    private static final int SAMPLES = 12;
    private static volatile long sink;

    // Same layout as World.chunkToKey, including high bits of signed coordinates.
    private static long key(int x, int z) {
        return ((x & 0xffff0000L) << 16) | (x & 0xffffL)
                | ((z & 0xffff0000L) << 32) | ((z & 0xffffL) << 16);
    }

    private static long work(TLongShortHashMap[] maps, long[][] keys, int count, int moving) {
        long digest = 0;
        for (int tick = 0; tick < TICKS; tick++) {
            for (int d = 0; d < WORLDS; d++) {
                TLongShortHashMap m = maps[d];
                m.clear();
                long[] k = keys[d];
                int n;
                switch (count) {
                    case -1: n = d < 32 ? 9 : 0; break;
                    case -2: n = (tick & 1) == 0 ? 9 : 650; break;
                    case -3: n = (tick & 8) == 0 ? 9 : 650; break;
                    case -4: n = m.capacity() / 16 + (tick & 1); break;
                    case -5: n = (tick & 2) == 0 ? 9 : 650; break;
                    default: n = count;
                }
                for (int i = 0; i < n; i++) m.put(k[i], (short) 0);
                for (int i = 0; i < moving; i++) {
                    long h = k[n + tick + i];
                    if (!m.contains(h)) m.put(h, (short) -1);
                }
                if (m.size() != n + moving) throw new AssertionError("missing or duplicated key");
                for (TLongShortIterator it = m.iterator(); it.hasNext();) {
                    it.advance();
                    digest = 31 * digest + it.key() + it.value();
                    if ((it.key() & 63) == 7) it.remove();
                }
            }
        }
        return sink = digest;
    }

    private static double middle(double[] values) {
        Arrays.sort(values);
        return (values[SAMPLES / 2 - 1] + values[SAMPLES / 2]) / 2;
    }

    public static void main(String[] args) {
        if (System.getProperty("nut.lab.trial") != null) throw new AssertionError("do not use trial flags");
        if (WORLDS < 32 || WORLDS > 256) throw new IllegalArgumentException("nut.lab.tables must be 32..256");
        TLongShortHashMap[][] maps = new TLongShortHashMap[2][WORLDS];
        long[][] keys = new long[WORLDS][2048];
        for (int d = 0; d < WORLDS; d++) {
            for (int i = 0; i < 2; i++) maps[i][d] = ChunkMapTest.map(i != 0, 650 * 5);
            for (int i = 0; i < keys[d].length; i++)
                keys[d][i] = key((d - 43) * 6173 + (i % 37) - 18, (19 - d) * 2113 + (i / 37) - 27);
        }
        int limit = maps[0][0].capacity() / 16;
        if (limit <= 1 || limit + 1 >= keys[0].length) throw new AssertionError("unexpected table capacity");
        System.out.println(WORLDS + " tables, capacity=" + maps[0][0].capacity() + ", median ms per pass, mixed = 32x9 + "
                + (WORLDS - 32) + "x0");
        for (int[] scenario : new int[][]{{-1, 0}, {0, 0}, {9, 0}, {9, 100}, {limit, 0}, {limit + 1, 0},
                {0, 650}, {1600, 0}, {-2, 0}, {-3, 0}, {-4, 0}, {-5, 0}}) {
            double[][] times = new double[2][SAMPLES];
            int wins = 0;
            for (int sample = -8; sample < SAMPLES; sample++) {
                long expected = 0;
                for (int j = 0; j < 2; j++) {
                    int i = j ^ (sample & 1);
                    long start = System.nanoTime();
                    long hash = work(maps[i], keys, scenario[0], scenario[1]);
                    double elapsed = (System.nanoTime() - start) / (TICKS * 1e6);
                    if (j == 0) expected = hash;
                    else if (expected != hash) throw new AssertionError("different iteration");
                    if (sample >= 0) times[i][sample] = elapsed;
                }
                if (sample >= 0 && times[1][sample] < times[0][sample]) wins++;
            }
            double a = middle(times[0]), b = middle(times[1]);
            String[] names = {"", "mixed", "alternate", "eightTicks", "atLimit", "twoTicks"};
            System.out.printf(Locale.ROOT, "fixed=%s moving=%d stock=%.5f sparse=%.5f delta=%+.5f wins=%d/%d%n",
                    scenario[0] < 0 ? names[-scenario[0]] : String.valueOf(scenario[0]), scenario[1], a, b, b - a, wins, SAMPLES);
        }
    }
}
