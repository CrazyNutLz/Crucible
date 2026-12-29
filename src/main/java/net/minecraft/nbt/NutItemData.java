package net.minecraft.nbt;

import io.github.crucible.nut.ParallelGzip;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

/**
 * Private backing for one world's validated metadata list. A pass shares only
 * the bytes produced by vanilla NBT, never a mutable list, compound or tag.
 * The first access to an element (including through an iterator) detaches the
 * entire list. An edit through a returned compound must affect later writes.
 */
public final class NutItemData extends AbstractList<NBTBase> {
    public static final class Image {
        private final ParallelGzip.Payload payload;
        private final byte[] readImage;
        private final int size;
        private final byte type;

        public Image(NBTTagList source) throws IOException {
            this(source, false);
        }

        // Ownership is transferred by NutLevelInput after a complete ordinary
        // decode. Never submit a read image to the compression worker pool.
        Image(byte[] validated, int count) {
            payload = null;
            readImage = validated;
            type = 10;
            size = count;
        }

        public boolean split() { return payload != null && payload.split(); }

        public Image(NBTTagList source, boolean split) throws IOException {
            readImage = null;
            int id = source.func_150303_d();
            int count = source.tagCount();
            if (count == 0 || (id != 8 && id != 10))
                throw new IllegalArgumentException("Expected a nonempty list of strings or compounds");
            type = (byte) id;
            ByteArrayOutputStream buffer = ParallelGzip.listBuffer(count, id);
            source.write(new DataOutputStream(buffer));
            payload = new ParallelGzip.Payload(buffer, split);
            size = source.tagCount();
        }

        public NBTTagList newList() {
            return NBTTagList.nutItems(new NutItemData(this));
        }
    }

    private final Image image;
    private volatile List<NBTBase> editable;

    private NutItemData(Image image) {
        this.image = image;
    }

    byte type() { return image.type; }

    List<NBTBase> forLoadCallback() {
        return image.readImage == null ? this : list();
    }

    boolean writePacked(DataOutput out) throws IOException {
        return editable == null && image.payload != null && image.payload.writeTo(out);
    }

    private List<NBTBase> list() {
        List<NBTBase> result = editable;
        return result == null ? detach() : result;
    }

    private synchronized List<NBTBase> detach() {
        if (editable == null) {
            NBTTagList decoded = new NBTTagList();
            try {
                DataInputStream input = image.readImage == null ? image.payload.open()
                        : new DataInputStream(new ByteArrayInputStream(image.readImage));
                decoded.func_152446_a(input, 0, NBTSizeTracker.field_152451_a);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot decode packed metadata list", e);
            }
            ArrayList<NBTBase> result = new ArrayList<>(image.size);
            for (int i = 0; i < image.size; ++i) {
                result.add(image.type == 10 ? decoded.getCompoundTagAt(i) : new NBTTagString(decoded.getStringTagAt(i)));
            }
            editable = result;
        }
        return editable;
    }

    @Override public int size() { return editable == null ? image.size : editable.size(); }
    @Override public NBTBase get(int index) { return list().get(index); }
    @Override public NBTBase set(int index, NBTBase element) { return list().set(index, element); }
    @Override public void add(int index, NBTBase element) {
        list().add(index, element);
        ++modCount;
    }
    @Override public NBTBase remove(int index) {
        NBTBase value = list().remove(index);
        ++modCount;
        return value;
    }
}
