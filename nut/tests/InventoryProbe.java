package nut.test;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Lab only. Only changes the synthetic world's chest on the first boot. */
public final class InventoryProbe extends JavaPlugin implements Listener, Runnable {
    private final Set<String> names = new HashSet<>();
    private final Set<World> unloading = new HashSet<>();
    private int count;
    private int rounds;
    private boolean ready;
    private final int worlds = Integer.getInteger("nut.lab.dimensions", 0);
    private final boolean compact = Boolean.getBoolean("nut.lab.compact");

    @Override public void onEnable() {
        try {
            File root = new File(".").getCanonicalFile();
            if (!root.getName().startsWith("nut-pack-") || !new File(root, ".isolated").isFile()
                    || !root.getPath().equals(System.getProperty("nut.lab.root"))
                    || !Bukkit.getIp().equals("127.0.0.1") || Bukkit.getPort() != 35978)
                throw new IllegalStateException("InventoryProbe requires an isolated pack_lab.py world");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskLater(this, this, 20L);
    }

    private void inventory(World world, int number, boolean seed) {
        Block marker = world.getBlockAt(4, 90, 4);
        if (seed) {
            if (marker.getType() != Material.AIR) throw new IllegalStateException("Unexpected lab block " + marker);
            marker.setType(Material.CHEST);
        }
        if (marker.getType() != Material.CHEST) throw new IllegalStateException("Missing marker " + world.getName());
        Inventory slots = ((Chest) marker.getState()).getBlockInventory();
        int amount = number % 61 + 1;
        if (seed) slots.setItem(7, new ItemStack(Material.DIAMOND, amount));
        ItemStack item = slots.getItem(7);
        if (item == null || item.getType() != Material.DIAMOND || item.getAmount() != amount)
            throw new IllegalStateException("Marker mismatch " + world.getName());
        for (int i = 0; i < slots.getSize(); i++) {
            if (i != 7 && slots.getItem(i) != null) throw new IllegalStateException("Extra item " + i);
        }
    }

    private void check(boolean seed) throws Exception {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread world access");
        inventory(Bukkit.getWorlds().get(0), 0, seed);
        for (int i = 0; i < worlds; i++) {
            String name = "PERSONAL_DIM_" + (1100 + i);
            World w = Bukkit.getWorld(name);
            if (w == null && !ready) {
                Class.forName("net.minecraftforge.common.DimensionManager")
                        .getMethod("initDimension", int.class).invoke(null, 1100 + i);
                w = Bukkit.getWorld(name);
            }
            if (w == null) throw new IllegalStateException("Missing test world " + name);
            if (!ready && !compact) w.setKeepSpawnInMemory(true);
            inventory(w, i + 1, seed);
        }
    }

    @EventHandler public void keepMarker(ChunkUnloadEvent event) {
        // Avoid loading a 25 x 25 spawn square in each of hundreds of test dimensions.
        if (compact && event.getChunk().getX() == 0 && event.getChunk().getZ() == 0
                && event.getWorld().getName().startsWith("PERSONAL_DIM_")) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true) public void unload(WorldUnloadEvent event) {
        unloading.add(event.getWorld());
    }

    @EventHandler public void save(WorldSaveEvent event) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("off-thread event");
        if (unloading.remove(event.getWorld())) {
            getLogger().info("NutProbe unloadSave=" + event.getWorld().getName());
            return;
        }
        if (!ready) return;
        names.add(event.getWorld().getName());
        if (++count == 1) Bukkit.getScheduler().runTask(this, this);
    }

    @Override public void run() {
        try {
            boolean seed = !ready && Boolean.getBoolean("nut.lab.seed");
            check(seed);
            if (!ready) {
                ready = true;
                getLogger().info("NutProbe ready seed=" + seed + " inventories=" + (worlds + 1));
            } else {
                // Individual unloads also issue a save event. Only a bulk round includes the overworld.
                if (names.contains(Bukkit.getWorlds().get(0).getName())) {
                    getLogger().info("NutProbe round=" + (++rounds) + " events=" + count + " unique=" + names.size());
                } else {
                    getLogger().info("NutProbe unload events=" + count + " unique=" + names.size());
                }
                count = 0;
                names.clear();
            }
        } catch (Throwable t) {
            getLogger().severe("NutProbe FAILED " + t);
            t.printStackTrace();
        }
    }
}
