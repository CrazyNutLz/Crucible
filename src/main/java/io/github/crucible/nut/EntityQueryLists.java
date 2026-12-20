package io.github.crucible.nut;

import java.util.ArrayList;
import net.minecraft.command.IEntitySelector;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.util.AxisAlignedBB;

/**
 * Thermos reserves 30 or 40 references even for an empty one-block hopper
 * search. Defer the backing array for these two search shapes. Each call
 * still owns a plain, growable ArrayList, including a miss or a nested query.
 */
public final class EntityQueryLists {
    private static final boolean FIXED = Boolean.getBoolean("nut.smallEntityQueries");

    private EntityQueryLists() {}

    private static boolean block(AxisAlignedBB box) {
        return box != null && box.maxX - box.minX == 1.0 && box.maxY - box.minY == 1.0
                && box.maxZ - box.minZ == 1.0;
    }

    public static boolean inventory(Entity excluded, AxisAlignedBB box, IEntitySelector selector) {
        return TickTrial.enabled("smallEntityQueries", FIXED) && excluded == null
                && selector != null && selector == IEntitySelector.selectInventories && block(box);
    }

    // Chunk also calls ensureCapacity(30). Suppress that hint only for the
    // exact result currently being filled by World, never for a caller-owned
    // list or an ArrayList subclass. Keep the original virtual chunk call.
    private static final ThreadLocal<ArrayList<?>> CURRENT = FIXED || TickTrial.testing("smallEntityQueries")
            ? new ThreadLocal<ArrayList<?>>() : null;

    public static ArrayList<?> enter(ArrayList<?> result) {
        ArrayList<?> previous = CURRENT.get();
        CURRENT.set(result);
        return previous;
    }

    public static void restore(ArrayList<?> previous) {
        // Keep only an empty ThreadLocal slot after the outermost query.
        CURRENT.set(previous);
    }

    public static boolean defer(Object result) {
        return CURRENT != null && result != null && result == CURRENT.get();
    }

    public static ArrayList<Entity> typed(Class<?> type, AxisAlignedBB box, IEntitySelector selector) {
        if (TickTrial.enabled("smallEntityQueries", FIXED) && type == EntityItem.class
                && selector != null && selector == IEntitySelector.selectAnything && block(box))
            return new ArrayList<Entity>();
        return new ArrayList<Entity>(40);
    }
}
