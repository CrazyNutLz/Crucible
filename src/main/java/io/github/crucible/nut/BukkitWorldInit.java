package io.github.crucible.nut;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.MinecraftException;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.storage.IPlayerFileData;
import net.minecraft.world.storage.ISaveHandler;
import net.minecraft.world.storage.WorldInfo;
import org.bukkit.World.Environment;
import org.bukkit.generator.ChunkGenerator;

import java.io.File;
import java.util.UUID;

/**
 * Carries Bukkit's two extra arguments through the Forge World constructor.
 * Unwrapped before the first loadWorldInfo call. Never installed on a world.
 * No static state, including during nested dimension construction.
 */
public final class BukkitWorldInit implements ISaveHandler {
    public final ISaveHandler delegate;
    public final ChunkGenerator generator;
    public final Environment environment;

    public BukkitWorldInit(ISaveHandler delegate, ChunkGenerator generator, Environment environment) {
        this.delegate = delegate;
        this.generator = generator;
        this.environment = environment;
    }

    @Override public WorldInfo loadWorldInfo() { return delegate.loadWorldInfo(); }
    @Override public void checkSessionLock() throws MinecraftException { delegate.checkSessionLock(); }
    @Override public IChunkLoader getChunkLoader(WorldProvider provider) { return delegate.getChunkLoader(provider); }
    @Override public void saveWorldInfoWithPlayer(WorldInfo info, NBTTagCompound tag) { delegate.saveWorldInfoWithPlayer(info, tag); }
    @Override public void saveWorldInfo(WorldInfo info) { delegate.saveWorldInfo(info); }
    @Override public IPlayerFileData getSaveHandler() { return delegate.getSaveHandler(); }
    @Override public void flush() { delegate.flush(); }
    @Override public File getWorldDirectory() { return delegate.getWorldDirectory(); }
    @Override public File getMapFileFromName(String name) { return delegate.getMapFileFromName(name); }
    @Override public String getWorldDirectoryName() { return delegate.getWorldDirectoryName(); }
    @Override public UUID getUUID() { return delegate.getUUID(); }
}
