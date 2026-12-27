import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;
import io.github.crucible.nut.ActiveChunkMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Microbench only. Compile independent versions with the same class name, using
 * the previous loop in place of the new one when comparing to an older core.
 * No second iterator at this call site. Check matching sums per seed and mode.
 */
public final class ChunkWalk {
    private static volatile long sink;

    private static long loop(TLongShortHashMap[] worlds, int[] counts, int reps, boolean move) {
        long sum = 1L;
        for (int t = 0; t < reps; t++) {
            for (int d = 0; d < worlds.length; d++) {
                TLongShortHashMap m = worlds[d];
                m.clear();
                for (int j = 0; j < counts[d]; j++)
                    m.put(((long) (d - 99) << 16) ^ (j * 98731 + (move ? t * 17 : 0)), (short) (t + j));
                TLongShortIterator it = m.iterator();
                while (ActiveChunkMap.advanceIfPresent(it)) {
                    long key = it.key();
                    sum = sum * 31L + key + it.value();
                    if ((key & 31) == 1) it.remove();
                }
            }
        }
        sink = sum;
        return sum;
    }

    private static void test(int mode, boolean move) {
        TLongShortHashMap[] worlds = new TLongShortHashMap[256];
        int[] counts = new int[worlds.length];
        int load = 0;
        for (int i = 0; i < worlds.length; i++) {
            worlds[i] = ActiveChunkMap.create(3250);
            worlds[i].setAutoCompactionFactor(0f);
            counts[i] = mode < 0 ? (i < 4 ? 623 : i < 24 ? 74 : i < 170 ? 9 : 0) : mode;
            load += counts[i];
        }
        int reps = Math.max(1, Math.min(120, 120000 / Math.max(1, load)));
        long check = loop(worlds, counts, reps, move);
        for (int turn = -32; turn < 35; ++turn) {
            long t = System.nanoTime();
            long x = loop(worlds, counts, reps, move);
            long nanos = System.nanoTime() - t;
            if (x != check) throw new AssertionError("different order");
            if (turn >= 0) System.out.println("RESULT " + mode + " " + turn + " " + x + " " + nanos / 1e6 / reps);
        }
    }

    public static void main(String[] args) {
        int seed = Integer.parseInt(args[0]);
        List<Integer> modes = Arrays.asList(0, 1, 9, 25, 81, 301, 302, 650, -1);
        Collections.shuffle(modes, new Random(seed));
        for (int mode : modes) test(mode, seed % 2 == 0);
        System.out.println("PASS seed=" + seed);
    }
}
