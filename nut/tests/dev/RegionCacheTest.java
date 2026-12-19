import io.github.crucible.nut.RegionCommit;
import io.github.crucible.nut.RegionHeader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.chunk.storage.RegionFileCache;

public final class RegionCacheTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError(RegionHeader.stats());
    }

    private static File fresh() throws IOException {
        RegionFileCache.clearRegionFileReferences();
        return Files.createTempDirectory(Paths.get("."), "nut-eviction-").toFile();
    }

    private static DataOutputStream pending(File world, int x, int value) throws IOException {
        DataOutputStream out = RegionFileCache.getChunkOutputStream(world, x, 13);
        out.writeInt(value);
        return out;
    }

    private static int value(File world, int x) throws Exception {
        try (DataInputStream in = RegionFileCache.getChunkInputStream(world, x, 13)) {
            int v = in.readInt();
            require(in.read() == -1);
            return v;
        }
    }

    private static void lru(boolean reopen) throws Exception {
        File world = fresh();
        pending(world, -17, 5).close();
        DataOutputStream out = pending(world, -17, 7);
        byte[] chunk = new byte[100000];
        new Random(9001).nextBytes(chunk);
        out.write(chunk);
        RegionFileCache.deleteOldestReference();
        require(RegionFileCache.REGIONS_BY_FILE.isEmpty());
        if (reopen) {
            require(value(world, -17) == 5);
            pending(world, -18, 12).close();
        }
        out.close();
        out.close();
        require(RegionFileCache.REGIONS_BY_FILE.size() == 1 && RegionCommit.mayDetach(world));
        RegionFileCache.clearRegionFileReferences();
        try (DataInputStream input = RegionFileCache.getChunkInputStream(world, -17, 13)) {
            RegionFileCache.deleteOldestReference();
            byte[] copy = new byte[chunk.length];
            require(input.readInt() == 7);
            input.readFully(copy);
            require(input.read() == -1 && Arrays.equals(chunk, copy));
        }
        if (reopen) require(value(world, -18) == 12);
    }

    private static void stale(boolean evicted, boolean remove) throws Exception {
        File world = fresh();
        pending(world, 37, 19).close();
        DataOutputStream pending = pending(world, 37, 29);
        if (evicted) RegionFileCache.deleteOldestReference();
        File file = new File(world, "region/r.1.0.mca");
        if (remove) {
            require(evicted && file.isFile());
            Files.delete(file.toPath());
        } else {
            RegionFileCache.clearRegionFileReferences();
            pending(world, 37, 30).close();
        }
        try {
            pending.close();
            throw new AssertionError("published stale data");
        } catch (IOException expected) {
            require(expected.getMessage().contains("stale Anvil"));
        }
        require(remove ? !file.exists() : value(world, 37) == 30);
        require(!RegionCommit.mayDetach(world));
    }

    private static void concurrent() throws Exception {
        File world = fresh();
        pending(world, -17, 0).close();
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                start.await();
                for (int i = 0, last = 0; i < 180; ++i) {
                    int n = value(world, -17);
                    require(last <= n && n <= 80);
                    last = n;
                }
            } catch (Throwable t) { error.compareAndSet(null, t); }
        });
        Thread evict = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < 60; ++i) {
                    synchronized (RegionFileCache.class) {
                        if (!RegionFileCache.REGIONS_BY_FILE.isEmpty()) RegionFileCache.deleteOldestReference();
                    }
                }
            } catch (Throwable t) { error.compareAndSet(null, t); }
        });
        reader.start();
        evict.start();
        start.countDown();
        for (int i = 1; i <= 80; ++i) pending(world, -17, i).close();
        reader.join(10000);
        evict.join(10000);
        if (error.get() != null) throw new AssertionError(error.get());
        require(!reader.isAlive() && !evict.isAlive() && value(world, -17) == 80 && RegionCommit.mayDetach(world));
    }

    public static void main(String[] args) throws Exception {
        require(RegionCommit.GUARD);
        try {
            lru(false);
            lru(true);
            require(RegionHeader.stats().contains("reboundWrites=2 guardFailures=0"));
            stale(false, false);
            stale(true, false);
            stale(true, true);
            concurrent();
            require(RegionHeader.stats().endsWith("guardFailures=3"));
        } finally { RegionFileCache.clearRegionFileReferences(); }
        System.out.println("PASS: cached streams, eviction, replacement, negative slots, stale writes and concurrent reads");
    }
}
