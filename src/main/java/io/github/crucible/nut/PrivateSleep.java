package io.github.crucible.nut;

import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.util.*;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.*;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.storage.ThreadedFileIOBase;
import net.minecraftforge.common.*;
import net.minecraftforge.common.ForgeChunkManager.Ticket;
import net.minecraftforge.common.chunkio.ChunkIOExecutor;
import net.minecraftforge.common.util.FakePlayer;
import io.github.crucible.nut.SleepRecord.Anchor;

/** Main thread only. No ticket issuance, no change to world registration or tick cadence. */
public final class PrivateSleep {
    private static final String MODE=System.getProperty("nut.privateSleep","off");
    private static final boolean RECOVER="recover".equals(MODE);
    private static final boolean AUTO="auto".equals(MODE);
    public static final boolean ENABLED=RECOVER || AUTO || "observe".equals(MODE);
    private static final String PROVIDER="me.eigenraven.personalspace.world.PersonalWorldProvider";
    private static final String PASSIVE="mods.railcraft.common.blocks.machine.alpha.TileAnchorPassive";
    private static final Map<Integer,State> states=new HashMap<>();
    private static boolean initialized;
    private static State candidate, saving;
    private static class State {
        final ChurnWindow detector=new ChurnWindow();
        WeakReference<WorldServer> instance=new WeakReference<>(null);
        int grace, visiting;
        boolean blocked, cancelled;
        Set<Anchor> targets, permitted;
        Set<Ticket> tickets;
        long failures;
        NBTTagCompound expectedTickets;
        boolean marked;
        void bind(WorldServer w) {
            instance=new WeakReference<>(w);
            detector.reset();
            grace=30;
            targets=permitted=null;
            visiting=0;
        }
    }

    private static void init() {
        if (initialized) return;
        initialized=true;
        for (String item : System.getProperty("nut.privateSleepIds","").split(",")) {
            if (!item.trim().matches("[1-9][0-9]{0,8}")) continue;
            int id=Integer.parseInt(item.trim());
            if (id>1 && states.size()<128) states.put(id,new State());
        }
        FMLLog.info("[NutSleep] mode=%s scoped=%d",MODE,states.size());
    }

    private static boolean eligible(WorldServer w) {
        return w!=null && w.provider!=null && PROVIDER.equals(w.provider.getClass().getName())
                && ("PERSONAL_DIM_"+w.provider.dimensionId).equals(w.provider.getSaveFolder())
                && w.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader
                && w.provider.getSaveFolder().equals(w.getChunkSaveLocation().getName());
    }

    private static boolean version(String id,String ver) {
        ModContainer c=Loader.instance().getIndexedModList().get(id);
        return c!=null && ver.equals(c.getVersion());
    }

    private static boolean supported() {
        return version("personalspace","1.0.42") && version("Railcraft","9.17.39")
                && version("serverutilities","2.5.12") && version("hodgepodge","2.7.229");
    }

    public static void sample(Chunk c,boolean load) {
        if (!(c.worldObj instanceof WorldServer) || Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return;
        State s=states.get(c.worldObj.provider.dimensionId);
        if (s==null || s.instance.get()!=c.worldObj || s.blocked || s.grace>0) return;
        s.detector.event(((long)c.xPosition<<32) ^ (c.zPosition & 0xffffffffL),load);
    }

    public static void finish(int id,long nanos) {
        init();
        State s=states.get(id);
        if (s==null) return;
        WorldServer w=DimensionManager.getWorld(id);
        if (w==null) return;
        if (s.instance.get()!=w) {
            if (!eligible(w)) {
                FMLLog.info("[NutSleep] dim=%d excluded provider",id);
                states.remove(id);
                return;
            }
            s.bind(w);
        }
        if (s.visiting>0 && (--s.visiting==0 || s.permitted.isEmpty())) {
            try {
                Set<Anchor> active=anchors(w,ForgeChunkManager.nutTickets(w));
                if (active.equals(s.targets)) {
                    Files.delete(record(w));
                    FMLLog.info("[NutSleep] dim=%d restored=%d",id,active.size());
                } else fail(s,id,"partial restoration");
            } catch (Exception failure) { fail(s,id,"restore "+failure.getClass().getSimpleName()); }
            finally { s.visiting=0; s.targets=s.permitted=null; }
        }
        if (s.blocked || RECOVER) return;
        if (!w.playerEntities.isEmpty() || s.grace>0 || w.levelSaving) {
            if (s.grace>0) s.grace--;
            s.detector.reset();
            return;
        }
        if (s.detector.step(nanos,true) && candidate==null) {
            FMLLog.info("[NutSleep] dim=%d sustained churn",id);
            s.detector.reset();
            if (AUTO) candidate=s;
            else s.grace=1200;
        }
    }

    private static Path record(WorldServer w) throws IOException {
        File dir=w.getChunkSaveLocation();
        if (!dir.isDirectory() || !dir.getCanonicalFile().equals(dir.getAbsoluteFile().toPath().normalize().toFile()))
            throw new IOException("Unsafe save folder");
        return dir.toPath().resolve("nut-private-sleep.v1");
    }

    private static Anchor position(NBTTagCompound tag) throws IOException {
        for (String axis:new String[]{"xCoord","yCoord","zCoord"})
            if (!tag.hasKey(axis,99)) throw new IOException("Missing coordinate");
        try {
            return new Anchor(tag.getInteger("xCoord"),tag.getInteger("yCoord"),tag.getInteger("zCoord"));
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid coordinates"); }
    }

    private static boolean passive(TileEntity te) {
        return te!=null && !te.isInvalid() && PASSIVE.equals(te.getClass().getName());
    }

    private static Set<Anchor> anchors(WorldServer w,Set<Ticket> set) throws IOException {
        if (set.isEmpty() || set.size()>SleepRecord.LIMIT) throw new IOException("Unsupported ticket count");
        Set<Anchor> result=new HashSet<>();
        for (Ticket t:set) {
            if (t.world!=w || !t.isPlayerTicket() || !"Railcraft".equals(t.getModId())
                    || t.getType()!=ForgeChunkManager.Type.NORMAL || t.getChunkList().size()!=9)
                throw new IOException("Unsupported ticket");
            Anchor a=position(t.getModData());
            Chunk c=w.theChunkProviderServer.getChunkIfLoaded(a.x>>4,a.z>>4);
            if (c==null || !result.add(a) || !passive(w.getTileEntity(a.x,a.y,a.z))) throw new IOException("Anchor identity");
            for (ChunkCoordIntPair pair:t.getChunkList()) {
                if (Math.abs((a.x>>4)-pair.chunkXPos)>1 || Math.abs((a.z>>4)-pair.chunkZPos)>1
                        || !w.getPersistentChunks().containsEntry(pair,t)) throw new IOException("Changed coverage");
            }
        }
        if (w.getPersistentChunks().size()!=set.size()*9) throw new IOException("Unknown owner");
        return result;
    }

    private static boolean safe(WorldServer w, State s) {
        int id=w.provider.dimensionId;
        MinecraftServer mc=MinecraftServer.getServer();
        if (s.cancelled || Thread.currentThread()!=mc.primaryThread || !mc.isServerRunning() || w.levelSaving
                || !w.playerEntities.isEmpty() || DimensionManager.getWorld(id)!=w || !eligible(w)
                || DimensionManager.shouldLoadSpawn(id) || ChunkIOExecutor.nutHasPendingRead(w)
                || ThreadedFileIOBase.threadedIOInstance.nutHasPendingWrites()
                || !w.nutEventsSettled() || !w.theChunkProviderServer.canSave()) return false;
        for (Object o:mc.getConfigurationManager().playerEntityList) {
            EntityPlayerMP p=(EntityPlayerMP)o;
            if (p.dimension==id || p.worldObj==w) return false;
        }
        return true;
    }

    private static void fail(State s,int id,String reason) {
        s.blocked=true;
        FMLLog.warning("[NutSleep] dim=%d disarmed: %s",id,reason);
    }

    public static void drain() {
        State s=candidate;
        candidate=null;
        if (s==null) return;
        WorldServer w=s.instance.get();
        if (w==null) return;
        int id=w.provider.dimensionId;
        try {
            s.cancelled=false;
            if (!supported()) { fail(s,id,"version"); return; }
            if (!safe(w,s)) { FMLLog.info("[NutSleep] dim=%d busy",id); return; }
            if (Files.exists(record(w),LinkOption.NOFOLLOW_LINKS)) { fail(s,id,"pending record"); return; }
            s.tickets=ForgeChunkManager.nutTickets(w);
            s.targets=anchors(w,s.tickets);
            s.failures=w.theChunkProviderServer.nutSaveErrors();
            if (s.failures!=0) { fail(s,id,"prior write failure"); return; }
            for (Object value:w.theChunkProviderServer.loadedChunks.toArray()) {
                Chunk c=(Chunk)value;
                if (c==null || c.worldObj!=w || !c.isChunkLoaded) { fail(s,id,"unstable chunks"); return; }
                c.setChunkModified();
            }
            saving=s;
            long start=System.nanoTime();
            boolean done=MinecraftServer.getServer().server.unloadWorld(w.getWorld(),true);
            if (done && s.marked && DimensionManager.getWorld(id)==null) {
                ForgeChunkManager.nutRetire(w);
                FMLLog.info("[NutSleep] dim=%d detached anchors=%d ms=%d",id,s.targets.size(),(System.nanoTime()-start)/1000000);
                s.bind(null);
            } else fail(s,id,"detach cancelled");
        } catch (IOException failure) { fail(s,id,failure.getMessage()); }
        finally { saving=null; s.targets=null; s.tickets=null; s.expectedTickets=null; s.marked=false; }
    }

    private static boolean reject(int id,String reason) {
        FMLLog.warning("[NutSleep] dim=%d veto: %s",id,reason);
        return false;
    }

    // Hodgepodge can deduplicate an identical write. A file timestamp cannot prove a save.
    public static void submitted(WorldServer w,NBTTagCompound tickets) {
        State s=saving;
        if (s!=null && s.instance.get()==w) s.expectedTickets=(NBTTagCompound)tickets.copy();
    }

    // WorldDataSaver also retains failed writes outside vanilla's pending-IO counter.
    private static boolean flushWorldData() {
        try {
            Class<?> type=Class.forName("com.mitchej123.hodgepodge.util.WorldDataSaver");
            type.getMethod("flush").invoke(type.getField("INSTANCE").get(null));
            return true;
        } catch (ReflectiveOperationException | LinkageError | SecurityException failure) {
            if (failure.getCause() instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    // Called after save, write drain and Bukkit callbacks, before Forge unload.
    public static boolean commit(WorldServer w) {
        State s=saving;
        if (s==null || s.instance.get()!=w) return true;
        int id=w.provider.dimensionId;
        try {
            if (s.expectedTickets==null || !flushWorldData()) return reject(id,"missing save or drain proof");
            if (!safe(w,s)) return reject(id,"world busy");
            if (s.failures!=w.theChunkProviderServer.nutSaveErrors()) return reject(id,"write failure");
            if (!s.tickets.equals(ForgeChunkManager.nutTickets(w)) || !s.targets.equals(anchors(w,s.tickets)))
                return reject(id,"ticket mutation");
            for (Object c:w.theChunkProviderServer.loadedChunks) if (((Chunk)c).isModified) return reject(id,"dirty after save");
            Path path=record(w);
            Path disk=path.resolveSibling("forcedchunks.dat");
            if (!Files.isRegularFile(disk,LinkOption.NOFOLLOW_LINKS)) return reject(id,"missing ticket file");
            NBTTagCompound nbt=CompressedStreamTools.read(disk.toFile());
            if (!s.expectedTickets.equals(nbt)) return reject(id,"submitted tickets differ on disk");
            NBTTagList groups=nbt.getTagList("TicketList",10);
            if (groups.tagCount()!=1 || !"Forge".equals(groups.getCompoundTagAt(0).getString("Owner"))) return reject(id,"unexpected owner");
            NBTTagList entries=groups.getCompoundTagAt(0).getTagList("Tickets",10);
            if (entries.tagCount()!=s.tickets.size()) return reject(id,"ticket count");
            Set<Ticket> pending=new HashSet<>(s.tickets);
            for (int i=0;i<entries.tagCount();i++) {
                NBTTagCompound entry=entries.getCompoundTagAt(i);
                for (Iterator<Ticket> it=pending.iterator();it.hasNext();) {
                    Ticket t=it.next();
                    if (t.getModId().equals(entry.getString("ModId")) && t.getPlayerName().equals(entry.getString("Player"))
                            && t.getModData().equals(entry.getCompoundTag("ModData"))
                            && t.getType().ordinal()==entry.getByte("Type")) { it.remove(); break; }
                }
            }
            if (!pending.isEmpty()) return reject(id,"ticket mismatch");
            SleepRecord.write(path,id,s.targets);
            s.marked=true;
            return true;
        } catch (IOException failure) { fail(s,id,"checkpoint "+failure.getClass().getSimpleName()); return false; }
    }

    public static void enter(WorldServer w,EntityPlayerMP player) {
        if (player==null || player instanceof FakePlayer || player.playerNetServerHandler==null
                || player.worldObj!=w || player.dimension!=w.provider.dimensionId) return;
        visit(w);
    }

    private static void visit(WorldServer w) {
        if (Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return;
        init();
        int id=w.provider.dimensionId;
        State s=states.get(id);
        if (s==null || !eligible(w) || DimensionManager.getWorld(id)!=w) return;
        if (s.instance.get()!=w) s.bind(w);
        s.detector.reset();
        s.grace=60;
        if (candidate==s) candidate=null;
        if (saving==s) { s.cancelled=true; return; }
        if (!(AUTO || RECOVER) || s.visiting!=0 || !supported() || s.blocked) return;
        try {
            Path path=record(w);
            if (!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) return;
            Set<Anchor> loc=SleepRecord.read(path,id);
            AnvilChunkLoader loader=(AnvilChunkLoader)w.theChunkProviderServer.currentChunkLoader;
            for (Anchor a:loc) if (!loader.chunkExists(w,a.x>>4,a.z>>4)) throw new IOException("Missing anchor chunk");
            for (Anchor a:loc) {
                w.theChunkProviderServer.loadChunk(a.x>>4,a.z>>4);
                if (!passive(w.getTileEntity(a.x,a.y,a.z))) throw new IOException("Missing anchor");
            }
            s.targets=loc;
            s.visiting=-1;
            FMLLog.info("[NutSleep] dim=%d visit anchors=%d",id,loc.size());
        } catch (IOException | IllegalArgumentException failure) { fail(s,id,"recovery check"); }
    }

    // Watcher removal (including an immediate return teleport) can queue a just-loaded
    // anchor for unload before it has ever been eligible to tick. Resolve only these
    // existing chunks once, after admissions and immediately before the world tick.
    public static void begin(int id, WorldServer w) {
        State s=states.get(id);
        if (s==null || s.visiting!=-1 || w==null || s.instance.get()!=w) return;
        for (Anchor a:s.targets) {
            if (w.theChunkProviderServer.getChunkIfLoaded(a.x>>4,a.z>>4)==null
                    || !passive(w.getTileEntity(a.x,a.y,a.z))) {
                s.visiting=0;
                s.targets=null;
                fail(s,id,"anchor changed during admission");
                return;
            }
            w.theChunkProviderServer.loadChunk(a.x>>4,a.z>>4);
        }
        s.permitted=new HashSet<>(s.targets);
        s.visiting=1;
    }

    public static boolean visiting(TileEntity te,World w) {
        if (!(w instanceof WorldServer) || Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return false;
        if (!PASSIVE.equals(te.getClass().getName())) return false;
        State s=states.get(w.provider.dimensionId);
        return s!=null && s.visiting>0 && s.instance.get()==w && passive(te) && s.permitted.remove(new Anchor(te.xCoord,te.yCoord,te.zCoord));
    }
}