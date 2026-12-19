package nut.test;

import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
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

    UnloadProbe(JavaPlugin plugin, int delay) {
        this.plugin = plugin;
        this.delay = delay;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void chunk(ChunkUnloadEvent event) {
        World world = event.getWorld();
        if (started != 0 || !world.getName().equals("DIM1") || world.getLoadedChunks().length != 1) return;
        try {
            if (!Bukkit.isPrimaryThread() || delay < 1 || delay > 45000) throw new IllegalStateException();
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
            Bukkit.getScheduler().runTaskTimer(plugin, this, 1L, 1L);
        } catch (Exception e) {
            plugin.getLogger().severe("NutProbe FAILED queue delay " + e);
            e.printStackTrace();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unload(WorldUnloadEvent event) {
        if (event.getWorld().getName().equals("DIM1")) {
            plugin.getLogger().info("NutProbe endUnload ticks=" + ticks + " completed=" + (finished != 0)
                    + " chunks=" + event.getWorld().getLoadedChunks().length);
        }
    }

    void saved(World world) {
        if (!world.getName().equals("DIM1")) return;
        if (finished == 0 || saved || !Bukkit.isPrimaryThread()) plugin.getLogger().severe("NutProbe FAILED End save order");
        saved = true;
    }

    @Override public void run() {
        if (last == 0) return;
        long now = System.nanoTime();
        longest = Math.max(longest, now - last);
        last = now;
        if (finished == 0) ticks++;
        if (!saved) return;
        if (Bukkit.getWorld("DIM1") != null) plugin.getLogger().severe("NutProbe FAILED End still present");
        plugin.getLogger().info("NutProbe stallResult ticks=" + ticks + " maxGapMs=" + longest / 1e6
                + " wallMs=" + (now - started) / 1e6);
        last = 0;
    }
}
