package io.github.crucible.nut;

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
import java.util.List;
import java.util.Map;

/**
 * One silent save pass or a matched unload group. Read each source value once
 * in vanilla order for each world. Never retain a mod instance or fluid.
 */
public final class SaveLists {
    private final Rows mods = new Rows(true);
    private final Rows fluids = new Rows(false);

    public NBTTagList mods(List<ModContainer> active) {
        ArrayList<String> values = new ArrayList<>(active.size() * 2);
        for (ModContainer mod : active) {
            values.add(checked(mod.getModId()));
            values.add(checked(mod.getVersion()));
        }
        return mods.encode(values);
    }

    public NBTTagList fluids(Map<String, Fluid> active) {
        ArrayList<String> values = new ArrayList<>(active.size());
        for (Map.Entry<String, Fluid> entry : active.entrySet())
            values.add(checked(FluidRegistry.getDefaultFluidName(entry.getValue())));
        return fluids.encode(values);
    }

    // Same failure as NBTTagString, before the next getter is evaluated.
    private static String checked(String value) {
        if (value == null) throw new IllegalArgumentException("Empty string not allowed");
        return value;
    }

    public String stats() {
        return " modListHits=" + mods.hits + " fluidListHits=" + fluids.hits
                + " listChanges=" + (mods.changes + fluids.changes);
    }

    static final class Rows {
        final boolean compound;
        private List<String> expected;
        private NutItemData.Image packed;
        private boolean attempted;
        private int hits, changes;

        Rows(boolean compound) {
            this.compound = compound;
        }

        NBTTagList encode(List<String> values) {
            if (packed != null) {
                if (expected.equals(values)) {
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
