import io.github.crucible.nut.RegionCommit;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import java.io.ByteArrayOutputStream;
import net.minecraft.world.chunk.storage.RegionFile;

/** Faults only affect newly created files in a disposable test directory. */
public final class RegionCommitTest {
    private static final int SECTOR = 4096;
    private static final byte[] FIRST = random(1888, 11);
    private static final byte[] SECOND = random(1888, 23);
    private static final byte[] NEIGHBOR = random(6071, 41);

    private static byte[] random(int count, int seed) {
        byte[] bytes = new byte[count];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static File fresh() throws IOException {
        Path root = Files.createTempDirectory(Paths.get("."), "nut-stage-");
        return Files.createDirectory(root.resolve("region")).resolve("r.0.0.mca").toFile();
    }

    private static void put(RegionFile region, int slot, byte[] bytes) throws IOException {
        try (DataOutputStream out = region.getChunkDataOutputStream(slot % 32, slot / 32)) {
            out.write(bytes);
        }
    }

    private static void expect(RegionFile region, int slot, byte[] expected) throws IOException {
        try (DataInputStream in = region.getChunkDataInputStream(slot % 32, slot / 32)) {
            check(in != null);
            byte[] bytes = new byte[expected.length];
            in.readFully(bytes);
            check(in.read() == -1 && Arrays.equals(expected, bytes));
        }
    }

    private enum Point { PREFIX, PAYLOAD, TAIL, TIME, LOCATION }

    private static final class Fault extends RandomAccessFile {
        final Point point;
        final boolean silent;
        boolean fired;

        Fault(File path, Point point, boolean silent) throws IOException {
            super(path, "rw");
            this.point = point;
            this.silent = silent;
        }

        @Override public void write(byte[] bytes, int i, int length) throws IOException {
            long pos = getFilePointer();
            Point actual = pos < SECTOR ? Point.LOCATION : pos < SECTOR * 2 ? Point.TIME
                    : pos % SECTOR == 0 ? Point.PREFIX : pos % SECTOR == 5 ? Point.PAYLOAD : Point.TAIL;
            if (fired || actual != point) {
                super.write(bytes, i, length);
                return;
            }
            fired = true;
            super.write(bytes, i, Math.min(32, length - 1));
            if (!silent) throw new IOException("injected partial write at " + point);
        }
    }

    private static void fail(Point point, boolean silent, boolean hole) throws Exception {
        File path = fresh();
        File world = path.getParentFile().getParentFile();
        check(RegionCommit.mayDetach(world));
        RegionFile r = new RegionFile(path);
        try {
            put(r, 1023, FIRST);
            put(r, 1, NEIGHBOR);
            if (hole) put(r, 1023, FIRST);
        } finally { r.close(); }
        // Make at least one of the first three timestamp bytes change.
        try (RandomAccessFile writer = new RandomAccessFile(path, "rw")) {
            writer.seek(8192 - 4);
            writer.writeInt(0x12574633);
        }
        byte[] old = Files.readAllBytes(path.toPath());
        int location = ByteBuffer.wrap(old).getInt(SECTOR - 4);
        r = new RegionFile(path);
        Field field = RegionFile.class.getDeclaredField("dataFile");
        field.setAccessible(true);
        ((RandomAccessFile) field.get(r)).close();
        Fault fault = new Fault(path, point, silent);
        field.set(r, fault);
        try {
            try {
                put(r, 1023, SECOND);
                throw new AssertionError("hidden write failure " + point);
            } catch (IOException expected) {
                check(fault.fired && expected.getMessage().contains("Staged Anvil write failed"));
            }
            check(r.getOffset(31, 31) == location);
            expect(r, 1023, FIRST);
            expect(r, 1, NEIGHBOR);
            try {
                put(r, 1, SECOND);
                throw new AssertionError("writer reused after failure");
            } catch (IOException expected) {
                check(expected.getMessage().contains("already failed"));
            }
        } finally { r.close(); }
        check(!RegionCommit.mayDetach(new File(world, ".")));
        check(RegionCommit.mayDetach(new File(world, "DIM1")));
        check(Arrays.equals(Arrays.copyOf(old, 8192), Arrays.copyOf(Files.readAllBytes(path.toPath()), 8192)));
        r = new RegionFile(path);
        try {
            expect(r, 1023, FIRST);
            expect(r, 1, NEIGHBOR);
            put(r, 1023, SECOND);
            expect(r, 1023, SECOND);
            expect(r, 1, NEIGHBOR);
        } finally { r.close(); }
        check(!RegionCommit.mayDetach(world));
        check(path.length() % SECTOR == 0);
    }

    private static void rewrites() throws Exception {
        File path = fresh();
        RegionFile r = new RegionFile(path);
        byte[][] expected = new byte[24][];
        Random rand = new Random(11);
        try {
            for (int i = 0; i < 80; ++i) {
                int old = r.getOffset(0, 0);
                put(r, 0, expected[0] = (i % 2 == 0 ? FIRST : SECOND));
                check(r.getOffset(0, 0) != old);
            }
            check(path.length() == 4 * SECTOR);
            for (int i = 0; i < 450; ++i) {
                int slot = rand.nextInt(expected.length);
                int old = r.getOffset(slot, 0);
                byte[] bytes = random(1 + rand.nextInt(12000), i);
                put(r, slot, expected[slot] = bytes);
                check((r.getOffset(slot, 0) >>> 8) != (old >>> 8));
                if (i % 32 == 0) {
                    r.close();
                    r = new RegionFile(path);
                    for (int s = 0; s < expected.length; ++s) {
                        if (expected[s] != null) expect(r, s, expected[s]);
                    }
                }
            }
            put(r, 1019, random(100000, 99));
        } finally { r.close(); }
        r = new RegionFile(path);
        try {
            for (int s = 0; s < expected.length; ++s) expect(r, s, expected[s]);
            expect(r, 1019, random(100000, 99));
        } finally { r.close(); }
        check(RegionCommit.mayDetach(path.getParentFile().getParentFile()));
        byte[] bytes = Files.readAllBytes(path.toPath());
        // The aligned original location and a forged alias must never share allocation.
        ByteBuffer.wrap(bytes).putInt(2048, ByteBuffer.wrap(bytes).getInt(0));
        Files.write(path.toPath(), bytes);
        try {
            new RegionFile(path).close();
            throw new AssertionError("accepted overlap");
        } catch (IllegalStateException expectedFailure) {
            check(expectedFailure.getCause() instanceof IOException);
        }
        check(Arrays.equals(bytes, Files.readAllBytes(path.toPath())));
        check(!RegionCommit.mayDetach(path.getParentFile().getParentFile()));
    }

    // Exercise the extension marker without changing Crucible's size policy.
    private static void marker() throws Exception {
        File path = fresh();
        byte[] expanded = random(SECTOR * 256, 91);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(out)) { z.write(expanded); }
        byte[] compressed = out.toByteArray();
        int needed = (compressed.length + 5) / SECTOR + 1;
        ArrayList<Boolean> free = new ArrayList<>(Arrays.asList(false, false));
        int[] locations = new int[1024];
        int[] timestamps = new int[1024];
        try (RandomAccessFile writer = new RandomAccessFile(path, "rw")) {
            writer.write(new byte[8192]);
            int delta = RegionCommit.write(writer, free, locations, timestamps, 0, 0, compressed,
                    compressed.length, needed, 4444, new byte[SECTOR]);
            check(needed > 255 && locations[0] == 767 && delta == SECTOR * needed && free.size() == needed + 2);
        }
        RegionFile r = new RegionFile(path);
        try {
            expect(r, 0, expanded);
            put(r, 1, FIRST);
            put(r, 0, SECOND);
            put(r, 2, NEIGHBOR);
        } finally { r.close(); }
        r = new RegionFile(path);
        try {
            expect(r, 0, SECOND);
            expect(r, 1, FIRST);
            expect(r, 2, NEIGHBOR);
        } finally { r.close(); }
    }

    public static void main(String[] args) throws Exception {
        check(RegionCommit.ENABLED);
        for (Point point : Point.values()) {
            for (boolean silent : new boolean[]{false, true}) {
                fail(point, silent, false);
                if (point != Point.TAIL) fail(point, silent, true);
            }
        }
        rewrites();
        marker();
        System.out.println("PASS: staged region commits, 18 short writes, blocked unload, reuse, aliases, extension");
    }
}
