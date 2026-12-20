package org.bukkit.craftbukkit.v1_7_R4.block;

import io.github.crucible.nut.TickTrial;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldServerMulti;
import org.bukkit.Bukkit;
import org.bukkit.inventory.InventoryHolder;

/** Use a freshly obtained vanilla holder for one transfer. Never cache it. */
public final class HopperOwners {
    private static final boolean FIXED = Boolean.getBoolean("nut.hopperOwners");
    private static final boolean OBSERVE = Boolean.getBoolean("nut.lab.watchMoves");
    private static long chests;

    private HopperOwners() {}

    // Called only between the original positive null check and getInventory.
    // Unknown inventories can run arbitrary code in either owner lookup.
    public static boolean useFirst(IInventory source, InventoryHolder first) {
        if (TickTrial.enabled("hopperOwners", FIXED) && matches(source, first)) {
            if (OBSERVE) ++chests;
            return true;
        }
        return false;
    }

    private static boolean matches(IInventory source, InventoryHolder first) {
        if (source.getClass() != TileEntityChest.class || first.getClass() != CraftChest.class
                || !((CraftChest) first).wraps(source)) return false;
        TileEntity tile = (TileEntity) source;
        World world = tile.worldObj;
        return world != null && (world.getClass() == WorldServer.class || world.getClass() == WorldServerMulti.class)
                && Bukkit.isPrimaryThread() && !tile.isInvalid();
    }

    public static String stats() {
        return "chestOwners=" + chests;
    }
}
