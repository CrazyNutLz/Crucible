package nut.test;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.HashSet;
import java.util.Set;

public final class SaveProbe extends JavaPlugin implements Listener, Runnable {
    private final Set<String> names = new HashSet<>();
    private int count;

    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void save(WorldSaveEvent event) {
        names.add(event.getWorld().getName());
        if (++count == 1) getServer().getScheduler().runTask(this, this);
    }

    public void run() {
        getLogger().info("saveProbe events=" + count + " unique=" + names.size());
        count = 0;
        names.clear();
    }
}
