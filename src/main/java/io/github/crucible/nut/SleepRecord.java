package io.github.crucible.nut;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;

/** Recovery hints, never a source of authority to issue tickets. */
final class SleepRecord {
    private static final int MAGIC = 0x4e535001;
    static final int LIMIT = 64;
    static final class Anchor {
        final int x, y, z;
        Anchor(int x, int y, int z) {
            if (y < 0 || y > 255 || Math.abs((long)x) >= 30000000L || Math.abs((long)z) >= 30000000L)
                throw new IllegalArgumentException("Invalid anchor");
            this.x=x; this.y=y; this.z=z;
        }
        public boolean equals(Object obj) {
            if (!(obj instanceof Anchor)) return false;
            Anchor a=(Anchor)obj;
            return x==a.x && y==a.y && z==a.z;
        }
        public int hashCode() { return (x * 31 + y) * 31 + z; }
    }

    static void write(Path path, int id, Set<Anchor> anchors) throws IOException {
        if (anchors.isEmpty() || anchors.size() > LIMIT || Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid or outstanding recovery record");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeInt(MAGIC); data.writeInt(id); data.writeInt(anchors.size());
        for (Anchor a : anchors) { data.writeInt(a.x); data.writeInt(a.y); data.writeInt(a.z); }
        CRC32 crc = new CRC32();
        crc.update(bytes.toByteArray());
        data.writeLong(crc.getValue());
        Path tmp = Files.createTempFile(path.getParent(), ".nut-recovery-", ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp.toFile())) {
                out.write(bytes.toByteArray());
                out.getFD().sync();
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    static Set<Anchor> read(Path path, int id) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 20+12*LIMIT)
            throw new IOException("Invalid recovery file");
        byte[] bytes = Files.readAllBytes(path);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt()!=MAGIC || in.readInt()!=id) throw new IOException("Wrong world");
        int n=in.readInt();
        if (n < 1 || n > LIMIT || bytes.length != 20+12*n) throw new IOException("Invalid length");
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, bytes.length-8);
        Set<Anchor> result = new HashSet<>();
        for (int i=0; i<n; i++) result.add(new Anchor(in.readInt(),in.readInt(),in.readInt()));
        if (result.size()!=n || in.readLong()!=crc.getValue()) throw new IOException("Damaged record");
        return result;
    }
}