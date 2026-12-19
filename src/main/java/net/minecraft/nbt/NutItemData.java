package net.minecraft.nbt;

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
 * Private backing for a single world's FML.ItemData. A save pass shares only
 * the bytes produced by vanilla NBT, never a mutable list, compound or tag.
 * The first access to an element (including through an iterator) detaches the
 * entire list. An edit through a returned compound must affect later writes.
 */
public final class NutItemData extends AbstractList<NBTBase> {
    public static final class Image {
        private final byte[] bytes;
        private final int size;

        public Image(NBTTagList source) throws IOException {
            if (source.tagCount() == 0 || source.func_150303_d() != 10)
                throw new IllegalArgumentException("Expected a nonempty FML item list");
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            source.write(new DataOutputStream(buffer));
            bytes = buffer.toByteArray();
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

    boolean writePacked(DataOutput out) throws IOException {
        if (editable != null || out.getClass() != DataOutputStream.class) return false;
        out.write(image.bytes);
        return true;
    }

    private List<NBTBase> list() {
        List<NBTBase> result = editable;
        return result == null ? detach() : result;
    }

    private synchronized List<NBTBase> detach() {
        if (editable == null) {
            NBTTagList decoded = new NBTTagList();
            try {
                decoded.func_152446_a(new DataInputStream(new ByteArrayInputStream(image.bytes)), 0,
                        NBTSizeTracker.field_152451_a);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot decode in-memory FML item list", e);
            }
            ArrayList<NBTBase> result = new ArrayList<>(image.size);
            for (int i = 0; i < image.size; ++i) result.add(decoded.getCompoundTagAt(i));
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
