package io.github.crucible.nut;

import java.util.Map;

/**
 * Opt-in full-save fallback for AE2's finite energy stores. Charge can change
 * without a block-state transition or a dirty chunk. Keep the existing chunk
 * writer, events, disabled-world checks and unload path. Never load a chunk or
 * query a mod for energy, and never cache a tile across a grid change.
 */
public final class EnergyCellSave {
    public static final boolean ENABLED = Boolean.getBoolean("nut.saveEnergyCells");

    private EnergyCellSave() {}

    public static boolean containsCell(Map<?, ?> tiles) {
        if (tiles == null || tiles.isEmpty()) return false;
        for (Object tile : tiles.values()) {
            if (tile != null && isCell(tile.getClass().getName())) return true;
        }
        return false;
    }

    static boolean isCell(String name) {
        return "appeng.tile.networking.TileDenseEnergyCell".equals(name)
                || "appeng.tile.networking.TileEnergyCell".equals(name);
    }
}
