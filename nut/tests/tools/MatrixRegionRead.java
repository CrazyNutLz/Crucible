import io.github.crucible.nut.RegionHeader;
import net.minecraft.world.chunk.storage.RegionFile;

import java.io.DataInputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;

/** Offline reader only. Run inside a generated scratch directory with disposable copies. */
public final class MatrixRegionRead {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("isolated replay failed");
    }

    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]);
        Path dir = Paths.get("").toAbsolutePath();
        check(dir.equals(dir.toRealPath()) && dir.getFileName().toString().startsWith("nut-replay-"));
        Path guard = dir.resolve(".synthetic");
        check(!Files.isSymbolicLink(guard) && Files.readAllLines(guard).get(0).equals("disposable-regions"));
        check(count > 0 && count <= 4096 && RegionHeader.BULK == Boolean.parseBoolean(args[1]));
        Field stamps = RegionFile.class.getDeclaredField("chunkTimestamps");
        stamps.setAccessible(true);
        MessageDigest result = MessageDigest.getInstance("SHA-256");
        MessageDigest content = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        long elapsed = 0, total = 0;
        int chunks = 0;
        ByteBuffer header = ByteBuffer.allocate(8192);
        for (int n = 0; n < count; ++n) {
            Path path = dir.resolve(n + ".mca");
            check(path.equals(path.toRealPath()) && Files.isRegularFile(path) && Files.size(path) >= 8192);
            long start = System.nanoTime();
            RegionFile file = new RegionFile(path.toFile());
            elapsed += System.nanoTime() - start;
            try {
                int[] times = (int[]) stamps.get(file);
                header.clear();
                for (int j = 0; j < 1024; ++j) header.putInt(file.getOffset(j & 31, j >>> 5));
                for (int time : times) header.putInt(time);
                check(!header.hasRemaining());
                result.update(header.array());
                for (int j = 0; j < 1024; ++j) {
                    if (file.getOffset(j & 31, j >>> 5) == 0) continue;
                    int length = 0;
                    try (DataInputStream in = file.getChunkDataInputStream(j & 31, j >>> 5)) {
                        check(in != null);
                        for (int k; (k = in.read(buf)) >= 0;) {
                            length += k;
                            check(k > 0 && length <= 32 * 1024 * 1024);
                            content.update(buf, 0, k);
                        }
                    }
                    check(length > 0);
                    result.update(ByteBuffer.allocate(8).putInt(j).putInt(length).array());
                    result.update(content.digest());
                    ++chunks;
                    total += length;
                }
            } finally { file.close(); }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : result.digest()) hex.append(String.format("%02x", b & 255));
        check(hex.toString().equals(args[2]));
        System.out.println("PASS regions=" + count + " chunks=" + chunks + " bytes=" + total +
                " bulk=" + RegionHeader.BULK + " openNs=" + elapsed + " digest=" + hex);
    }
}
