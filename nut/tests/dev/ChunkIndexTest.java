import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import thermos.wrapper.ChunkBlockHashMap;
import thermos.wrapper.VanillaChunkHashMap;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHash;

public final class ChunkIndexTest {
    private static volatile Object keep;

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    private static void replace(boolean compact) {
        ChunkBlockHashMap index = new ChunkBlockHashMap();
        Chunk a = new EmptyChunk(null, -16, -1), b = new EmptyChunk(null, -16, -1);
        index.put(a);
        index.put(a);
        index.put(b);
        int size = index.size();
        if (index.get(-16, -1) != b) throw new AssertionError("replacement not visible");
        index.remove(b);
        boolean stale = index.get(-16, -1) != null;
        if (size != 1 || index.size() != 0 || stale || index.raw().isEmpty() != compact)
            throw new AssertionError("duplicate or replacement survived unload");
        index.put(a);
        index.put(b);
        index.remove(a);
        if (index.size() != 1 || index.get(-16, -1) != b) throw new AssertionError("stale removal");
        index.remove(b);
        if (index.size() != 0 || index.get(-16, -1) != null) throw new AssertionError("cache invalidation");
        // A caller can retain a bucket after inspecting raw(). Keep those
        // bucket identities stable even across empty / refill transitions.
        Chunk[][] bucket = index.raw().values().iterator().next();
        index.put(a);
        if (bucket[0][1] != a) throw new AssertionError("exposed bucket");
    }

    private static void churn(boolean compact) {
        ChunkBlockHashMap index = new ChunkBlockHashMap();
        Map<Long, Chunk> reference = new HashMap<>();
        Random rng = new Random(710);
        Chunk[] pool = new Chunk[2048];
        for (int i = 0; i < pool.length; i++) {
            int x = (i % 32) - 16, z = (i / 32 % 32) - 16;
            pool[i] = new EmptyChunk(null, x, z);
        }
        for (int j = 0; j < 200000; j++) {
            Chunk c = pool[rng.nextInt(pool.length)];
            int x = c.xPosition, z = c.zPosition;
            long k = key(x, z);
            if (rng.nextBoolean()) {
                reference.put(k, c);
                index.put(c);
            } else {
                if (reference.get(k) == c) reference.remove(k);
                index.remove(c);
            }
            if (reference.size() != index.size() || reference.get(k) != index.get(x, z)
                    || (reference.get(k) != null) != index.containsRange(x, z, x, z))
                throw new AssertionError("chunk mismatch at " + j);
        }
        for (Chunk c : reference.values()) index.remove(c);
        if (index.size() != 0 || index.raw().isEmpty() != compact) throw new AssertionError("bucket retention policy");
        for (Chunk[][] bucket : index.raw().values())
            for (Chunk[] row : bucket) for (Chunk chunk : row)
                if (chunk != null) throw new AssertionError("retained unloaded chunk");
    }

    private static void wrapper(boolean compact) {
        java.util.Set<Long> visited = new java.util.HashSet<>();
        ChunkBlockHashMap index = new ChunkBlockHashMap();
        VanillaChunkHashMap wrapped = new VanillaChunkHashMap(index);
        for (int x : new int[]{Integer.MIN_VALUE, -1875000, -17, -16, -1, 0, 15, 16, 1874999, Integer.MAX_VALUE}) {
            int z = ~x;
            visited.add(key(x >> 4, z >> 4));
            long key = LongHash.toLong(x, z);
            Chunk first = new EmptyChunk(null, x, z), latest = new EmptyChunk(null, x, z);
            wrapped.add(key, first);
            wrapped.add(key, latest);
            if (wrapped.size() != 1 || wrapped.getValueByKey(key) != latest || index.get(x, z) != latest)
                throw new AssertionError("wrapper divergence " + x);
            if (wrapped.remove(key) != latest || index.get(x, z) != null || wrapped.size() != 0
                    || wrapped.getValueByKey(key) != null || wrapped.remove(key) != null)
                throw new AssertionError("retire " + x);
        }
        if (index.raw().size() != (compact ? 0 : visited.size())) throw new AssertionError("wrapper capacity policy");
        for (Chunk[][] bucket : index.raw().values())
            for (Chunk[] row : bucket) for (Chunk c : row)
                if (c != null) throw new AssertionError("wrapper retained a chunk");
    }

    private static void memory() {
        com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        Chunk c = new EmptyChunk(null, 0, 0);
        ArrayList<ChunkBlockHashMap> maps = new ArrayList<>();
        long start = memory.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 261; i++) {
            ChunkBlockHashMap map = new ChunkBlockHashMap();
            map.put(c);
            maps.add(map);
        }
        System.out.println("261 one-chunk worlds, index bytes allocated=" + (memory.getThreadAllocatedBytes(tid) - start));
        keep = maps;
        ChunkBlockHashMap travel = new ChunkBlockHashMap();
        for (int i = -1500; i < 1500; i++) {
            Chunk temp = new EmptyChunk(null, i * 16, -i * 16);
            travel.put(temp);
            travel.remove(temp);
        }
        System.out.println("3000 empty regions retained buckets=" + travel.raw().size());
    }

    private static Object slots(ChunkBlockHashMap index) throws Exception {
        java.lang.reflect.Field field = ChunkBlockHashMap.class.getDeclaredField("slots");
        field.setAccessible(true);
        return field.get(index);
    }

    private static void slotChecks() throws Exception {
        ChunkBlockHashMap index = new ChunkBlockHashMap();
        if (slots(index) == null) throw new AssertionError("did not enable slots");
        Chunk a = new EmptyChunk(null, -1, 0), b = new EmptyChunk(null, 3, 0);
        Chunk c = new EmptyChunk(null, -1, 0);
        index.put(a);
        index.put(b);
        for (int i = 0; i < 128; i++) {
            if (index.get(-1, 0) != a || index.get(3, 0) != b || index.get(7, 0) != null)
                throw new AssertionError("collision or missing bucket");
        }
        index.get(-1, 0);
        index.put(c);
        index.remove(a);
        if (index.get(-1, 0) != c || index.size() != 2) throw new AssertionError("stale removal");
        index.remove(c);
        index.remove(b);
        if (index.get(-1, 0) != null || index.get(3, 0) != null || index.size() != 0)
            throw new AssertionError("removed slot");
        index.put(a);
        index.get(-1, 0);
        Thread read = new Thread(() -> { if (index.get(-1, 0) != a) error = true; });
        read.start();
        read.join();
        if (error || slots(index) == null) throw new AssertionError("foreign read");
        Thread write = new Thread(() -> { index.remove(a); index.put(c); });
        write.start();
        write.join();
        if (slots(index) != null || index.get(-1, 0) != c) throw new AssertionError("foreign mutation");
        ChunkBlockHashMap exposed = new ChunkBlockHashMap();
        exposed.put(b);
        exposed.get(3, 0);
        exposed.raw();
        exposed.put(c);
        if (slots(exposed) != null || exposed.get(3, 0) != b || exposed.get(-1, 0) != c)
            throw new AssertionError("exposed map reactivated slots");
        System.out.println("PASS: direct chunk slots, signed collision, stale removal, foreign mutation and raw exposure");
    }

    private static Object window(ChunkBlockHashMap index) throws Exception {
        java.lang.reflect.Field field = ChunkBlockHashMap.class.getDeclaredField("window");
        field.setAccessible(true);
        return field.get(index);
    }

    private static void windowChecks() throws Exception {
        ChunkBlockHashMap index = new ChunkBlockHashMap();
        Chunk[] live = new Chunk[256];
        Chunk[] pool = new Chunk[512];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new EmptyChunk(null, i % 16 - 7, (i / 16) % 16 - 13);
            if (i < live.length) index.put(live[i] = pool[i]);
        }
        Random random = new Random(15666);
        int size = live.length;
        for (int i = 0; i < 100000; i++) {
            int p = random.nextInt(pool.length);
            int s = p % live.length;
            Chunk c = pool[p];
            if (random.nextBoolean()) {
                index.put(c);
                if (live[s] == null) size++;
                live[s] = c;
            } else {
                index.remove(c);
                if (live[s] == c) {
                    live[s] = null;
                    size--;
                }
            }
            int x = c.xPosition, z = c.zPosition;
            if (index.size() != size || index.get(x, z) != live[s]
                    || index.get(x + 16, z) != null || index.get(x, z - 16) != null
                    || (live[s] != null) != index.containsRange(x, z, x, z))
                throw new AssertionError("window mutation " + i);
        }
        if (window(index) == null) throw new AssertionError("signed square detached");
        Chunk a = pool[0], b = new EmptyChunk(null, a.xPosition + 16, a.zPosition);
        index.put(a);
        index.put(b);
        if (window(index) == null || index.get(a.xPosition, a.zPosition) != a
                || index.get(b.xPosition, b.zPosition) != b)
            throw new AssertionError("alias");
        index.remove(a);
        if (index.get(b.xPosition, b.zPosition) != b || window(index) == null)
            throw new AssertionError("unindexed survivor");
        // Exercise only aliases. Replacements and stale removes must keep
        // the hidden count exact after deleting either primary or secondary.
        ChunkBlockHashMap overlap = new ChunkBlockHashMap();
        Chunk[] all = new Chunk[48];
        Chunk[] values = new Chunk[24];
        for (int i = 0; i < all.length; ++i) {
            int p = i % values.length;
            all[i] = new EmptyChunk(null, (p - 12) * 16 - 3, 16 * (p % 5) - 1);
        }
        for (int i = 0; i < 20000; ++i) {
            Chunk c = all[random.nextInt(all.length)];
            int slot = (c.xPosition + 3) / 16 + 12;
            if (random.nextBoolean()) {
                overlap.put(c);
                values[slot] = c;
            } else {
                overlap.remove(c);
                if (values[slot] == c) values[slot] = null;
            }
            int n = 0;
            for (int j = 0; j < values.length; ++j) {
                if (values[j] != null) ++n;
                if (overlap.get(all[j].xPosition, all[j].zPosition) != values[j])
                    throw new AssertionError("alias mutation " + i);
            }
            if (overlap.size() != n || window(overlap) == null) throw new AssertionError("alias accounting");
        }
        ChunkBlockHashMap crowded = new ChunkBlockHashMap();
        for (int i = 0; i <= 64; i++) crowded.put(new EmptyChunk(null, i * 16, 0));
        if (window(crowded) == null) throw new AssertionError("early retirement");
        crowded.put(new EmptyChunk(null, 65 * 16, 0));
        if (window(crowded) != null) throw new AssertionError("missing retirement");
        for (int i = 0; i < 66; i++) {
            Chunk c = crowded.get(i * 16, 0);
            if (c == null || c.xPosition != i * 16) throw new AssertionError("lost alias");
            crowded.remove(c);
        }
        if (window(crowded) != null || crowded.size() != 0) throw new AssertionError("reactivated");
        ChunkBlockHashMap other = new ChunkBlockHashMap();
        other.put(a);
        Thread read = new Thread(() -> { if (other.get(a.xPosition, a.zPosition) != a) error = true; });
        read.start();
        read.join();
        if (error || window(other) == null) throw new AssertionError("foreign read");
        Thread write = new Thread(() -> { other.remove(a); other.put(pool[256]); });
        write.start();
        write.join();
        if (window(other) != null || other.get(a.xPosition, a.zPosition) != pool[256])
            throw new AssertionError("foreign mutation");
        ChunkBlockHashMap raw = new ChunkBlockHashMap();
        raw.put(a);
        raw.raw();
        raw.put(pool[256]);
        if (window(raw) != null || raw.get(a.xPosition, a.zPosition) != pool[256])
            throw new AssertionError("raw exposure");
        System.out.println("PASS: chunk window, 100000 mutations, signed aliases, foreign access and raw exposure");
    }

    private static volatile boolean error;

    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.getBoolean("nut.compactChunkIndex");
        boolean direct = Boolean.getBoolean("nut.chunkSlots");
        if ((slots(new ChunkBlockHashMap()) != null) != (enabled && direct))
            throw new AssertionError("unexpected chunk cache");
        if (enabled && direct) slotChecks();
        boolean projected = Boolean.getBoolean("nut.chunkWindow") && !(enabled && direct);
        if ((window(new ChunkBlockHashMap()) != null) != projected) throw new AssertionError("window mode");
        if (projected) windowChecks();
        replace(enabled);
        churn(enabled);
        wrapper(enabled);
        if (args.length > 0) memory();
        System.out.println("PASS: index compact=" + enabled + ", replacements, stale removal, exposure, signed coordinates and 200000 mutations");
    }
}
