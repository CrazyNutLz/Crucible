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
        exposed = true;
        if (WINDOW) {
            // A retained bucket can be edited even after the owner window
            // retires. Do not consult or keep the legacy read hints either.
            window = null;
            last1 = last2 = last3 = last4 = null;
        }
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

    // A write-through projection for small, spatially local worlds. Low bits
    // select a cell, full coordinates decide membership. An alias must never
    // allow a negative answer unless the initial projection is complete.
    // Never keep a negative answer after external exposure or foreign mutation.
    private static final boolean WINDOW = !SLOTS && Boolean.getBoolean("nut.chunkWindow");
    private static final boolean DIRECT = WINDOW && Boolean.getBoolean("nut.directPresence");
    // Optional second occupant for small, separated groups of loaded
    // chunks. No allocation for a world that has never seen a conflict.
    private static final boolean ALIASES = DIRECT && Boolean.getBoolean("nut.chunkAliases");
    private static final boolean PRESENCE = ALIASES && Boolean.getBoolean("nut.aliasPresence");

    private static final class Aliases {
        final Chunk[] second = new Chunk[256];
        int indexed;

        void changed(int i, Chunk previous, Chunk next) {
            if (second[i] != previous) return;
            second[i] = next;
            if (previous == null) indexed++;
            if (next == null) indexed--;
        }
    }

    private static final class Window {
        final Thread owner = Thread.currentThread();
        Chunk[] chunks = new Chunk[256];
        long[] keys = DIRECT ? blank() : null;

        // ((long)x << 32) ^ z is one-to-one, including negative z. Key 0
        // belongs only in cell 0, key 1 only in cell 16. Use each as an
        // impossible value outside its own cell. No reserved coordinate.
        private static long[] blank() {
            long[] cells = new long[256];
            cells[0] = 1L;
            return cells;
        }
        Aliases aliases;
        int unindexed; // only for 256 cells: live entries without a corresponding cell
    }
    private volatile Window window = WINDOW ? new Window() : null;

    private static int cell(int x, int z) { return (x & 15) | ((z & 15) << 4); }

    // Retire before a foreign writer changes the backing table. The owner
    // can update a local view but must never put a retired view back.
    private Window forWrite() {
        Window local = window;
        if (local == null || local.owner == Thread.currentThread()) return local;
        window = null;
        return null;
    }

    private void changed(Window local, int x, int z, Chunk previous, Chunk next) {
        if (local.chunks.length != 256) {
            // A larger hint array starts empty. Only exact positive hits
            // are used from here on, even if the world shrinks again.
            if (size > 4096) {
                window = null;
                return;
            }
            if (size > 1024 && local.chunks.length == 1024) local.chunks = new Chunk[4096];
            int j = wideCell(x, z, local.chunks.length);
            if (next != null || local.chunks[j] == previous) local.chunks[j] = next;
            return;
        }
        int i = cell(x, z);
        if (local.chunks[i] == previous) {
            // A vacant slot accepted its first key, or its occupant changed.
            local.chunks[i] = next;
            if (DIRECT) local.keys[i] = next != null ? ((long) x << 32) ^ z : (i == 0 ? 1L : 0L);
        } else if (previous == null) {
            // Keep the occupant until there are too many unindexed keys.
            if (++local.unindexed > 64) {
                local.chunks = new Chunk[1024];
                local.chunks[wideCell(x, z, 1024)] = next;
                // The new view is a hint only. Never look at keys from the
                // retired 16x16 view, even if the world later shrinks.
                if (PRESENCE) local.keys = null;
                local.aliases = null;
            } else if (ALIASES) {
                if (local.aliases == null) local.aliases = new Aliases();
                local.aliases.changed(i, null, next);
            }
        } else {
            if (ALIASES && local.aliases != null) local.aliases.changed(i, previous, next);
            // Removing an unindexed key. Replacing it keeps the count intact.
            if (next == null && --local.unindexed < 0) window = null;
        }
    }

    // The primary keys remain exact even when another cell collides.
    // A *negative* answer must account for every secondary and third key.
    // Preserve virtual get(), per-query diagnostics and all other fallbacks.
    public final boolean nutHasLoaded(int x, int z) {
        if (DIRECT && !TickProfile.QUERIES && getClass() == ChunkBlockHashMap.class) {
            Window local = window;
            if (local != null && local.owner == Thread.currentThread()) {
                if (PRESENCE) {
                    long[] keys = local.keys;
                    if (keys != null) {
                        int k = cell(x, z);
                        if (keys[k] == (((long) x << 32) ^ z)) return true;
                        if (local.unindexed == 0) return false;
                        return hasSecondary(local, k, x, z);
                    }
                } else if (local.unindexed == 0) {
                    return local.keys[cell(x, z)] == (((long) x << 32) ^ z);
                }
            }
        }
        return get(x, z) != null;
    }

    private boolean hasSecondary(Window local, int k, int x, int z) {
        Aliases extra = local.aliases;
        if (extra != null) {
            Chunk c = extra.second[k];
            if (c != null && c.xPosition == x && c.zPosition == z) return true;
            if (extra.indexed == local.unindexed) return false;
        }
        return fromTable(x, z, null) != null;
    }

    public Chunk get(int x, int z) {
        if (WINDOW) {
            Window local = window;
            if (local != null && local.owner == Thread.currentThread()) {
                if (local.chunks.length != 256) return readWide(local.chunks, x, z);
                Chunk c = local.chunks[cell(x, z)];
                if (c != null && c.xPosition == x && c.zPosition == z) {
                    if (TickProfile.QUERIES) TickProfile.query(TileQueries.LOCAL, x, z);
                    return c;
                }
                // Diagnostics distinguish a missing bucket from an empty cell.
                if (!TickProfile.QUERIES && local.unindexed == 0) return null;
                if (ALIASES && !TickProfile.QUERIES && local.aliases != null) {
                    Aliases extra = local.aliases;
                    Chunk other = extra.second[cell(x, z)];
                    if (other != null && other.xPosition == x && other.zPosition == z) return other;
                    // No third occupant anywhere, including after a replacement
                    // or removal. Otherwise the backing table is authoritative.
                    if (extra.indexed == local.unindexed) return null;
                }
                return fromTable(x, z, null);
            }
            if (exposed) return fromTable(x, z, null);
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

    private static int wideCell(int x, int z, int length) {
        return length == 1024 ? (x & 31) | ((z & 31) << 5) : (x & 63) | ((z & 63) << 6);
    }

    // A player view can exceed 16 chunks on a side. This is a positive-only
    // hint: conflict and cold misses always go to the authoritative table.
    private Chunk readWide(Chunk[] hints, int x, int z) {
        int i = wideCell(x, z, hints.length);
        Chunk c = hints[i];
        if (c != null && c.xPosition == x && c.zPosition == z) {
            if (TickProfile.QUERIES) TickProfile.query(TileQueries.LOCAL, x, z);
            return c;
        }
        Chunk actual = fromTable(x, z, null);
        if (actual != null) hints[i] = actual;
        return actual;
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

        if (ref != null && !(WINDOW && exposed)) {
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

        Window local = WINDOW ? forWrite() : null;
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
        if (local != null) changed(local, chunk.xPosition, chunk.zPosition, previous, chunk);
        if (!(WINDOW && exposed)) {
            last4 = last3;
            last3 = last2;
            last2 = last1;
            last1 = chunk;
        }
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
        Window local = WINDOW ? forWrite() : null;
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
        if (local != null) changed(local, chunk.xPosition, chunk.zPosition, chunk, null);
        size--;
        forget(chunk);
        if (COMPACT && !exposed && empty(temp_chunk_bunch)) map.remove(key);
    }
}
