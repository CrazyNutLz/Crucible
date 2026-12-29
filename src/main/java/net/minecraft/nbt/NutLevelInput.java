package net.minecraft.nbt;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/**
 * One previously decoded FML.ItemData payload, never a world or a live tag.
 * Only SaveHandler's unlimited level reader opts in. No file identity, digest,
 * registry state or timestamp is sufficient to accept an image.
 */
public final class NutLevelInput extends DataInputStream {
    private static final boolean ENABLED = Boolean.getBoolean("nut.readRegistry");
    private static final int LIMIT = 2 * 1024 * 1024;
    private static final AtomicLong HITS = new AtomicLong();
    private static volatile Record known;

    private final Pages pages;
    private boolean inFml, considered;
    private Record learned;

    private NutLevelInput(Pages pages) {
        super(pages);
        this.pages = pages;
    }

    public static NBTTagCompound readLevel(File file) throws IOException {
        if (!ENABLED) return CompressedStreamTools.readCompressed(new FileInputStream(file));
        NutLevelInput input;
        NBTTagCompound result;
        try (FileInputStream raw = new FileInputStream(file);
             NutLevelInput level = new NutLevelInput(new Pages(new GZIPInputStream(raw, 32768)))) {
            input = level;
            result = CompressedStreamTools.func_152456_a(level, NBTSizeTracker.field_152451_a);
        }
        // A failed parse or close must not publish a candidate. A racing
        // reader can observe either complete image; both require byte equality.
        if (known == null && input.learned != null) known = input.learned;
        return result;
    }

    static long hits() { return HITS.get(); }

    // Cauldron only forwards the primary world to WorldAccessContainers.
    // Restore the ordinary backing even for mods that inspect it directly.
    public static void beforeLoadCallbacks(NBTTagCompound root) {
        if (!ENABLED || root == null) return;
        NBTBase fml = root.getTag("FML");
        if (!(fml instanceof NBTTagCompound)) return;
        NBTBase items = ((NBTTagCompound) fml).getTag("ItemData");
        if (items instanceof NBTTagList) ((NBTTagList) items).nutBeforeLoad();
    }

    NBTBase readField(NBTBase tag, String name, int depth, NBTSizeTracker tracker) throws IOException {
        if (depth == 1 && "FML".equals(name) && tag instanceof NBTTagCompound) {
            inFml = true;
            try {
                tag.func_152446_a(this, depth, tracker);
            } finally {
                inFml = false;
            }
            return tag;
        }
        if (!inFml || considered || depth != 2 || !"ItemData".equals(name)
                || tracker != NBTSizeTracker.field_152451_a || !(tag instanceof NBTTagList)) {
            tag.func_152446_a(this, depth, tracker);
            return tag;
        }
        considered = true;
        Record image = known;
        if (image == null) {
            pages.mark(LIMIT);
            tag.func_152446_a(this, depth, tracker);
            NBTTagList list = (NBTTagList) tag;
            int count = list.tagCount();
            if (list.func_150303_d() == 10 && count >= 1024 && count <= 65536) {
                byte[] wire = pages.capture();
                if (wire != null && registry(wire, count)) learned = new Record(wire, count);
            }
            pages.mark(0);
            return tag;
        }
        int same = pages.match(image.bytes);
        if (same == image.bytes.length) {
            long n = HITS.incrementAndGet();
            if (n == 1 || n == 256) {
                System.out.println("[NutRead] identical ItemData lists=" + n + " bytesPerList=" + same);
            }
            return image.list.newList();
        }
        // The mismatching byte is still in pages. Reconstruct exactly the
        // consumed prefix without seeking or reopening a possibly changed file.
        if (same != 0) in = new SequenceInputStream(new ByteArrayInputStream(image.bytes, 0, same), pages);
        tag.func_152446_a(this, depth, tracker);
        return tag;
    }

    private static final class Record {
        final byte[] bytes;
        final NutItemData.Image list;
        Record(byte[] bytes, int count) {
            this.bytes = bytes;
            this.list = new NutItemData.Image(bytes, count);
        }
    }

    // The ordinary reader has already validated the complete NBT and modified
    // UTF. Only retain the simple, bounded pair layout, in either field order.
    private static boolean registry(byte[] a, int count) {
        if (a.length < 5 || a[0] != 10) return false;
        int p = 5;
        for (int i = 0; i < count; i++) {
            boolean k = false, v = false;
            for (int j = 0; j < 2; j++) {
                if (p > a.length - 6 || a[p+1] != 0 || a[p+2] != 1) return false;
                if (!k && a[p] == 8 && a[p+3] == 'K') {
                    int length = (a[p+4] & 255) << 8 | (a[p+5] & 255);
                    if (length == 0 || length > 1024) return false;
                    p += 6 + length;
                    k = true;
                } else if (!v && a[p] == 3 && a[p+3] == 'V') {
                    p += 8;
                    v = true;
                } else return false;
            }
            if (p >= a.length || a[p++] != 0) return false;
        }
        return p == a.length;
    }

    private static final class Pages extends BufferedInputStream {
        Pages(InputStream input) { super(input); }

        byte[] capture() {
            if (markpos < 0 || pos < markpos || pos - markpos > LIMIT) return null;
            return Arrays.copyOfRange(buf, markpos, pos);
        }

        // Only this reader owns the stream. Inspect already buffered bytes;
        // refill through the normal stream and never advance past a mismatch.
        int match(byte[] expected) throws IOException {
            int offset = 0;
            while (offset < expected.length) {
                if (pos == count) {
                    if (super.read() < 0) break;
                    --pos;
                }
                int end = Math.min(count, pos + expected.length - offset);
                while (pos < end) {
                    if (buf[pos] != expected[offset]) return offset;
                    ++pos;
                    ++offset;
                }
            }
            return offset;
        }
    }
}
