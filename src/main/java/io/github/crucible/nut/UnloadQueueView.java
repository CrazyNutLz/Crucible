package io.github.crucible.nut;

import org.bukkit.craftbukkit.v1_7_R4.util.LongHash;
import org.bukkit.craftbukkit.v1_7_R4.util.LongHashSet;

import java.util.AbstractSet;
import java.util.Iterator;

/** Vanilla Set<Long> view of the existing CraftBukkit unload queue. No second queue. */
public final class UnloadQueueView extends AbstractSet<Long> {
    private final LongHashSet queue;

    public UnloadQueueView(LongHashSet queue) {
        this.queue = queue;
    }

    @Override public int size() { return queue.size(); }
    @Override public void clear() { queue.clear(); }

    private static long bukkit(long vanilla) {
        return LongHash.toLong((int) vanilla, (int) (vanilla >>> 32));
    }

    @Override public boolean contains(Object key) {
        return key instanceof Long && queue.contains(bukkit((Long) key));
    }

    @Override public boolean add(Long key) {
        long packed = bukkit(key);
        // Reserved by LongHashSet and outside Minecraft's valid coordinate range.
        if (packed == 0 || packed == Long.MIN_VALUE) throw new IllegalArgumentException("Invalid chunk " + key);
        return queue.add(packed);
    }

    @Override public boolean remove(Object key) {
        if (!(key instanceof Long)) return false;
        long packed = bukkit((Long) key);
        return packed != 0 && packed != Long.MIN_VALUE && queue.remove(packed);
    }

    @Override public Iterator<Long> iterator() {
        final Iterator<?> it = queue.iterator();
        return new Iterator<Long>() {
            public boolean hasNext() { return it.hasNext(); }
            public Long next() {
                long key = (Long) it.next();
                return (LongHash.msw(key) & 0xffffffffL) | ((long) LongHash.lsw(key) << 32);
            }
            public void remove() { it.remove(); }
        };
    }
}
