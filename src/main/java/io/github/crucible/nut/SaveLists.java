package io.github.crucible.nut;

import com.google.common.collect.HashBiMap;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.nbt.NutItemData;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * One silent save pass or a matched unload group. Read each source value once
 * in vanilla order for each world. Never retain a mod instance or fluid.
 */
public final class SaveLists {
    private static final boolean STREAM = Boolean.getBoolean("nut.streamSaveLists");
    private boolean valueOrder;
    private int directFluidPasses;
    private final Rows mods = new Rows(true);
    private final Rows fluids = new Rows(false);

    public NBTTagList mods(List<ModContainer> active) {
        if (STREAM && mods.expected != null) {
            Values same = new Values(mods.expected, active.size() * 2);
            for (ModContainer mod : active) {
                same.add(mod.getModId());
                same.add(mod.getVersion());
            }
            return mods.encode(same.finish());
        }
        ArrayList<String> values = new ArrayList<>(active.size() * 2);
        for (ModContainer mod : active) {
            values.add(checked(mod.getModId()));
            values.add(checked(mod.getVersion()));
        }
        return mods.encode(values);
    }

    public NBTTagList fluids(Map<String, Fluid> active) {
        // In the bundled Guava HashBiMap both views use the same Itr.
        // Confirm their order on capture, and never rely on a custom map.
        boolean nativeMap = STREAM && active.getClass() == HashBiMap.class;
        if (nativeMap && valueOrder && fluids.expected != null) {
            Values same = new Values(fluids.expected, active.size());
            for (Fluid fluid : active.values()) same.add(FluidRegistry.getDefaultFluidName(fluid));
            ++directFluidPasses;
            return fluids.encode(same.finish());
        }
        ArrayList<String> values = new ArrayList<>(active.size());
        Iterator<Fluid> order = nativeMap && !fluids.attempted ? active.values().iterator() : null;
        for (Map.Entry<String, Fluid> entry : active.entrySet()) {
            Fluid fluid = entry.getValue();
            if (order != null && (!order.hasNext() || order.next() != fluid)) order = null;
            values.add(checked(FluidRegistry.getDefaultFluidName(fluid)));
        }
        if (STREAM) valueOrder = order != null && !order.hasNext();
        return fluids.encode(values);
    }

    // Same failure as NBTTagString, before the next getter is evaluated.
    private static String checked(String value) {
        if (value == null) throw new IllegalArgumentException("Empty string not allowed");
        return value;
    }

    public String stats() {
        return " modListHits=" + mods.hits + " fluidListHits=" + fluids.hits
                + " listChanges=" + (mods.changes + fluids.changes)
                + (STREAM ? " streamedLists=" + (mods.streamed + fluids.streamed)
                        + " fluidValuePasses=" + directFluidPasses : "");
    }

    /** A local comparison cursor. Materialise on the first different
     * reference, so even an equal replacement is passed through unchanged.
     * No getter is replayed, and a nested save cannot overwrite a cursor. */
    static final class Values {
        private final List<String> expected;
        private ArrayList<String> collected;
        private int index;

        Values(List<String> expected, int capacity) {
            this.expected = expected;
            if (capacity != expected.size()) collected = new ArrayList<>(capacity);
        }

        void add(String value) {
            checked(value);
            if (collected == null && (index == expected.size() || expected.get(index) != value)) {
                collected = new ArrayList<>(expected.size());
                for (int i = 0; i < index; ++i) collected.add(expected.get(i));
            }
            if (collected != null) collected.add(value);
            ++index;
        }

        List<String> finish() {
            if (collected != null) return collected;
            return index == expected.size() ? expected : expected.subList(0, index);
        }
    }

    static final class Rows {
        final boolean compound;
        private List<String> expected;
        private NutItemData.Image packed;
        private boolean attempted;
        private int hits, changes, streamed;

        Rows(boolean compound) {
            this.compound = compound;
        }

        NBTTagList encode(List<String> values) {
            if (packed != null) {
                if (expected.equals(values)) {
                    if (expected == values) ++streamed;
                    ++hits;
                    return packed.newList();
                }
                packed = null;
                expected = null;
                ++changes;
            }
            NBTTagList result = new NBTTagList();
            if (compound) {
                for (int i = 0; i < values.size(); i += 2) {
                    NBTTagCompound mod = new NBTTagCompound();
                    mod.setString("ModId", values.get(i));
                    mod.setString("ModVersion", values.get(i + 1));
                    result.appendTag(mod);
                }
            } else {
                for (String value : values) result.appendTag(new NBTTagString(value));
            }
            if (!attempted && !values.isEmpty()) {
                attempted = true;
                try {
                    packed = new NutItemData.Image(result);
                    expected = new ArrayList<>(values);
                } catch (IOException e) {
                    LogManager.getLogger("NutSave").warn("Cannot pack metadata, keeping normal list serialization", e);
                }
            }
            return result;
        }
    }
}
