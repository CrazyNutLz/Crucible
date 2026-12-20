package io.github.crucible.nut;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * An optional fixed set of input arrays for speculative packet deflation.
 * A slot is empty, an available byte[], a unique in-use Copy or CLOSED.
 * An available array is never read until the caller owns the slot. Neither
 * shutdown nor an obsolete release may take a slot away from a newer copy.
 */
final class PacketInputs {
    private static final Object CLOSED = new Object();
    private final AtomicReferenceArray<Object> slots;
    private final AtomicLong reuse = new AtomicLong();
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicLong busy = new AtomicLong();

    static final class Copy {
        private final int index;
        private byte[] data;

        private Copy(int index) { this.index = index; }

        byte[] bytes() { return data; }
    }

    PacketInputs(int capacity) {
        slots = new AtomicReferenceArray<>(capacity);
    }

    Copy borrow(byte[] source) {
        // Prefer an exact match. Otherwise take an empty slot before
        // replacing an available array of another size. Never wait.
        for (int attempt = 0; attempt < 2; ++attempt) {
            int best = -1;
            Object old = null;
            for (int i = 0; i < slots.length(); ++i) {
                Object current = slots.get(i);
                if (current == CLOSED || current instanceof Copy) continue;
                if (current != null && ((byte[]) current).length == source.length) {
                    best = i;
                    old = current;
                    break;
                }
                if (best < 0 || current == null && old != null) {
                    best = i;
                    old = current;
                }
            }
            if (best < 0) break;
            Copy copy = new Copy(best);
            if (!slots.compareAndSet(best, old, copy)) continue;
            try {
                if (old != null && ((byte[]) old).length == source.length) {
                    copy.data = (byte[]) old;
                    System.arraycopy(source, 0, copy.data, 0, source.length);
                    reuse.incrementAndGet();
                    bytes.addAndGet(source.length);
                } else {
                    copy.data = source.clone();
                }
                return copy;
            } catch (RuntimeException | Error failure) {
                slots.compareAndSet(best, copy, old);
                throw failure;
            }
        }
        busy.incrementAndGet();
        return null;
    }

    void release(Copy copy) {
        slots.compareAndSet(copy.index, copy, copy.data);
    }

    void close() {
        for (int i = 0; i < slots.length(); ++i) slots.set(i, CLOSED);
    }

    int borrowed() {
        int count = 0;
        for (int i = 0; i < slots.length(); ++i) if (slots.get(i) instanceof Copy) ++count;
        return count;
    }

    String stats() {
        return " packetInputReuse=" + reuse.get() + " packetInputBytes=" + bytes.get() + " packetInputBusy=" + busy.get();
    }
}
