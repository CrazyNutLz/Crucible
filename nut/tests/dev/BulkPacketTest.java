package io.github.crucible.nut;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.S21PacketChunkData;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;

/** Real dev packet classes, synthetic payloads and in-memory Netty buffers. */
public final class BulkPacketTest {
    private static void set(Object packet, String key, Object value) throws Exception {
        Field field = packet.getClass().getDeclaredField(key);
        field.setAccessible(true);
        field.set(packet, value);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError(PacketCompression.stats());
    }

    private static byte[] encode(Packet packet) throws Exception {
        ByteBuf buffer = Unpooled.buffer();
        try {
            packet.writePacketData(new PacketBuffer(buffer));
            byte[] written = new byte[buffer.readableBytes()];
            buffer.readBytes(written);
            return written;
        } finally {
            buffer.release();
        }
    }

    private static byte[] concurrent(Packet packet) throws Exception {
        Thread[] writers = new Thread[8];
        byte[][] data = new byte[writers.length][];
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        for (int i = 0; i < writers.length; i++) {
            final int client = i;
            writers[i] = new Thread(() -> {
                try {
                    start.await();
                    data[client] = encode(packet);
                } catch (Throwable t) {
                    error.compareAndSet(null, t);
                }
            });
            writers[i].setDaemon(true);
            writers[i].start();
        }
        start.countDown();
        for (Thread t : writers) {
            t.join(10000);
            check(!t.isAlive());
        }
        if (error.get() != null) throw new AssertionError(error.get());
        for (byte[] bytes : data) check(Arrays.equals(data[0], bytes));
        return data[0];
    }

    private static void verify(byte[] bytes, byte[] raw, boolean bulk) throws Exception {
        ByteBuf buf = Unpooled.wrappedBuffer(bytes);
        Inflater inflater = new Inflater();
        try {
            if (bulk) {
                check(buf.readShort() == 1);
            } else {
                check(buf.readInt() == 0 && buf.readInt() == 0 && !buf.readBoolean());
                check(buf.readShort() == 0 && buf.readShort() == 0);
            }
            int size = buf.readInt();
            if (bulk) check(buf.readBoolean());
            byte[] encoded = new byte[size];
            buf.readBytes(encoded);
            inflater.setInput(encoded);
            byte[] restored = new byte[raw.length + 1];
            int n = inflater.inflate(restored);
            check(inflater.finished() && n == raw.length && inflater.getRemaining() == 0);
            check(Arrays.equals(raw, Arrays.copyOf(restored, n)));
            if (bulk) {
                check(buf.readInt() == -73 && buf.readInt() == 8191);
                check(buf.readUnsignedShort() == 65535 && buf.readUnsignedShort() == 0);
            }
            check(!buf.isReadable());
        } finally {
            inflater.end();
            buf.release();
        }
    }

    private static void waitForWorker() {
        long start = System.nanoTime();
        while (!PacketCompression.idle()) {
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
            Thread.yield();
        }
    }

    private static void singles() throws Exception {
        Method prepare = S21PacketChunkData.class.getDeclaredMethod("prepareNutCompression");
        prepare.setAccessible(true);
        Field result = S21PacketChunkData.class.getDeclaredField("field_149281_e");
        result.setAccessible(true);
        Field length = S21PacketChunkData.class.getDeclaredField("field_149285_h");
        length.setAccessible(true);
        for (int i = 0; i < 5; i++) {
            byte[] data = new byte[i == 3 ? 65535 : (i == 4 ? 0 : 196864)];
            if (i != 0) new Random(710).nextBytes(data);
            S21PacketChunkData value = new S21PacketChunkData();
            Semaphore gate = new Semaphore(1);
            set(value, "deflateGate", gate);
            set(value, "field_149278_f", data);
            prepare.invoke(value);
            waitForWorker();
            if (i == 1) data[0]++;
            if (i == 2) {
                data = Arrays.copyOf(data, data.length - 1);
                set(value, "field_149278_f", data);
            }
            verify(concurrent(value), data, false);
            check(gate.availablePermits() == 1);
            int n = data.length;
            byte[] serial = new byte[n + (n >> 12) + (n >> 14) + (n >> 25) + 13];
            Deflater codec = new Deflater(4);
            try {
                codec.setInput(data);
                codec.finish();
                check(codec.deflate(serial) == length.getInt(value) && codec.finished());
                check(Arrays.equals((byte[]) result.get(value), serial));
            } finally {
                codec.end();
            }
        }
        check(PacketCompression.stats().contains(PacketCompression.SINGLES ? "packetHits=1 " : "packetHits=0 "));
        check(PacketCompression.stats().contains(PacketCompression.SINGLES ? "packetChanged=2 " : "packetChanged=0 "));
    }

    public static void main(String[] args) throws Exception {
        singles();
        byte[] raw = new byte[196864];
        new Random(710).nextBytes(raw);
        S21PacketChunkData single = new S21PacketChunkData();
        Semaphore gate = new Semaphore(1);
        set(single, "deflateGate", gate);
        try {
            encode(single); // missing input must not permanently consume the permit
            throw new AssertionError();
        } catch (NullPointerException expected) {
            check(gate.availablePermits() == 1);
        }
        set(single, "field_149278_f", raw.clone());
        verify(concurrent(single), raw, false);
        Method prepare = S26PacketMapChunkBulk.class.getDeclaredMethod("prepareNutCompression");
        prepare.setAccessible(true);
        for (int i = 0; i < 3; i++) {
            S26PacketMapChunkBulk p = new S26PacketMapChunkBulk();
            set(p, "field_149266_a", new int[]{-73});
            set(p, "field_149264_b", new int[]{8191});
            set(p, "field_149265_c", new int[]{65535});
            set(p, "field_149262_d", new int[]{0});
            set(p, "field_149267_h", true);
            set(p, "field_149268_i", raw);
            if (i != 2) {
                prepare.invoke(p);
                waitForWorker();
            }
            if (i == 1) raw[12345] ^= 11; // emulate an intervening packet edit
            verify(concurrent(p), raw, true);
        }
        if (PacketCompression.ENABLED) {
            check(PacketCompression.stats().contains(PacketCompression.SINGLES ? "packetHits=2 " : "packetHits=1 "));
            check(PacketCompression.stats().contains(PacketCompression.SINGLES ? "packetChanged=3 " : "packetChanged=1 "));
        }
        PacketCompression.close();
        System.out.println("PASS: real S21/S26 in-memory encoding, eight concurrent recipients, recovery, mutation");
    }
}
