package nut.test;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Repeatedly empty real PersonalSpace worlds, load fresh instances and check each edit. */
final class CycleProbe implements Runnable {
    private final JavaPlugin plugin;
    private final int count;
    private final int machines;
    private final UUID[] ids;
    private int lap;
    private int loading;
    private int ticks;
    private long start, last, peak;
    private boolean releasing;

    CycleProbe(JavaPlugin plugin, int count, int machines) {
        this.plugin = plugin;
        this.count = count;
        this.machines = machines;
        this.ids = new UUID[count];
    }

    private static String name(int i) { return "PERSONAL_DIM_" + (1100 + i); }

    boolean releasing(World world) {
        if (releasing) for (UUID id : ids) if (world.getUID().equals(id)) return true;
        return false;
    }

    private void inventory(World world, int i, boolean edit) {
        if (!ids[i].equals(world.getUID())) throw new IllegalStateException("wrong world " + i);
        Inventory slots = ((Chest) world.getBlockAt(4, 90, 4).getState()).getBlockInventory();
        int original = (i + 1) % 61 + 1;
        int expected = original + ((edit ? lap - 1 : lap) & 1);
        ItemStack item = slots.getItem(7);
        if (item == null || item.getType() != Material.DIAMOND || item.getAmount() != expected)
            throw new IllegalStateException("wrong cycle inventory " + i);
        if (edit) slots.setItem(7, new ItemStack(Material.DIAMOND, original + (lap & 1)));
    }

    void begin() {
        ++lap;
        ticks = 0;
        peak = 0;
        releasing = true;
        for (int i = 0; i < count; ++i) {
            World world = Bukkit.getWorld(name(i));
            if (lap == 1) ids[i] = world.getUID();
            inventory(world, i, true);
            for (Chunk chunk : world.getLoadedChunks()) {
                if (!world.unloadChunkRequest(chunk.getX(), chunk.getZ()))
                    throw new IllegalStateException("chunk in use, world " + i);
            }
        }
        plugin.getLogger().info("NutProbe cycleStart lap=" + lap + " worlds=" + count);
        start = last = System.nanoTime();
        Bukkit.getScheduler().runTaskLater(plugin, this, 1L);
    }

    @Override public void run() {
        try {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread world access");
            if (releasing) {
                long now = System.nanoTime();
                peak = Math.max(peak, now - last);
                last = now;
                ++ticks;
                for (int i = 0; i < count; ++i) {
                    if (Bukkit.getWorld(name(i)) == null) continue;
                    if (ticks > 1400) throw new IllegalStateException("world still loaded " + i);
                    Bukkit.getScheduler().runTaskLater(plugin, this, 1L);
                    return;
                }
                plugin.getLogger().info("NutProbe cycleReleased lap=" + lap + " ticks=" + ticks + " maxGapMs="
                        + peak / 1e6 + " wallMs=" + (now - start) / 1e6);
                releasing = false;
                loading = 0;
            } else if (loading < count) {
                Class.forName("net.minecraftforge.common.DimensionManager")
                        .getMethod("initDimension", int.class).invoke(null, 1100 + loading);
                inventory(Bukkit.getWorld(name(loading)), loading, false);
                ++loading;
            } else {
                if (machines > 0) plugin.getLogger().info("NutProbe cycleGT "
                        + new MachineProbe(machines, count).check(false, true, 0));
                if (lap == 2) plugin.getLogger().info("NutProbe cycleComplete worlds=" + count);
                else begin();
                return;
            }
            Bukkit.getScheduler().runTaskLater(plugin, this, 1L);
        } catch (Throwable t) {
            plugin.getLogger().severe("NutProbe FAILED cycle " + t);
            t.printStackTrace();
        }
    }
}
