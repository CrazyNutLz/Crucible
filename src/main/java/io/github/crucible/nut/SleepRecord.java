package io.github.crucible.nut;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import java.security.*;

/** Recovery hints, never authority to issue tickets. V1 passive records remain readable. */
final class SleepRecord {
    private static final int V1=0x4e535001, V2=0x4e535002;
    static final int LIMIT=512;
    final Set<Anchor> anchors;
    final boolean su;
    final byte[] tickets;

    SleepRecord(Set<Anchor> anchors, boolean su, byte[] tickets) {
        this.anchors=anchors;
        this.su=su;
        this.tickets=tickets;
    }

    static final class Anchor {
        final int x,y,z;
        final boolean world;
        Anchor(int x,int y,int z) { this(x,y,z,false); }
        Anchor(int x,int y,int z,boolean world) {
            if (y<0 || y>255 || Math.abs((long)x)>=30000000L || Math.abs((long)z)>=30000000L)
                throw new IllegalArgumentException("Invalid anchor");
            this.x=x; this.y=y; this.z=z; this.world=world;
        }
        public boolean equals(Object obj) {
            if (!(obj instanceof Anchor)) return false;
            Anchor a=(Anchor)obj;
            return x==a.x && y==a.y && z==a.z && world==a.world;
        }
        public int hashCode() { return (x*31+y)*31+z; }
    }

    private static byte[] fingerprint(Path marker) throws IOException {
        Path data=marker.resolveSibling("forcedchunks.dat");
        if (!Files.isRegularFile(data,LinkOption.NOFOLLOW_LINKS) || Files.size(data)>16777216)
            throw new IOException("Missing or oversized tickets");
        try { return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(data)); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
    }

    static void write(Path path,int id,Set<Anchor> anchors) throws IOException {
        write(path,id,anchors,false);
    }
    static void write(Path path,int id,Set<Anchor> anchors,boolean su) throws IOException {
        if ((!su && anchors.isEmpty()) || anchors.size()>LIMIT || Files.exists(path,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid or outstanding recovery record");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(bytes);
        data.writeInt(V2); data.writeInt(id); data.writeInt(anchors.size()); data.writeBoolean(su);
        data.write(fingerprint(path));
        for (Anchor a:anchors) { data.writeInt(a.x); data.writeInt(a.y); data.writeInt(a.z); data.writeBoolean(a.world); }
        CRC32 crc=new CRC32();
        crc.update(bytes.toByteArray());
        data.writeLong(crc.getValue());
        Path tmp=Files.createTempFile(path.getParent(),".nut-recovery-",".tmp");
        try {
            try (FileOutputStream out=new FileOutputStream(tmp.toFile())) {
                out.write(bytes.toByteArray()); out.getFD().sync();
            }
            Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    static SleepRecord load(Path path,int id) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)>53+13*LIMIT)
            throw new IOException("Invalid recovery file");
        byte[] bytes=Files.readAllBytes(path);
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes));
        int version=in.readInt();
        if ((version!=V2 && version!=V1) || in.readInt()!=id) throw new IOException("Wrong world");
        int n=in.readInt();
        boolean modern=version==V2, su=modern && in.readBoolean();
        if (n<(su?0:1) || n>LIMIT || bytes.length!=(modern?53+13*n:20+12*n)) throw new IOException("Invalid length");
        byte[] proof=null;
        if (modern) {
            proof=new byte[32]; in.readFully(proof);
            if (!Arrays.equals(proof,fingerprint(path))) throw new IOException("Ticket file changed");
        }
        CRC32 crc=new CRC32();
        crc.update(bytes,0,bytes.length-8);
        Set<Anchor> result=new HashSet<>();
        for (int i=0;i<n;i++) result.add(new Anchor(in.readInt(),in.readInt(),in.readInt(),modern && in.readBoolean()));
        if (result.size()!=n || in.readLong()!=crc.getValue()) throw new IOException("Damaged record");
        return new SleepRecord(result,su,proof);
    }
    static Set<Anchor> read(Path path,int id) throws IOException { return load(path,id).anchors; }
}