package thermos.wrapper;

import com.koloboke.collect.map.LongObjMap;
import com.koloboke.collect.map.hash.HashLongObjMaps;
import net.minecraft.world.chunk.Chunk;
import io.github.crucible.nut.TickProfile;
import io.github.crucible.nut.TickTrial;
import io.github.crucible.nut.TileQueries;

import java.util.Collection;

public class ChunkBlockHashMap {
    public static final boolean RANGE_CHECKS = Boolean.parseBoolean(System.getProperty("nut.rangeChecks", "false"));

    private static final boolean COMPACT = Boolean.getBoolean("nut.compactChunkIndex");
    private final LongObjMap<Chunk[][]> map = HashLongObjMaps.newMutableMap(COMPACT ? 8 : 1000);
    private boolean exposed;
    private int size = 0;

	/*public static long chunk_hash(int x, int z)
	{
		//return ((x & 0xFFFF) << 16) | (z & 0xFFFF);
//		long key = LongHash.toLong(x, z);
//		return LongHash.toLong((int) (key & 0xFFFFFFFFL), (int) (key >>> 32));
		return (((long)x)<<32L)^z;
	}*/

	/*private static int chunk_array(int index)
	{
		index = index % 16;
		return (index + (index >> 31)) ^ (index >> 31);
	}
	*/
	/*private Chunk[][] chunk_array_get(int x, int z)
	{
		Chunk[][] bunch = this.map.get(chunk_hash(x >> 4, z >> 4));
		return bunch;
	}*/
	
	/*private Chunk[][] chunk_array_remove(int x, int z)
	{
		Chunk[][] bunch = this.map.remove(chunk_hash(x >> 4, z >> 4));
		return bunch;
	}*/
    private Chunk last1, last2, last3, last4;

    public LongObjMap<Chunk[][]> raw() {
        // A caller can retain a bucket. After exposing it do not replace the
        // array merely because its last occupied slot was removed.
        if (SLOTS) slots = null;
        if (WINDOW) window = null;
        exposed = true;
        return this.map;
    }

    public int size() {
        return this.size;
    }

    /**
     * The same X-major walk as World.checkChunksExist, but with no list of
     * coordinate pairs. Thermos uses abs(remainder), not floorMod, inside
     * negative buckets. Do not warm the four-entry get() cache or load chunks.
     * Bounds here come from block coordinates already shifted by four.
     */
    public boolean containsRange(int minX, int minZ, int maxX, int maxZ) {
        if (minX > maxX || minZ > maxZ) return true;
        long previous = 0;
        Chunk[][] bucket = null;
        for (int x = minX; ; x++) {
            long column = ((long) (x >> 4)) << 32;
            int row = Math.abs(x % 16);
            for (int z = minZ; ; z++) {
                long key = column ^ (z >> 4);
                if (bucket == null || key != previous) {
                    bucket = map.get(key);
                    if (bucket == null) return false;
                    previous = key;
                }
                if (bucket[row][Math.abs(z % 16)] == null) return false;
                if (z == maxZ) break;
            }
            if (x == maxX) return true;
        }
    }

    public boolean bulkCheck(Collection<int[]> coords) {
        // FYI: this class repeats a lot of code for a reason. Rather than stupidly jump around methods,
        // this kind of low level, highly-optimized code requires us to avoid raising the stack size and do in-method
        // optimal operations
        Chunk[][] last = null; // FYI: local field does not hide a class field
        int x = -1, z = -1;
        for (int[] set : coords) {
            if (last != null) {
                if (set[0] >> 4 == x >> 4 && set[1] >> 4 == z >> 4) {
                    x = set[0];
                    z = set[1];
                    x %= 16;
                    z %= 16;
                    if (last[(x + (x >> 31)) ^ (x >> 31)][(z + (z >> 31)) ^ (z >> 31)] == null) {
                        return false;
                    }
                    x = set[0];
                    z = set[1];
                } else {
                    x = set[0];
                    z = set[1];
                    last = this.map.get((((long) (x >> 4)) << 32L) ^ (z >> 4));
                    if (last == null) {
                        return false;
                    }
                    x %= 16;
                    z %= 16;
                    if (last[(x + (x >> 31)) ^ (x >> 31)][(z + (z >> 31)) ^ (z >> 31)] == null) {
                        return false;
                    }
                    x = set[0];
                    z = set[1];

                }
            } else {
                x = set[0];
                z = set[1];
                last = this.map.get((((long) (x >> 4)) << 32L) ^ (z >> 4));

                if (last == null) {
                    return false;
                }
                x %= 16;
                z %= 16;
                if (last[(x + (x >> 31)) ^ (x >> 31)][(z + (z >> 31)) ^ (z >> 31)] == null) {
                    return false;
                }
                x = set[0];
                z = set[1];
            }
        }

        return true;
    }

    /** A 4x4 direct-mapped hint for spatially clustered calls. Never a source of
     * membership: a collision or miss reads the ordinary bucket. Only its
     * creating thread uses a hint array, detached permanently on raw exposure
     * or a foreign mutation. No coordinate or chunk object is allocated here. */
    private static final boolean FIXED = COMPACT && Boolean.getBoolean("nut.chunkSlots");
    private static final boolean SLOTS = COMPACT && (FIXED || TickTrial.testing("chunkSlots"));
    private static final class Slots {
        final Thread owner = Thread.currentThread();
        final Chunk[] chunks = new Chunk[16];
    }
    private volatile Slots slots = SLOTS ? new Slots() : null;

    private static int slot(int x, int z) {
        return (x & 3) | ((z & 3) << 2);
    }

    private void invalidate(int x, int z) {
        Slots local = slots;
        if (local == null) return;
        if (Thread.currentThread() != local.owner) slots = null;
        else local.chunks[slot(x, z)] = null;
    }

    // A complete, write-through projection for small, spatially local worlds.
    // Low bits select a cell, full coordinates decide membership. There are no
    // evictions: the first alias permanently returns this map to ordinary reads.
    // Never keep a negative answer after external exposure or foreign mutation.
    private static final boolean WINDOW = !SLOTS && Boolean.getBoolean("nut.chunkWindow");
    private static final class Window {
        final Thread owner = Thread.currentThread();
        final Chunk[] chunks = new Chunk[256];
    }
    private volatile Window window = WINDOW ? new Window() : null;

    private static int cell(int x, int z) { return (x & 15) | ((z & 15) << 4); }

    private void changed(int x, int z, Chunk previous, Chunk next) {
        Window local = window;
        if (local == null) return;
        int i = cell(x, z);
        if (local.owner != Thread.currentThread() || local.chunks[i] != previous) window = null;
        else local.chunks[i] = next;
    }

    public Chunk get(int x, int z) {
        if (WINDOW) {
            Window local = window;
            if (local != null && local.owner == Thread.currentThread()) {
                Chunk c = local.chunks[cell(x, z)];
                if (c != null && c.xPosition == x && c.zPosition == z) {
                    if (TickProfile.QUERIES) TickProfile.query(TileQueries.LOCAL, x, z);
                    return c;
                }
                // Diagnostics distinguish a missing bucket from an empty cell.
                return TickProfile.QUERIES ? fromTable(x, z, null) : null;
            }
        }
        if (SLOTS && TickTrial.enabled("chunkSlots", FIXED)) {
            Slots local = slots;
            if (local != null && local.owner == Thread.currentThread()) {
                Chunk c = local.chunks[slot(x, z)];
                if (c != null && c.xPosition == x && c.zPosition == z) {
                    if (TickProfile.QUERIES) TickProfile.query(TileQueries.LOCAL, x, z);
                    return c;
                }
                return fromTable(x, z, local);
            }
        }
        return recent(x, z);
    }

    private Chunk recent(int x, int z) {
        if (last1 != null && last1.xPosition == x && last1.zPosition == z) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.FIRST, x, z);
            return last1;
        }
        if (last2 != null && last2.xPosition == x && last2.zPosition == z) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.RECENT, x, z);
            return last2;
        }
        if (last3 != null && last3.xPosition == x && last3.zPosition == z) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.RECENT, x, z);
            return last3;
        }
        if (last4 != null && last4.xPosition == x && last4.zPosition == z) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.RECENT, x, z);
            return last4;
        }

        return fromTable(x, z, null);
    }

    private Chunk fromTable(int x, int z, Slots local) {
        Chunk[][] bunch = this.map.get((((long) (x >> 4)) << 32L) ^ (z >> 4));
        if (bunch == null) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.ABSENT, x, z);
            return null;
        }

        int u = x % 16;
        int v = z % 16;
        Chunk ref = bunch[(u + (u >> 31)) ^ (u >> 31)][(v + (v >> 31)) ^ (v >> 31)];
        if (TickProfile.QUERIES) TickProfile.query(ref == null ? TileQueries.EMPTY : TileQueries.TABLE, x, z);

        if (ref != null) {
            if (local != null) {
                local.chunks[slot(x, z)] = ref;
                return ref;
            }
            last4 = last3;
            last3 = last2;
            last2 = last1;
            last1 = ref;
        }
        return ref;
    }

    public void put(Chunk chunk) {
        if (chunk == null)
            return;
        int x = chunk.xPosition, z = chunk.zPosition;

        if (SLOTS) invalidate(x, z);
        long chunkhash = (((long) (x >> 4)) << 32L) ^ (z >> 4);

        Chunk[][] temp_chunk_bunch = this.map.get(chunkhash);

        x %= 16;
        z %= 16;

        x = (x + (x >> 31)) ^ (x >> 31);
        z = (z + (z >> 31)) ^ (z >> 31);

        boolean fresh = temp_chunk_bunch == null;
        if (fresh) temp_chunk_bunch = new Chunk[16][16];
        Chunk previous = temp_chunk_bunch[x][z];
        if (previous == null) {
            size++;
        } else {
            if (previous == chunk) return;
            // Do not let a replaced chunk reappear via the four-entry cache.
            forget(previous);
        }
        temp_chunk_bunch[x][z] = chunk;
        if (fresh) this.map.put(chunkhash, temp_chunk_bunch);
        if (WINDOW) changed(chunk.xPosition, chunk.zPosition, previous, chunk);
        last4 = last3;
        last3 = last2;
        last2 = last1;
        last1 = chunk;
    }

    private void forget(Chunk chunk) {
        if (last1 == chunk) last1 = null;
        if (last2 == chunk) last2 = null;
        if (last3 == chunk) last3 = null;
        if (last4 == chunk) last4 = null;
    }

    private static boolean empty(Chunk[][] bucket) {
        for (Chunk[] row : bucket)
            for (Chunk chunk : row)
                if (chunk != null) return false;
        return true;
    }

    public void remove(Chunk chunk) {
        int x = chunk.xPosition, z = chunk.zPosition;
        if (SLOTS) invalidate(x, z);
        long key = ((long) (x >> 4) << 32) ^ (z >> 4);
        Chunk[][] temp_chunk_bunch = this.map.get(key);

        x %= 16;
        z %= 16;

        x = (x + (x >> 31)) ^ (x >> 31);
        z = (z + (z >> 31)) ^ (z >> 31);

        // Identity checks are required with either capacity policy. A late
        // removal for a replaced chunk must never detach its successor.
        if (temp_chunk_bunch == null || temp_chunk_bunch[x][z] != chunk) return;
        temp_chunk_bunch[x][z] = null;
        if (WINDOW) changed(chunk.xPosition, chunk.zPosition, chunk, null);
        size--;
        forget(chunk);
        if (COMPACT && !exposed && empty(temp_chunk_bunch)) map.remove(key);
    }
}
