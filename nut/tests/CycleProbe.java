package nut.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
    private final long[] reloadNs;
    private final String[] tracked;
    private int remaining, maxRemoved;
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
        this.reloadNs = new long[count];
        this.tracked = new String[count];
        for (int i = 0; i < count; ++i) tracked[i] = name(i);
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
        remaining = count;
        maxRemoved = 0;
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

    // Validation only. This extra flush and copying take place after the
    // timed release, while all tested worlds are absent and before hotload.
    // Never open rotating files from a polling process.
    private void snapshot() throws Exception {
        World level = Bukkit.getWorlds().get(0);
        Object handle = level.getClass().getMethod("getHandle").invoke(level);
        handle.getClass().getMethod("func_73041_k").invoke(handle);
        Path root = Paths.get(System.getProperty("nut.lab.root")).toRealPath();
        if (!root.getFileName().toString().startsWith("nut-pack-") || !Files.isRegularFile(root.resolve(".isolated")))
            throw new IllegalStateException("unexpected snapshot directory");
        Path target = Files.createDirectory(root.resolve("cycle-" + lap));
        String[] files = {"level.dat", "level.dat_old", "uid.dat", "region/r.0.0.mca"};
        for (int i = 0; i < count; ++i) {
            if (Bukkit.getWorld(name(i)) != null) throw new IllegalStateException("world reactivated early");
            Path original = root.resolve("World").resolve(name(i));
            Path output = Files.createDirectory(target.resolve(name(i)));
            for (String file : files) {
                Path input = original.resolve(file);
                if (!input.toRealPath().equals(input)) throw new IllegalStateException("invalid test path " + input);
                Files.copy(input, output.resolve(input.getFileName()));
            }
        }
        plugin.getLogger().info("NutProbe cycleSnapshot lap=" + lap + " worlds=" + count);
    }

    @Override public void run() {
        try {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread world access");
            if (releasing) {
                long now = System.nanoTime();
                peak = Math.max(peak, now - last);
                last = now;
                ++ticks;
                int present = 0;
                for (String id : tracked) if (Bukkit.getWorld(id) != null) ++present;
                if (present > remaining) throw new IllegalStateException("world reappeared during release");
                maxRemoved = Math.max(maxRemoved, remaining - present);
                remaining = present;
                if (present > 0) {
                    if (ticks > 1400) throw new IllegalStateException("worlds still loaded " + present);
                    Bukkit.getScheduler().runTaskLater(plugin, this, 1L);
                    return;
                }
                plugin.getLogger().info("NutProbe cycleReleased lap=" + lap + " ticks=" + ticks + " maxGapMs="
                        + peak / 1e6 + " wallMs=" + (now - start) / 1e6 + " maxRemoved=" + maxRemoved);
                if (Boolean.getBoolean("nut.lab.cycleSnapshots")) snapshot();
                releasing = false;
                loading = 0;
                plugin.getLogger().info("NutProbe reloadStart lap=" + lap + InventoryProbe.regionStats());
            } else if (loading < count) {
                long before = System.nanoTime();
                Class.forName("net.minecraftforge.common.DimensionManager")
                        .getMethod("initDimension", int.class).invoke(null, 1100 + loading);
                inventory(Bukkit.getWorld(name(loading)), loading, false);
                reloadNs[loading++] = System.nanoTime() - before;
            } else {
                long total = 0;
                for (long n : reloadNs) total += n;
                java.util.Arrays.sort(reloadNs);
                plugin.getLogger().info("NutProbe reloaded lap=" + lap + " worlds=" + count + " totalNs=" + total
                        + " medianNs=" + (reloadNs[(count - 1) / 2] + reloadNs[count / 2]) / 2
                        + " p95Ns=" + reloadNs[(count * 95 - 1) / 100] + " maxNs=" + reloadNs[count - 1]
                        + InventoryProbe.regionStats());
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
