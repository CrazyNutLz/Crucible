package io.github.crucible.nut;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

public final class PacketInputsTest {
    private static void need(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void ownership() {
        PacketInputs pool = new PacketInputs(2);
        byte[] source = {1, 2, 3};
        PacketInputs.Copy a = pool.borrow(source);
        source[1] = 9;
        PacketInputs.Copy b = pool.borrow(source);
        need(a.bytes() != source && b.bytes() != source && a.bytes() != b.bytes());
        need(a.bytes()[1] == 2 && b.bytes()[1] == 9 && pool.borrowed() == 2);
        need(pool.borrow(source) == null);
        pool.release(a);
        PacketInputs.Copy c = pool.borrow(source);
        need(a.bytes() == c.bytes() && Arrays.equals(c.bytes(), source));
        pool.release(a); // stale lease of the very same array
        need(pool.borrow(source) == null && pool.borrowed() == 2);
        pool.release(c);
        PacketInputs.Copy d = pool.borrow(new byte[]{8, 7});
        need(Arrays.equals(d.bytes(), new byte[]{8, 7}) && d.bytes() != c.bytes());
        pool.release(b);
        pool.release(d);
        need(pool.borrowed() == 0);
        // An available exact match should win over an earlier wrong size.
        PacketInputs.Copy e = pool.borrow(source);
        need(e.bytes() == b.bytes());
        pool.close();
        need(pool.borrowed() == 0 && pool.borrow(source) == null && Arrays.equals(e.bytes(), source));
        pool.release(e);
        pool.close();
        need(pool.borrow(source) == null);
        need(pool.stats().contains("packetInputReuse=2 packetInputBytes=6 packetInputBusy=4"));
    }

    private static void contention() throws Exception {
        PacketInputs pool = new PacketInputs(3);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread[] senders = new Thread[8];
        for (int i = 0; i < senders.length; ++i) {
            final int id = i;
            senders[i] = new Thread(() -> {
                try {
                    Random rnd = new Random(2318 + id);
                    start.await();
                    PacketInputs.Copy old = null;
                    for (int step = 0; step < 1000; ++step) {
                        byte[] payload = new byte[1024 + (step & 3)];
                        rnd.nextBytes(payload);
                        PacketInputs.Copy active = pool.borrow(payload);
                        if (active == null) continue;
                        if (old != null) pool.release(old);
                        if ((step & 15) == 0) Thread.yield();
                        need(active.bytes() != payload && Arrays.equals(active.bytes(), payload));
                        pool.release(active);
                        old = active;
                    }
                } catch (Throwable failure) {
                    error.compareAndSet(null, failure);
                }
            });
            senders[i].start();
        }
        start.countDown();
        for (Thread t : senders) {
            t.join(15000);
            need(!t.isAlive());
        }
        if (error.get() != null) throw new AssertionError(error.get());
        need(pool.borrowed() == 0);
        pool.close();
    }

    public static void main(String[] args) throws Exception {
        ownership();
        contention();
        System.out.println("PASS: packet input isolation, reuse, exact length, bounded contention, stale releases and close");
    }
}
