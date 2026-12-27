package io.github.crucible.nut;

import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;

import java.util.BitSet;
import java.util.ConcurrentModificationException;
import java.util.NoSuchElementException;

/**
 * Same Trove table and descending slot order as World.activeChunkSet_CB. The order
 * matters: it determines which chunk consumes each random draw. Many dimensions
 * only have a handful of tickets in a table sized for thousands of chunks.
 */
public final class ActiveChunkMap extends TLongShortHashMap {
    private static final long serialVersionUID = 1L;
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("nut.sparseChunks", "false"));

    private static final boolean SINGLE_STEP = Boolean.getBoolean("nut.singleChunkStep");

    // An interleaved lab run tracks insertions in both arms. Only the iterator
    // and clear algorithm vary. Stock production still creates the exact Trove class.
    private static final boolean TRIAL = TickTrial.testing("sparseChunks");

    // Include tombstones: clear must restore FREE for those slots too.
    private final transient BitSet touched = new BitSet();

    // Up to 8192 slots, two summaries select the non-empty words. Keep the
    // BitSet path for larger tables. These bits include removed keys, so they
    // must never substitute for _states or indicate actual chunk membership.
    private static final boolean WORDS = Boolean.getBoolean("nut.chunkWords");
    private transient long[] cells;
    private transient long low, high;

    private void resetIndex(int capacity) {
        if (!WORDS) return;
        cells = capacity <= 8192 ? new long[(capacity + 63) >>> 6] : null;
        low = high = 0;
    }

    private void mark(int slot) {
        if (!WORDS || cells == null) {
            touched.set(slot);
            return;
        }
        int row = slot >>> 6;
        cells[row] |= 1L << (slot & 63);
        if (row < 64) low |= 1L << row;
        else high |= 1L << (row - 64);
    }

    // Strict predecessor, recomputed on each iterator call. A same-size
    // compact() between calls can shrink the backing table under the cursor.
    private int below(int limit) {
        if (!WORDS || cells == null) return touched.previousSetBit(limit - 1);
        if (limit <= 0) return -1;
        int last = Math.min(limit, _states.length) - 1;
        int row = last >>> 6;
        long word = cells[row] & (-1L >>> (63 - (last & 63)));
        if (word == 0L) {
            if (row < 64) {
                long earlier = low & ((1L << row) - 1);
                row = 63 - Long.numberOfLeadingZeros(earlier);
            } else {
                long earlier = high & ((1L << (row - 64)) - 1);
                row = earlier == 0 ? 63 - Long.numberOfLeadingZeros(low)
                        : 127 - Long.numberOfLeadingZeros(earlier);
            }
            if (row < 0) return -1;
            word = cells[row];
        }
        return (row << 6) + 63 - Long.numberOfLeadingZeros(word);
    }

    private void wipe(long selected, int offset) {
        for (; selected != 0; selected &= selected - 1) {
            int row = offset + Long.numberOfTrailingZeros(selected);
            for (long bits = cells[row]; bits != 0; bits &= bits - 1) {
                int i = (row << 6) + Long.numberOfTrailingZeros(bits);
                _set[i] = no_entry_key;
                _values[i] = no_entry_value;
                _states[i] = FREE;
            }
            cells[row] = 0;
        }
    }

    // Tracking always costs a write, even when a dense table will use Trove's
    // bulk methods. After several dense rebuilds skip tracking until a sparse
    // clear. An untracked rebuild must ALWAYS be scanned and cleared in full.
    private static final int DENSE_LIMIT = 4;
    private transient int denseRuns;

    // Trove allocates zeroed arrays, then fills *all* slots with its own
    // no-entry sentinels on clear. Match that first fill after any replacement,
    // including for the public _set array and slots never used by a live key.
    private transient boolean clearedBacking;

    // A hint, never a membership bitmap. Repeated TE checks for a loaded
    // chunk often take the same collision chain (including negative keys).
    // No new writes on reads and no change to the table or iteration order.
    private static final boolean HINTS = Boolean.getBoolean("nut.activeSlots");
    private final transient int[] slots = HINTS ? new int[256] : null;

    private static int cell(long key) {
        // World.chunkToKey interleaves the low halves of X and Z.
        return ((int) key & 15) | (((int) key >>> 12) & 240);
    }

    @Override
    public boolean containsKey(long key) {
        if (HINTS) {
            int i = slots[cell(key)];
            // Even a stale hint after clear, view removal, compact or
            // readExternal must prove the complete key against live storage.
            if (i < _states.length && _set[i] == key && _states[i] == FULL) return true;
        }
        return super.containsKey(key);
    }

    public static TLongShortHashMap create(int capacity) {
        return ENABLED || TRIAL ? new ActiveChunkMap(capacity)
                : new TLongShortHashMap(capacity, 0.7f, Long.MIN_VALUE, Short.MIN_VALUE);
    }

    public ActiveChunkMap() { // Externalizable
        this(10);
    }

    public ActiveChunkMap(int capacity) {
        super(capacity, 0.7f, Long.MIN_VALUE, Short.MIN_VALUE);
    }

    @Override
    protected int setUp(int capacity) {
        // readExternal can replace the table on a previously used instance.
        // Trove also calls this from its constructor before field initialization.
        denseRuns = 0;
        clearedBacking = false;
        if (touched != null) touched.clear();
        int n = super.setUp(capacity);
        resetIndex(n);
        return n;
    }

    @Override
    protected int insertKey(long key) {
        int slot = super.insertKey(key);
        if (slot >= 0 && denseRuns < DENSE_LIMIT) {
            if (HINTS) slots[cell(key)] = slot;
            mark(slot);
        }
        return slot;
    }

    @Override
    protected void removeAt(int slot) {
        // Trove's value view can visit a free sentinel slot without having
        // inserted a key there. Preserve its result and clear that tombstone too.
        if (_states[slot] == FREE) clearedBacking = false;
        super.removeAt(slot);
    }

    @Override
    protected void rehash(int capacity) {
        clearedBacking = false;
        touched.clear();
        resetIndex(capacity);
        super.rehash(capacity); // Trove 3.0.3 reinserts live keys through insertKey
    }

    private boolean dense() {
        return capacity() - _free > capacity() / 16;
    }

    private boolean bulk() {
        return denseRuns >= DENSE_LIMIT || (TRIAL && !TickTrial.enabled("sparseChunks", false)) || dense();
    }

    @Override
    public void clear() {
        // Keep both trial arms tracking the same writes. Only switch modes
        // after clearing the entire previous table, never while it is live.
        int next = !TRIAL && dense() ? Math.min(DENSE_LIMIT, denseRuns + 1) : 0;
        if (!clearedBacking || bulk()) {
            super.clear();
            if (WORDS && (low | high) != 0) java.util.Arrays.fill(cells, 0L);
            clearedBacking = true;
        } else {
            if (WORDS && cells != null) {
                wipe(low, 0);
                wipe(high, 64);
            } else {
                for (int i = touched.nextSetBit(0); i >= 0; i = touched.nextSetBit(i + 1)) {
                    _set[i] = no_entry_key;
                    _values[i] = no_entry_value;
                    _states[i] = FREE;
                }
            }
            _size = 0;
            _free = capacity();
        }
        touched.clear();
        if (WORDS) low = high = 0;
        denseRuns = next;
    }

    @Override
    public TLongShortIterator iterator() {
        return bulk() ? super.iterator() : new SparseIterator();
    }

    /**
     * Only for the adjacent hasNext/advance pair in the active chunk loop.
     * Never retain a slot across callbacks or public iterator calls. A mod can
     * replace entries without changing size. Keep both calls on other iterators.
     */
    public static boolean advanceIfPresent(TLongShortIterator it) {
        if (SINGLE_STEP && it instanceof SparseIterator) return ((SparseIterator) it).moveNext();
        if (!it.hasNext()) return false;
        it.advance();
        return true;
    }

    private final class SparseIterator implements TLongShortIterator {
        private int expected = _size;
        private int slot = capacity();

        private int nextSlot() {
            checkSize();
            int i = below(slot);
            while (i >= 0 && _states[i] != FULL) i = below(i);
            if (i < 0 && denseRuns >= DENSE_LIMIT) {
                // An older sparse cursor can outlive a same-size rebuild
                // that disabled tracking. Resume at its original boundary.
                for (int j = Math.min(slot, _states.length) - 1; j >= 0; --j)
                    if (_states[j] == FULL) return j;
            }
            return i;
        }

        private void checkSize() {
            if (expected != _size) throw new ConcurrentModificationException();
        }

        private boolean moveNext() {
            int next = nextSlot();
            if (next < 0) return false;
            checkSize(); // Also keep the size check from advance().
            slot = next;
            return true;
        }

        @Override public boolean hasNext() { return nextSlot() >= 0; }
        @Override public void advance() {
            int next = nextSlot();
            if (next < 0) throw new NoSuchElementException();
            slot = next;
        }

        @Override public long key() { return _set[slot]; }
        @Override public short value() { return _values[slot]; }
        @Override public short setValue(short value) {
            short old = _values[slot];
            _values[slot] = value;
            return old;
        }

        @Override public void remove() {
            checkSize();
            if (slot >= capacity() || _states[slot] != FULL) throw new IllegalStateException();
            tempDisableAutoCompaction();
            try {
                removeAt(slot);
            } finally {
                reenableAutoCompaction(false);
            }
            --expected;
        }
    }
}
