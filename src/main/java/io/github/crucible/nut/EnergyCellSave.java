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

    // Mark only the added serialization call. A mod exception here must not
    // replace a previously clean chunk with an incomplete entity list.
    private static final ThreadLocal<Object> EXTRA = new ThreadLocal<>();

    public static final class Scope implements AutoCloseable {
        private final Object previous = EXTRA.get();

        public Scope(Object chunk) { EXTRA.set(chunk); }

        @Override public void close() {
            if (previous == null) EXTRA.remove();
            else EXTRA.set(previous);
        }
    }

    public static void rejectPartial(Object chunk, Exception failure) {
        if (chunk != null && EXTRA.get() == chunk)
            throw new IllegalStateException("Refusing incomplete supplemental chunk save", failure);
    }

    public static boolean containsCell(Map<?, ?> tiles) {
        if (tiles == null || tiles.isEmpty()) return false;
        for (Object tile : tiles.values()) {
            if (tile != null && isCell(tile.getClass().getName())) return true;
        }
        return false;
    }

    // GT machines can advance a long recipe without marking a chunk dirty.
    // Do not load GT classes, inspect inventories, call MOD methods or retain
    // references. The caller restricts this extra check to the final save.
    public static boolean containsGtMachine(Map<?, ?> tiles) {
        if (tiles == null || tiles.isEmpty()) return false;
        for (Object tile : tiles.values()) {
            if (tile != null && "gregtech.api.metatileentity.BaseMetaTileEntity".equals(tile.getClass().getName()))
                return true;
        }
        return false;
    }

    static boolean isCell(String name) {
        return "appeng.tile.networking.TileDenseEnergyCell".equals(name)
                || "appeng.tile.networking.TileEnergyCell".equals(name);
    }
}
