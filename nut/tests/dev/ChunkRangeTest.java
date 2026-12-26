import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import thermos.wrapper.ChunkBlockHashMap;
import thermos.wrapper.VanillaChunkHashMap;

/** Compare against the pre-Nut collection path, including Thermos' signed indexing. */
public final class ChunkRangeTest {
    private static volatile int sink;

    private static boolean old(ChunkBlockHashMap map, int x0, int z0, int x1, int z1) {
        ArrayList<int[]> coords = new ArrayList<>();
        coords.ensureCapacity((x1 - x0 + 1) * (z1 - z0 + 1));
        for (int x = x0; x <= x1; ++x)
            for (int z = z0; z <= z1; ++z) coords.add(new int[]{x, z});
        return map.bulkCheck(coords);
    }

    private static void compare(ChunkBlockHashMap map, int x0, int z0, int x1, int z1) {
        boolean found = map.containsRange(x0, z0, x1, z1);
        if (old(map, x0, z0, x1, z1) != found)
            throw new AssertionError(Arrays.toString(new int[]{x0, z0, x1, z1}));
    }

    private static int run(ChunkBlockHashMap map, boolean fast) {
        int total = 0;
        for (int i = 0; i < 50000; ++i) {
            int x = i % 36 - 18;
            int z = (i / 36) % 36 - 18;
            int width = (i % 3) * 2;
            if (fast ? map.containsRange(x, z, x + width, z + width)
                    : old(map, x, z, x + width, z + width)) ++total;
        }
        return total;
    }

    private static void bench(ChunkBlockHashMap map) {
        com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long[][] times = new long[2][11];
        long[][] bytes = new long[2][11];
        for (int n = -6; n < 11; ++n) {
            int check = -1;
            for (int i = 0; i < 2; ++i) {
                int mode = (n & 1) ^ i;
                long before = memory.getThreadAllocatedBytes(id);
                long start = System.nanoTime();
                int count = run(map, mode == 1);
                long ns = System.nanoTime() - start;
                long allocated = memory.getThreadAllocatedBytes(id) - before;
                sink = count;
                if (i == 1 && count != check) throw new AssertionError("different results");
                check = count;
                if (n >= 0) {
                    times[mode][n] = ns;
                    bytes[mode][n] = allocated;
                }
            }
        }
        for (int i = 0; i < 2; ++i) {
            Arrays.sort(times[i]);
            Arrays.sort(bytes[i]);
            System.out.printf("50000 ranges direct=%b median=%.3f ms allocated=%d bytes%n",
                    i == 1, times[i][5] / 1e6, bytes[i][5]);
        }
    }

    public static void main(String[] args) {
        ChunkBlockHashMap map = new ChunkBlockHashMap();
        VanillaChunkHashMap normal = new VanillaChunkHashMap(map);
        VanillaChunkHashMap alternate = new VanillaChunkHashMap(map) {
            @Override public ChunkBlockHashMap rawThermos() {
                throw new AssertionError("speculative virtual getter");
            }
        };
        VanillaChunkHashMap delegate = new VanillaChunkHashMap(new ChunkBlockHashMap() {
            @Override public boolean containsRange(int a, int b, int c, int d) {
                throw new AssertionError("custom map");
            }
        });
        boolean direct = Boolean.parseBoolean(System.getProperty("nut.rangeChecks", "false"));
        if (VanillaChunkHashMap.nutDirectRange(normal) != direct
                || VanillaChunkHashMap.nutDirectRange(normal.thisIsNotMyRealFace()) != direct
                || VanillaChunkHashMap.nutDirectRange(alternate) || VanillaChunkHashMap.nutDirectRange(delegate)
                || VanillaChunkHashMap.nutDirectRange(null) || VanillaChunkHashMap.nutDirectRange(new VanillaChunkHashMap(null)))
            throw new AssertionError("range query dispatch");

        ArrayList<Chunk> chunks = new ArrayList<>();
        for (int x = -17; x <= 17; x++) {
            for (int z = -17; z <= 17; z++) {
                Chunk chunk = new EmptyChunk(null, x, z);
                chunks.add(chunk);
                map.put(chunk);
                compare(map, x - 1, z - 1, x, z);
            }
        }
        if (!map.containsRange(-17, -17, 17, 17) || map.containsRange(-18, -17, 17, 17))
            throw new AssertionError("bounds");
        if (args.length > 0) bench(map);
        Random r = new Random(710);
        for (int i = 0; i < 50000; ++i) {
            if ((i & 63) == 0) {
                Chunk chunk = chunks.get(r.nextInt(chunks.size()));
                if (map.get(chunk.xPosition, chunk.zPosition) == null) map.put(chunk);
                else map.remove(chunk);
            }
            int x = r.nextInt(40) - 20, z = r.nextInt(40) - 20;
            compare(map, x, z, x + r.nextInt(12) - 1, z + r.nextInt(12) - 1);
        }
        for (int x : new int[]{-134217728, -1875000, 1874999, 134217727}) {
            for (int z : new int[]{-134217728, -1875000, 1874999, 134217727}) {
                map.put(new EmptyChunk(null, x, z));
                compare(map, x, z, x, z);
                compare(map, x, z, x + 1, z + 1);
            }
        }
        System.out.println("PASS: range queries, empty bounds, negative buckets, reload and world edges");
    }
}
