import io.github.crucible.nut.RegionHeader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.world.chunk.storage.RegionFile;

/** All files are freshly generated inside the isolated test working directory. */
public final class RegionHeaderTest {
    private static final int SECTOR = 4096;
    private static final int HEADER = SECTOR * 2;
    private static final int MARK = 0x31415926;
    private static final byte[] OLD = {1, 2, 3, 5, 8, 13, 21};
    private static final byte[] NEXT = {88, 55, 22, 11};

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static Path file(byte[] bytes) throws IOException {
        Path path = Files.createTempFile(Paths.get("."), "nut-header-", ".mca");
        Files.write(path, bytes);
        return path;
    }

    private static byte[] encode(byte[] bytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(buffer)) {
            out.write(bytes);
        }
        return buffer.toByteArray();
    }

    private static void read(RegionFile region, int x, int z, byte[] expected) throws IOException {
        try (DataInputStream in = region.getChunkDataInputStream(x, z)) {
            check(in != null);
            byte[] data = new byte[expected.length];
            in.readFully(data);
            check(in.read() == -1 && Arrays.equals(expected, data));
        }
    }

    private static void write(RegionFile region, int x, int z) throws IOException {
        try (DataOutputStream out = region.getChunkDataOutputStream(x, z)) {
            out.write(NEXT);
        }
    }

    private static int[] timestamps(RegionFile region) throws Exception {
        Field field = RegionFile.class.getDeclaredField("chunkTimestamps");
        field.setAccessible(true);
        return (int[]) field.get(region);
    }

    private static void reject(byte[] bytes) throws Exception {
        Path path = file(bytes);
        try {
            RegionFile region = new RegionFile(path.toFile());
            region.close();
            throw new AssertionError("accepted damaged header " + bytes.length);
        } catch (IllegalStateException expected) {
            check(expected.getCause() instanceof IOException);
        }
        check(Arrays.equals(bytes, Files.readAllBytes(path)));
    }

    private static byte[] one(int size) throws IOException {
        byte[] bytes = new byte[size];
        ByteBuffer view = ByteBuffer.wrap(bytes);
        view.putInt(0, (2 << 8) | 1);
        for (int i = 0; i < 1024; ++i) view.putInt(SECTOR + i * 4, MARK + i);
        byte[] data = encode(OLD);
        view.position(HEADER);
        view.putInt(data.length + 1).put((byte) 2).put(data);
        return bytes;
    }

    private static void partial(int size) throws Exception {
        byte[] original = one(size);
        Path path = file(original);
        RegionFile r = new RegionFile(path.toFile());
        try {
            check(r.getOffset(0, 0) == 513);
            read(r, 0, 0, OLD);
            int[] stamps = timestamps(r);
            for (int i = 0; i < 1024; ++i) check(stamps[i] == MARK + i);
        } finally { r.close(); }
        check(Arrays.equals(original, Files.readAllBytes(path)));
        r = new RegionFile(path.toFile());
        try { write(r, 31, 31); } finally { r.close(); }
        check((Files.size(path) % SECTOR) == 0);
        r = new RegionFile(path.toFile());
        try {
            check(r.getOffset(0, 0) == 513 && timestamps(r)[0] == MARK);
            read(r, 0, 0, OLD);
            read(r, 31, 31, NEXT);
        } finally { r.close(); }
    }

    private static void extended() throws Exception {
        byte[] content = new byte[SECTOR * 256];
        new Random(1984).nextBytes(content);
        byte[] compressed = encode(content);
        int count = (compressed.length + 5) / SECTOR + 1;
        check(count > 255);
        byte[] bytes = new byte[(3 + count) * SECTOR];
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        buf.putInt(0, (2 << 8) | 255);
        buf.putInt(4, ((2 + count) << 8) | 1);
        buf.putInt(SECTOR + 4, MARK);
        buf.position(HEADER);
        buf.putInt(compressed.length + 1).put((byte) 2).put(compressed);
        byte[] next = encode(OLD);
        buf.position((2 + count) * SECTOR);
        buf.putInt(next.length + 1).put((byte) 2).put(next);
        for (int trim : new int[]{0, 127}) {
            Path path = file(Arrays.copyOf(bytes, bytes.length - trim));
            RegionFile r = new RegionFile(path.toFile());
            try {
                check(r.getOffset(1, 0) == (((2 + count) << 8) | 1) && timestamps(r)[1] == MARK);
                read(r, 0, 0, content);
                read(r, 1, 0, OLD);
                write(r, 2, 0);
                check((r.getOffset(2, 0) >>> 8) == 3 + count);
            } finally { r.close(); }
            r = new RegionFile(path.toFile());
            try {
                read(r, 0, 0, content);
                read(r, 1, 0, OLD);
                read(r, 2, 0, NEXT);
            } finally { r.close(); }
        }
    }

    private static void everySlot() throws Exception {
        byte[] image = new byte[(2 + 1024) * SECTOR];
        ByteBuffer buffer = ByteBuffer.wrap(image);
        byte[] payload = encode(OLD);
        Random random = new Random(1172);
        for (int i = 0; i < 1024; ++i) {
            int sector = 2 + ((i * 997) & 1023);
            buffer.putInt(i * 4, (sector << 8) | 1);
            buffer.putInt(SECTOR + i * 4, random.nextInt());
            buffer.position(sector * SECTOR);
            buffer.putInt(payload.length + 1).put((byte) 2).put(payload);
        }
        Path path = file(image);
        RegionFile region = new RegionFile(path.toFile());
        try {
            int[] times = timestamps(region);
            for (int i = 0; i < 1024; ++i) {
                check(region.getOffset(i & 31, i >>> 5) == buffer.getInt(i * 4));
                check(times[i] == buffer.getInt(SECTOR + i * 4));
            }
            for (int slot : new int[]{0, 31, 32, 511, 512, 1023}) read(region, slot & 31, slot >>> 5, OLD);
        } finally { region.close(); }
        check(Arrays.equals(image, Files.readAllBytes(path)));
    }

    private static void bench() throws Exception {
        byte[] bytes = one(SECTOR * 3);
        Path path = file(bytes);
        long[] times = new long[9];
        int n = 16;
        for (int warm = -3; warm < times.length; ++warm) {
            long start = System.nanoTime();
            for (int i = 0; i < n; ++i) {
                RegionFile r = new RegionFile(path.toFile());
                check(r.getOffset(0, 0) == 513);
                r.close();
            }
            if (warm >= 0) times[warm] = (System.nanoTime() - start) / n;
        }
        Arrays.sort(times);
        check(Arrays.equals(bytes, Files.readAllBytes(path)));
        System.out.println("Anvil bulk=" + RegionHeader.BULK
                + " medianOpenCloseNs=" + times[4]);
    }

    public static void main(String[] args) throws Exception {
        check(RegionHeader.BULK == Boolean.parseBoolean(System.getProperty("nut.bulkRegionHeaders", "true")));
        everySlot();
        Path empty = file(new byte[0]);
        RegionFile r = new RegionFile(empty.toFile());
        try {
            check(Files.size(empty) == HEADER);
            write(r, 0, 0);
            read(r, 0, 0, NEXT);
        } finally { r.close(); }
        for (int length : new int[]{1, 4095, 4096, HEADER - 1}) reject(new byte[length]);
        for (int length : new int[]{HEADER + 64, 3 * SECTOR - 1, 3 * SECTOR, 3 * SECTOR + 13}) partial(length);
        // A sector-aligned length does not imply a valid allocation table.
        for (int location : new int[]{513, 257, 512, 769, 514, 0x7fffff01, 0x80000001}) {
            byte[] aligned = one(3 * SECTOR);
            ByteBuffer.wrap(aligned).putInt(4, location);
            reject(aligned);
        }
        for (int payload : new int[]{0, -1, Integer.MAX_VALUE}) {
            byte[] extended = one(3 * SECTOR);
            ByteBuffer.wrap(extended).putInt(0, 767).putInt(HEADER, payload);
            reject(extended);
        }
        reject(Arrays.copyOf(one(3 * SECTOR), HEADER + 8));
        byte[] bad = one(3 * SECTOR + 13);
        ByteBuffer.wrap(bad).putInt(4, 513);
        reject(bad);
        ByteBuffer.wrap(bad).putInt(4, 257);
        reject(bad);
        ByteBuffer.wrap(bad).putInt(4, 0x7fffff01);
        reject(bad);
        extended();
        if (args.length > 0) bench();
        System.out.println("PASS: Anvil header preservation, partial tails, rejected damage, extended spans and reopen");
    }
}
