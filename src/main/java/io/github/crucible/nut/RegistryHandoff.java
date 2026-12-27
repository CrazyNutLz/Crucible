package io.github.crucible.nut;

import java.lang.ref.WeakReference;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One optional handoff between completed outer autosaves in a JVM.
 * Never retains a server thread strongly. The receiver still compares each
 * registry entry before the first and every subsequent use of the image.
 */
public final class RegistryHandoff {
    private static final long MAX_PAUSE = TimeUnit.MINUTES.toNanos(15);
    private final AtomicReference<Slot> next = new AtomicReference<>();

    private static final class Slot {
        final WeakReference<Thread> owner = new WeakReference<>(Thread.currentThread());
        final RegistryBatch copy;
        final long published;

        Slot(RegistryBatch copy, long published) {
            this.copy = copy;
            this.published = published;
        }
    }

    /** Consume at most once. A manual pass or a new owner discards the previous image. */
    public RegistryBatch take(boolean autosave) {
        return take(autosave, System.nanoTime());
    }

    RegistryBatch take(boolean autosave, long now) {
        Slot slot = next.getAndSet(null);
        if (!autosave) return null;
        if (slot != null && slot.owner.get() == Thread.currentThread()) {
            long age = now - slot.published;
            if (age >= 0 && age < MAX_PAUSE) return slot.copy;
        }
        return new RegistryBatch();
    }

    /** A separate slot for a burst of synchronous unloads. Do not consume
     * an inter-autosave handoff. No borrower can mutate or renew this image. */
    public RegistryBatch borrowUnload() {
        return borrowUnload(System.nanoTime());
    }

    RegistryBatch borrowUnload(long now) {
        Slot slot = next.get();
        if (slot == null || slot.owner.get() != Thread.currentThread()) return null;
        long age = now - slot.published;
        if (age < 0 || age >= TimeUnit.SECONDS.toNanos(60)) {
            next.compareAndSet(slot, null);
            return null;
        }
        return slot.copy.borrow();
    }

    public void discard() {
        next.set(null);
    }

    public void publish(RegistryBatch finished) {
        publish(finished, System.nanoTime());
    }

    void publish(RegistryBatch finished, long now) {
        RegistryBatch copy = finished.nextPass();
        next.set(copy == null ? null : new Slot(copy, now));
    }
}
