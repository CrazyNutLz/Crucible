package nut.test;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.Hopper;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Read-only, test-only observer of chest transfers in the stocked fixture. */
public final class MoveProbe implements Listener {
    private final int worlds, lines, batch;
    private static final int LOADS = Boolean.getBoolean("nut.lab.forkIndustry") ? 2 : 1;
    private final int[] pulls, pushes;
    private int read, written, invalid, observed, emptied, complete;
    private Boolean redirected;
    private String reason = "none";

    MoveProbe(int worlds, int lines) {
        this.worlds = worlds;
        this.lines = lines;
        this.batch = Integer.getInteger("nut.lab.industrialBatch", 4);
        pulls = new int[lines * worlds * LOADS];
        pushes = new int[lines * worlds * LOADS];
    }

    private static void need(boolean ok, String field) {
        if (!ok) throw new IllegalStateException(field);
    }

    private int line(Block hopper, boolean pull) {
        for (int j = 0; j < lines; j++) {
            int x = j % 3 == 0 ? 1 : j % 3 == 1 ? 15 - (j / 3 % 3) : -3;
            int y = 105 + 6 * (j / 15);
            int z = (j % 3 == 2 ? 2 : 1) + 3 * ((j / 3) % 5);
            for (int k = 0; k < LOADS; ++k)
                if (hopper.getX() == x + 3 - k && hopper.getY() == y + (pull ? 1 : -1) && hopper.getZ() == z + k)
                    return j * LOADS + k;
        }
        return -1;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void observe(InventoryMoveItemEvent event) {
        try {
            need(Bukkit.isPrimaryThread(), "thread");
            Inventory initiator = event.getInitiator();
            if (initiator == null) return;
            Object holder = initiator.getHolder();
            if (!(holder instanceof Hopper)) return;
            Block hopper = ((Hopper) holder).getBlock();
            String name = hopper.getWorld().getName();
            if (!name.startsWith("PERSONAL_DIM_")) return;
            int dim = Integer.parseInt(name.substring("PERSONAL_DIM_".length())) - 1100;
            if (dim < 0 || dim >= worlds) return;
            boolean pull = event.getDestination() == initiator;
            int j = line(hopper, pull);
            if (j < 0) return; // the other end faces a furnace
            need(!event.isCancelled() && pull != (event.getSource() == initiator), "direction");
            Inventory chest = pull ? event.getSource() : event.getDestination();
            need(chest != null && chest.getSize() == 27, "size");
            Object candidate = chest.getHolder();
            need(candidate instanceof Chest, "holder");
            Chest owner = (Chest) candidate;
            Block b = owner.getBlock();
            need(b.getWorld() == hopper.getWorld() && b.getX() == hopper.getX() && b.getZ() == hopper.getZ()
                    && b.getY() == hopper.getY() + (pull ? 1 : -1), "position");
            Object handle = chest.getClass().getMethod("getInventory").invoke(chest);
            Inventory block = owner.getBlockInventory();
            need(handle != null && block.getClass().getMethod("getInventory").invoke(block) == handle, "backing");
            ItemStack item = event.getItem(), copy = event.getItem();
            need(item != copy && item.equals(copy) && item.getType() == (pull ? Material.COBBLESTONE : Material.STONE)
                    && item.getDurability() == 0 && item.getAmount() == 1, "item");
            int index = dim * lines * LOADS + j;
            if (pull) {
                ++read;
                ++pulls[index];
            } else {
                ++written;
                ++pushes[index];
                if (CHECK_LINKS) pairedRead(dim);
            }
        } catch (Exception | LinkageError failure) {
            if (++invalid == 1) reason = failure instanceof IllegalStateException
                    ? failure.getMessage() : failure.getClass().getName();
        }
    }

    // Positive control only. Pair neighboring dimensions. On every chest push
    // examine an existing, ticketed chest in the other dimension on this
    // thread. Different signatures by direction detect source/target swaps.
    private static final boolean CHECK_LINKS = Boolean.getBoolean("nut.lab.verifyLinks");

    private void pairedRead(int dim) throws Exception {
        ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
        Class<?> manager = Class.forName("net.minecraftforge.common.DimensionManager", false, loader);
        int target = 1100 + (dim ^ 1);
        Object other = manager.getMethod("getWorld", int.class).invoke(null, target);
        org.bukkit.World paired = Bukkit.getWorld("PERSONAL_DIM_" + target);
        need(paired != null && paired.isChunkLoaded(0, 0)
                && paired.getClass().getMethod("getHandle").invoke(paired) == other, "paired-world");
        Class<?> world = Class.forName("net.minecraft.world.World", false, loader);
        Class<?>[] types = {int.class, int.class, int.class};
        Object[] at = {4, 103, 1};
        java.lang.reflect.Method data = world.getMethod("func_72805_g", types);
        int meta = (Integer) data.invoke(other, at);
        need(0 <= meta && meta <= 15, "paired-data");
        if ((dim & 1) == 0) {
            Object block = world.getMethod("func_147439_a", types).invoke(other, at);
            Object tile = world.getMethod("func_147438_o", types).invoke(other, at);
            need(block != null && block.getClass().getName().equals("net.minecraft.block.BlockChest")
                    && tile != null && tile.getClass().getName().equals("net.minecraft.tileentity.TileEntityChest"),
                    "paired-chest");
        } else {
            need(meta == (Integer) data.invoke(other, at), "paired-data-changed");
        }
    }

    // GTNH 2.9 redirects the pull helper. Require its signature on the
    // running hopper, not just the presence of a mod on disk.
    private static boolean redirectedPull() throws Exception {
        ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
        Class<?> hopper = Class.forName("net.minecraft.tileentity.TileEntityHopper", false, loader);
        int found = 0;
        for (java.lang.reflect.Method method : hopper.getDeclaredMethods()) {
            if (!method.getName().endsWith("hodgepodge$moveFromHopperToInventory")) continue;
            Class<?>[] params = method.getParameterTypes();
            need(java.lang.reflect.Modifier.isStatic(method.getModifiers()) && method.getReturnType() == boolean.class
                    && params.length == 4 && params[0].getName().equals("net.minecraft.tileentity.IHopper")
                    && params[1].getName().equals("net.minecraft.inventory.IInventory")
                    && params[2] == int.class && params[3] == int.class, "unexpected pull redirect");
            ++found;
        }
        need(found <= 1, "multiple pull redirects");
        return found == 1;
    }

    void checkLane(int index, int stock, int delivered) throws Exception {
        if (redirected == null) redirected = redirectedPull();
        need(observed == index && 0 <= stock && stock <= batch && 0 <= delivered && delivered <= batch - stock,
                "move balance");
        if (pulls[index] != (redirected ? 0 : batch - stock) || pushes[index] != delivered) {
            // Diagnostics must not interrupt the regular save and shutdown path.
            if (++invalid == 1) reason = "lane-" + index + "-stock-" + stock + "-delivered-" + delivered
                    + "-pulls-" + pulls[index] + "-pushes-" + pushes[index];
        }
        ++observed;
        emptied += batch - stock;
        if (stock == 0 && delivered == batch) ++complete;
    }

    String report(int round) throws Exception {
        need(observed == pulls.length && redirected != null, "incomplete lane audit");
        String stats;
        try {
            stats = (String) Class.forName(Bukkit.getServer().getClass().getPackage().getName()
                    + ".block.HopperOwners", true, Bukkit.getServer().getClass().getClassLoader())
                    .getMethod("stats").invoke(null);
        } catch (ClassNotFoundException previousCore) {
            if (Boolean.getBoolean("nut.hopperOwners")) throw previousCore;
            stats = "chestOwners=0";
        }
        String result = "NutProbe moves round=" + round + " read=" + read + " written=" + written
                + " complete=" + complete + " invalid=" + invalid + " firstError=" + reason + " " + stats
                + " pullRedirect=" + redirected + " observed=" + observed + " removed=" + emptied;
        observed = emptied = complete = 0;
        return result;
    }
}
