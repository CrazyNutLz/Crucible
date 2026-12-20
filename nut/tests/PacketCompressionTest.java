package io.github.crucible.nut;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class PacketCompressionTest {
    private static void require(boolean valid) {
        if (!valid) throw new AssertionError(PacketCompression.stats());
    }

    private static void idle() {
        long start = System.nanoTime();
        while (!PacketCompression.idle()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(10)) throw new AssertionError("slow worker");
            Thread.yield();
        }
    }

    private static void verify(byte[] source, int level, byte[] result) throws Exception {
        require(result != null);
        Deflater serial = new Deflater(level);
        Inflater client = new Inflater();
        try {
            byte[] control = new byte[source.length + 4096];
            serial.setInput(source);
            serial.finish();
            int len = serial.deflate(control);
            require(serial.finished() && Arrays.equals(result, Arrays.copyOf(control, len)));
            byte[] restored = new byte[source.length + 1];
            client.setInput(result);
            require(client.inflate(restored) == source.length && client.finished() && client.getRemaining() == 0);
            require(Arrays.equals(source, Arrays.copyOf(restored, source.length)));
        } finally {
            client.end();
            serial.end();
        }
    }

    private static void sizes() throws Exception {
        Random random = new Random(710);
        for (int n : new int[]{65536, 65537, 196864, 1048576}) {
            byte[] input = new byte[n];
            for (int level : new int[]{-1, 0, 1, 4, 9}) {
                random.nextBytes(input);
                if (level == 4) Arrays.fill(input, (byte) 0);
                PacketCompression.Ticket ticket = PacketCompression.offer(input, level);
                idle();
                verify(input, level, ticket.take(input, level));
                require(ticket.take(input, level) == null);
            }
        }
        byte[] source = new byte[65536];
        for (int i = 0; i < 3; i++) {
            PacketCompression.Ticket ticket = PacketCompression.offer(source, 1);
            source[i == 0 ? 0 : i == 1 ? 32767 : 65535]++;
            idle();
            require(ticket.take(source, 1) == null);
        }
        PacketCompression.Ticket changedLevel = PacketCompression.offer(source, 1);
        idle();
        require(changedLevel.take(source, 9) == null);
        PacketCompression.Ticket first = PacketCompression.offer(source, 1);
        idle();
        for (int i = 0; i < 8; i++) {
            require(PacketCompression.offer(source, 1) != null);
            idle(); // no consumer, must evict old results without retaining all payloads
        }
        require(first.take(source, 1) == null);
        if (Boolean.getBoolean("nut.packetInputs"))
            require(PacketCompression.borrowedInputs() == 2 * Integer.getInteger("nut.packetWorkers", 0));
    }

    private static void contention() throws Exception {
        Thread[] clients = new Thread[8];
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        for (int i = 0; i < clients.length; i++) {
            final int client = i;
            clients[i] = new Thread(() -> {
                try {
                    byte[] data = new byte[98304];
                    Random rng = new Random(710 + client);
                    start.await();
                    for (int n = 0; n < 32; n++) {
                        rng.nextBytes(data);
                        PacketCompression.Ticket t = PacketCompression.offer(data, 4);
                        if (t == null) continue;
                        if (n % 8 == 1) Thread.yield();
                        byte[] result = t.take(data, 4);
                        if (result != null) verify(data, 4, result);
                    }
                } catch (Throwable failure) {
                    error.compareAndSet(null, failure);
                }
            });
            clients[i].start();
        }
        start.countDown();
        for (Thread t : clients) {
            t.join(15000);
            require(!t.isAlive());
        }
        if (error.get() != null) throw new AssertionError(error.get());
        idle();
    }

    private static void isolatedBuffers() throws Exception {
        byte[][] input = new byte[16][];
        byte[][] published = new byte[input.length][];
        Random random = new Random(710);
        for (int i = 0; i < input.length; i++) {
            // Alternating compressible and incompressible data of different sizes.
            byte[] data = input[i] = new byte[i % 3 == 0 ? 196864 : 65536 + i];
            if (i % 2 == 0) random.nextBytes(data);
            int level = i / 8 + 1;
            PacketCompression.Ticket ticket = PacketCompression.offer(data, level);
            require(ticket != null);
            idle();
            published[i] = ticket.take(data, level);
        }
        // Keep the original result arrays alive across worker reuse and level changes.
        for (int i = 0; i < published.length; ++i) verify(input[i], i / 8 + 1, published[i]);
        String stats = PacketCompression.stats();
        boolean expected = Boolean.getBoolean("nut.packetBuffers");
        require(stats.contains("packetBufferReuse=0 ") != expected);
        require((stats + " ").contains("packetCodecReuse=0 ") != expected);
        if (Boolean.getBoolean("nut.packetInputs")) {
            require(PacketCompression.borrowedInputs() == 0 && stats.contains("packetInputReuse="));
            for (int i = 0; i < 10; ++i) {
                byte[] source = input[i % 3 == 0 ? 0 : 3];
                PacketCompression.Ticket t = PacketCompression.offer(source, 1);
                require(t != null);
                idle();
                require(PacketCompression.borrowedInputs() == 1);
                verify(source, 1, t.take(source, 1));
                require(PacketCompression.borrowedInputs() == 0);
            }
            require(!PacketCompression.stats().contains("packetInputReuse=0 "));
        } else {
            require(!stats.contains("packetInputReuse="));
        }
    }

    private static void oneOwner() throws Exception {
        if (!Boolean.getBoolean("nut.packetInputs")) return;
        byte[][] payload = new byte[8][98304];
        byte[][] published = new byte[payload.length][];
        for (int step = 0; step < payload.length; ++step) {
            byte[] data = payload[step];
            new Random(2318 + step).nextBytes(data);
            PacketCompression.Ticket t = PacketCompression.offer(data, 4);
            require(t != null);
            idle();
            require(PacketCompression.borrowedInputs() == 1);
            CountDownLatch gate = new CountDownLatch(1);
            Thread[] threads = new Thread[4];
            byte[][] copies = new byte[threads.length][];
            AtomicReference<Throwable> error = new AtomicReference<>();
            for (int i = 0; i < threads.length; ++i) {
                final int who = i;
                threads[i] = new Thread(() -> {
                    try {
                        gate.await();
                        copies[who] = t.take(data, 4);
                    } catch (Throwable failure) {
                        error.compareAndSet(null, failure);
                    }
                });
                threads[i].start();
            }
            gate.countDown();
            for (Thread thread : threads) {
                thread.join(10000);
                require(!thread.isAlive());
            }
            if (error.get() != null) throw new AssertionError(error.get());
            for (byte[] bytes : copies) {
                if (bytes == null) continue;
                require(published[step] == null);
                published[step] = bytes;
            }
            require(published[step] != null && PacketCompression.borrowedInputs() == 0);
        }
        // Rechecking earlier sends catches accidental reuse of the output as scratch.
        for (int i = 0; i < published.length; ++i) verify(payload[i], 4, published[i]);
    }

    private static void backoff() {
        PacketCompression.Admission admission = new PacketCompression.Admission();
        for (int i = 0; i < 8; i++) {
            require(admission.offer());
            admission.early();
        }
        for (int group = 0; group < 3; group++) {
            for (int i = 0; i < 15; i++) require(!admission.offer());
            require(admission.offer());
            admission.early();
        }
        admission.ready();
        for (int i = 0; i < 100; i++) require(admission.offer());
    }

    public static void main(String[] args) throws Exception {
        backoff();
        for (int n : new int[]{0, 65535, 1048577})
            require(PacketCompression.offer(new byte[n], 4) == null);
        byte[] data = new byte[65536];
        for (int level : new int[]{-2, 10}) require(PacketCompression.offer(data, level) == null);
        require(PacketCompression.offerSingle(null) == null);
        require(PacketCompression.offerSingle(new byte[65535]) == null);
        require(PacketCompression.offerSingle(new byte[1048577]) == null);
        require(PacketCompression.SINGLES == (PacketCompression.ENABLED && Boolean.getBoolean("nut.packetSingles")));
        if (PacketCompression.SINGLES) {
            PacketCompression.Ticket ticket = PacketCompression.offerSingle(data);
            idle();
            verify(data, 4, ticket.take(data, 4));
        } else {
            require(PacketCompression.offerSingle(data) == null);
        }
        if (PacketCompression.ENABLED) {
            isolatedBuffers();
            oneOwner();
            sizes();
            contention();
            require(PacketCompression.stats().contains("packetChanged=4 packetErrors=0"));
            Thread.currentThread().interrupt();
            PacketCompression.Ticket t = PacketCompression.offer(data, 1);
            if (t != null) t.take(data, 1);
            require(Thread.interrupted());
        } else {
            require(PacketCompression.offer(data, 4) == null);
        }
        PacketCompression.close();
        idle();
        require(PacketCompression.borrowedInputs() == 0);
        require(PacketCompression.offer(data, 4) == null && PacketCompression.offerSingle(data) == null);
        System.out.println("PASS: packet equality, mutation, eviction, contention, shutdown " + PacketCompression.stats());
    }
}
