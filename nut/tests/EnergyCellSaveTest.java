package io.github.crucible.nut;

import java.util.HashMap;
import java.util.Map;

/** The positive case with real energy cells is exercised by the pack lab. */
public final class EnergyCellSaveTest {
    public static void main(String[] args) {
        String prefix = "appeng.tile.networking.Tile";
        if (!EnergyCellSave.isCell(prefix + "EnergyCell") || !EnergyCellSave.isCell(prefix + "DenseEnergyCell")
                || EnergyCellSave.isCell(prefix + "CreativeEnergyCell") || EnergyCellSave.isCell("TileEnergyCell")
                || EnergyCellSave.isCell(prefix + "DenseEnergyCell$Child") || EnergyCellSave.isCell(null))
            throw new AssertionError("finite energy cell class names");
        Map<Integer, Object> tiles = new HashMap<>();
        if (EnergyCellSave.ENABLED || EnergyCellSave.containsCell(null) || EnergyCellSave.containsCell(tiles))
            throw new AssertionError("unexpected default or empty map");
        tiles.put(0, null);
        tiles.put(1, new Object() {
            @Override public String toString() { throw new AssertionError("must not query tiles"); }
        });
        if (EnergyCellSave.containsCell(tiles) || tiles.size() != 2)
            throw new AssertionError("unrelated tile");
        System.out.println("PASS: optional full-save check, finite storage names only, unrelated chunks unchanged");
    }
}
