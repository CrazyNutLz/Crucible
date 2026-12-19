package nut.test;

import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Installed exclusively by the guarded isolated plugin. Occupy the real file
 * queue once, at the last End chunk, without opening any live save files.
 * The callback owns no game state and is bounded even when the main thread
 * is waiting for it. Measure the main-thread heartbeat across the whole wait.
 */
final class UnloadProbe implements Listener, Runnable {
    private final JavaPlugin plugin;
    private final int delay;
    private volatile long finished;
    private long started;
    private int ticks;
    private long last;
    private long longest;
    private boolean saved;
    private boolean armed;
    private boolean reloaded;
    private boolean readQueued;
    boolean lockTest;
    private boolean released;
    private boolean vetoed;
    private int x, z;
    private int markerX, markerZ;
    private final String scenario = System.getProperty("nut.lab.unloadScenario", "auto");

    UnloadProbe(JavaPlugin plugin, int delay) {
        this.plugin = plugin;
        this.delay = delay;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    // Bukkit can first schedule End garbage collection at different ticks on
    // different boots. Hold the final chunk until the first bulk save, then
    // use exactly the same unload queue as ordinary chunk collection.
    void arm() throws Exception {
        World world = Bukkit.getWorld("DIM1");
        Chunk[] loaded = world.getLoadedChunks();
        if (loaded.length == 0) throw new IllegalStateException("missing End chunk");
        if (scenario.equals("reactivate") || scenario.equals("veto") || scenario.equals("stop")
                || scenario.equals("savefail")) {
            if (loaded.length != 1) throw new IllegalStateException("need exactly one End chunk for the marker");
            markerX = loaded[0].getX() * 16 + 8;
            markerZ = loaded[0].getZ() * 16 + 8;
            mark(world, false);
            if (scenario.equals("savefail")) rejectSave(world);
        }
        armed = true;
        for (Chunk chunk : loaded) {
            if (!world.unloadChunkRequest(chunk.getX(), chunk.getZ()))
                throw new IllegalStateException("End chunk still in use");
        }
        plugin.getLogger().info("NutProbe armedEnd chunks=" + loaded.length + " scenario=" + scenario);
    }

    // Windows test only. Deny a read of this disposable world's session
    // lock during a single explicit save. Never write or replace the file.
    private void rejectSave(World world) throws Exception {
        Path root = Paths.get(System.getProperty("nut.lab.root")).toRealPath();
        Path lock = root.resolve("World/DIM1/session.lock");
        if (!root.getFileName().toString().startsWith("nut-pack-") || !Files.isRegularFile(root.resolve(".isolated"))
                || !lock.toRealPath().equals(lock) || !world.getWorldFolder().toPath().toRealPath().equals(lock.getParent()))
            throw new IllegalStateException("unexpected End lock path");
        byte[] before = Files.readAllBytes(lock);
        if (before.length != 8) throw new IllegalStateException("invalid session lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE); FileLock guard = channel.tryLock()) {
            if (guard == null) throw new IllegalStateException("busy session lock");
            lockTest = true;
            if (Bukkit.unloadWorld(world, true) || Bukkit.getWorld("DIM1") != world)
                throw new IllegalStateException("failed save detached the world");
        } finally {
            lockTest = false;
        }
        if (!Arrays.equals(before, Files.readAllBytes(lock))) throw new IllegalStateException("changed session lock");
        mark(world, true);
        plugin.getLogger().info("NutProbe rejectedSave retained=true");
    }

    // This chest does not exist in the source snapshot. It must survive
    // reactivation while the file writer is busy, including a second edit.
    private void mark(World world, boolean again) {
        Block block = world.getBlockAt(markerX, 200, markerZ);
        if (!again) {
            if (block.getType() != Material.AIR) throw new IllegalStateException("occupied marker location");
            block.setType(Material.CHEST);
        }
        if (block.getType() != Material.CHEST) throw new IllegalStateException("lost pending chest");
        Inventory slots = ((Chest) block.getState()).getBlockInventory();
        ItemStack before = slots.getItem(11);
        if (again && (before == null || before.getType() != Material.EMERALD || before.getAmount() != 37))
            throw new IllegalStateException("lost pending items");
        int amount = again ? 38 : 37;
        slots.setItem(11, new ItemStack(Material.EMERALD, amount));
        plugin.getLogger().info("NutProbe endChest x=" + markerX + " z=" + markerZ + " count=" + amount);
    }

    // Called after this tick's ChunkIOExecutor.tick(). Even a very fast
    // disk read must wait until the following tick to publish the chunk.
    private void readOtherChunk(World world) throws Exception {
        z = x == 0 && z == -1 ? 0 : -1;
        x = 0;
        int expected = scenario.equals("read") ? 1 : 0;
        if (world.isChunkLoaded(x, z) || world.getLoadedChunks().length != expected)
            throw new IllegalStateException("unexpected remaining End chunks");
        Object handle = world.getClass().getMethod("getHandle").invoke(world);
        Object provider = handle.getClass().getMethod("func_72863_F").invoke(handle);
        Runnable callback = () -> {
            if (!readQueued || reloaded || !Bukkit.isPrimaryThread() || Bukkit.getWorld("DIM1") != world
                    || !world.isChunkLoaded(x, z)) {
                plugin.getLogger().severe("NutProbe FAILED stale or synchronous chunk callback");
                return;
            }
            reloaded = true;
            plugin.getLogger().info("NutProbe asyncPublished x=" + x + " z=" + z);
        };
        provider.getClass().getMethod("loadChunk", int.class, int.class, Runnable.class).invoke(provider, x, z, callback);
        readQueued = true;
        plugin.getLogger().info("NutProbe asyncQueued x=" + x + " z=" + z);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void retain(ChunkUnloadEvent event) {
        if ((!armed || reloaded && !released) && event.getWorld().getName().equals("DIM1")
                && event.getWorld().getLoadedChunks().length == 1) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void chunk(ChunkUnloadEvent event) {
        World world = event.getWorld();
        if (started != 0 || !world.getName().equals("DIM1") || world.getLoadedChunks().length != 1) return;
        try {
            if (!Bukkit.isPrimaryThread() || delay < 0 || delay > 45000) throw new IllegalStateException();
            x = event.getChunk().getX();
            z = event.getChunk().getZ();
            if (delay == 0) {
                started = last = finished = System.nanoTime();
                if (scenario.equals("read")) readOtherChunk(world);
                plugin.getLogger().info("NutProbe stallQueuedMs=0");
                Bukkit.getScheduler().runTaskTimer(plugin, this, 1L, 1L);
                return;
            }
            ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
            Class<?> type = Class.forName("net.minecraft.world.storage.IThreadedFileIO", true, loader);
            Class<?> queue = Class.forName("net.minecraft.world.storage.ThreadedFileIOBase", true, loader);
            Object io = queue.getField("field_75741_a").get(null);
            Object task = Proxy.newProxyInstance(loader, new Class<?>[] { type }, (obj, method, args) -> {
                if (method.getName().equals("equals")) return obj == args[0];
                if (method.getName().equals("hashCode")) return System.identityHashCode(obj);
                if (method.getName().equals("toString")) return "Nut-Lab-Delayed-IO";
                if (!Thread.currentThread().getName().equals("File IO Thread") || finished != 0) {
                    System.err.println("NutProbe FAILED unexpected callback " + method);
                    return false;
                }
                long begin = System.nanoTime();
                try {
                    TimeUnit.MILLISECONDS.sleep(delay);
                } catch (InterruptedException interrupted) {
                    System.err.println("NutProbe FAILED interrupted delay");
                }
                finished = System.nanoTime();
                System.out.println("NutProbe stallFinishedMs=" + (finished - begin) / 1e6);
                return false;
            });
            started = last = System.nanoTime();
            queue.getMethod("func_75735_a", type).invoke(io, task);
            plugin.getLogger().info("NutProbe stallQueuedMs=" + delay);
            if (scenario.equals("forgeFirst")) queueForge();
            Bukkit.getScheduler().runTaskTimer(plugin, this, 1L, 1L);
        } catch (Exception e) {
            plugin.getLogger().severe("NutProbe FAILED queue delay " + e);
            e.printStackTrace();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onUnloadRequest(WorldUnloadEvent event) {
        if (!event.getWorld().getName().equals("DIM1")) return;
        // The last-chunk check has already succeeded. Exercise a new read
        // submitted by an unload listener, without cancelling the event.
        if (scenario.equals("listenerRead") && !readQueued) {
            try {
                plugin.getLogger().info("NutProbe listenerRead");
                readOtherChunk(event.getWorld());
            } catch (Exception e) {
                plugin.getLogger().severe("NutProbe FAILED listener read " + e);
            }
        }
        if (!scenario.equals("veto") || vetoed) return;
        vetoed = true;
        event.setCancelled(true);
        plugin.getLogger().info("NutProbe vetoedEnd");
    }

    boolean pendingListenerRead(World world) {
        return scenario.equals("listenerRead") && readQueued && !reloaded && world.getName().equals("DIM1");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unload(WorldUnloadEvent event) {
        if (lockTest || pendingListenerRead(event.getWorld()) || scenario.equals("saveRead") && !readQueued) return;
        if (event.getWorld().getName().equals("DIM1")) {
            plugin.getLogger().info("NutProbe endUnload ticks=" + ticks + " completed=" + (finished != 0)
                    + " chunks=" + event.getWorld().getLoadedChunks().length);
        }
    }

    boolean saved(World world) {
        if (!world.getName().equals("DIM1")) return true;
        if (scenario.equals("saveRead") && !readQueued) {
            try {
                plugin.getLogger().info("NutProbe saveRead day=" + world.getFullTime());
                readOtherChunk(world);
            } catch (Exception e) {
                plugin.getLogger().severe("NutProbe FAILED save read " + e);
            }
            return false; // this first save must not cause world removal
        }
        if (finished == 0 || saved || !Bukkit.isPrimaryThread()) plugin.getLogger().severe("NutProbe FAILED End save order");
        saved = true;
        return true;
    }

    private void queueForge() throws Exception {
        World end = Bukkit.getWorld("DIM1");
        // Exercise the public Forge queue only. Do not trigger an
        // End reset or any third-party deletion workflow.
        Class.forName("net.minecraftforge.common.DimensionManager")
                .getMethod("unloadWorld", int.class).invoke(null, 1);
        if (end == null || Bukkit.getWorld("DIM1") != end || finished != 0)
            throw new IllegalStateException("explicit request detached synchronously");
        plugin.getLogger().info("NutProbe explicitForgeQueued");
    }

    @Override public void run() {
        if (last == 0) return;
        long now = System.nanoTime();
        longest = Math.max(longest, now - last);
        last = now;
        if (finished == 0) ticks++;
        if (ticks == 1 && !saved && (scenario.equals("forge") || Boolean.getBoolean("nut.lab.duplicateForge"))) {
            try {
                queueForge();
            } catch (Exception e) {
                plugin.getLogger().severe("NutProbe FAILED explicit Forge unload " + e);
            }
            return;
        }
        if (scenario.equals("direct") && ticks == 1 && !saved) {
            boolean removed = Bukkit.unloadWorld("DIM1", true);
            if (!removed || finished == 0) plugin.getLogger().severe("NutProbe FAILED direct unload");
            plugin.getLogger().info("NutProbe directEnd removed=" + removed);
            return;
        }
        if (!reloaded && (scenario.equals("reactivate") && ticks >= 2 || vetoed)) {
            World world = Bukkit.getWorld("DIM1");
            if (world == null || !world.loadChunk(x, z, false)) {
                plugin.getLogger().severe("NutProbe FAILED End reactivation");
                return;
            }
            try {
                mark(world, true);
            } catch (RuntimeException e) {
                plugin.getLogger().severe("NutProbe FAILED End reactivation " + e);
                return;
            }
            reloaded = true;
            plugin.getLogger().info("NutProbe reloadedEnd busy=" + (finished == 0));
        } else if (reloaded && !released && finished != 0) {
            World world = Bukkit.getWorld("DIM1");
            if (world == null || !world.isChunkLoaded(x, z) || !world.unloadChunkRequest(x, z)) {
                plugin.getLogger().severe("NutProbe FAILED premature End removal");
                return;
            }
            released = true;
            plugin.getLogger().info("NutProbe releasedEnd");
        }
        if (!saved) return;
        if (Bukkit.getWorld("DIM1") != null) plugin.getLogger().severe("NutProbe FAILED End still present");
        plugin.getLogger().info("NutProbe stallResult ticks=" + ticks + " maxGapMs=" + longest / 1e6
                + " wallMs=" + (now - started) / 1e6);
        last = 0;
    }
}
