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
    private static final String WORLD="mods.railcraft.common.blocks.machine.alpha.TileAnchorWorld";
    private static SleepPolicy policy;
    private static final Map<Integer,State> states=new HashMap<>();
    private static boolean initialized;
    private static State candidate, saving;
    private static class State {
        final ChurnWindow detector=new ChurnWindow();
        WeakReference<WorldServer> instance=new WeakReference<>(null);
        int grace, visiting, retries, busy;
        boolean suspended, hasSu;
        SuBindings bindings;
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
        try {
            policy=new SleepPolicy(System.getProperty("nut.privateSleepScope","listed"),
                    System.getProperty("nut.privateSleepIds",""), System.getProperty("nut.privateSleepExcludeIds",""),
                    Integer.parseInt(System.getProperty("nut.privateSleepCooldownSeconds","30")));
            FMLLog.info("[NutSleep] mode=%s allPrivate=%s listed=%d excluded=%d",MODE,policy.all,
                    policy.ids.size(),policy.excluded.size());
        } catch (IllegalArgumentException invalid) {
            policy=new SleepPolicy("listed","","",30);
            FMLLog.warning("[NutSleep] disabled: invalid scope, IDs or cooldown");
        }
    }

    private static State track(int id,WorldServer w) {
        if (w==null || !policy.accepts(id)) return null;
        State s=states.get(id);
        if (s==null || s.instance.get()!=w) {
            if (!eligible(w)) return null;
            if (s==null) states.put(id,s=new State());
            s.bind(w);
        }
        return s;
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
        if (s==null || s.instance.get()!=c.worldObj || s.blocked || s.suspended || s.grace>0 || RECOVER || !policy.canPause(c.worldObj.provider.dimensionId)) return;
        s.detector.event(((long)c.xPosition<<32) ^ (c.zPosition & 0xffffffffL),load);
    }

    public static void finish(int id,long nanos) {
        init();
        if (!policy.accepts(id)) return;
        WorldServer w=DimensionManager.getWorld(id);
        State s=track(id,w);
        if (s==null) return;
        if (s.visiting>0) {
            if (--s.visiting==0) verifyWake(w,s,id);
            return;
        }
        if (s.blocked || RECOVER || s.suspended || !policy.canPause(id)) return;
        if (!w.playerEntities.isEmpty() || s.grace>0 || w.levelSaving) {
            if (s.grace>0) --s.grace;
            s.detector.reset();
            return;
        }
        if (s.detector.step(nanos,true)) {
            FMLLog.info("[NutSleep] dim=%d sustained churn costMs=%d",id,s.detector.score/1000000L);
            if (!AUTO) { s.detector.reset(); s.grace=1200; }
        }
        // Keep only current, continuously hot windows. Re-rank every tick, do not
        // act after a quiet window, an instance change or an admission.
        if (AUTO && s.detector.score>0 && (candidate==null || candidate.detector.score<s.detector.score))
            candidate=s;
    }

    private static void verifyWake(WorldServer w,State s,int id) {
        try {
            Set<Ticket> live=ForgeChunkManager.nutTickets(w);
            Set<Anchor> active=anchors(w,live);
            new SuBindings(w,live);
            if (!active.equals(s.targets)) throw new IOException("anchor coverage");
            Files.delete(record(w));
            FMLLog.info("[NutSleep] dim=%d restored=%d su=%s chunks=%d",id,active.size(),hasSu(live),w.getPersistentChunks().keySet().size());
            s.retries=0;
        } catch (Exception failure) {
            if (++s.retries<3) {
                s.visiting=20;
                FMLLog.warning("[NutSleep] dim=%d rechecking coverage (%d/3)",id,s.retries);
                return;
            }
            fail(s,id,"partial recovery: "+failure.getClass().getSimpleName());
        }
        s.targets=s.permitted=null;
    }

    // A recorded sleeping world can be instantiated by a background lookup.
    // Leave its ticket file intact until a real player is admitted.
    public static boolean dormant(WorldServer w) {
        if (!(AUTO || RECOVER) || Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return false;
        init();
        int id=w.provider.dimensionId;
        State s=track(id,w);
        if (s==null || s.blocked || !supported() || !SuBindings.installed()) return false;
        try {
            Path p=record(w);
            if (!Files.exists(p,LinkOption.NOFOLLOW_LINKS)) { s.suspended=false; return false; }
            // RC.2 records are entry hints only. They cannot authenticate today's ticket set.
            if (SleepRecord.load(p,id).tickets==null) { s.suspended=false; return false; }
            s.suspended=true;
            FMLLog.info("[NutSleep] dim=%d dormant instance, awaiting admission",id);
            return true;
        } catch (IOException | IllegalArgumentException failure) {
            s.suspended=false;
            fail(s,id,"recovery file rejected");
            return false;
        }
    }

    public static boolean preserve(WorldServer w) {
        if (!initialized || !(AUTO || RECOVER)) return false;
        State s=states.get(w.provider.dimensionId);
        return s!=null && s.instance.get()==w && s.suspended;
    }

    public static boolean holdSu(int id) {
        if (!(AUTO || RECOVER) || Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return false;
        init();
        if (!policy.accepts(id)) return false;
        State s=states.get(id);
        if (s!=null && !s.blocked && s.suspended) return true;
        if (s!=null || DimensionManager.getWorld(id)!=null || !DimensionManager.isDimensionRegistered(id)) return false;
        // SU can ask before the provider is instantiated at startup.
        WorldServer root=DimensionManager.getWorld(0);
        if (root==null || !supported()) return false;
        Path hint=root.getSaveHandler().getWorldDirectory().toPath().resolve("PERSONAL_DIM_"+id).resolve("nut-private-sleep.v1");
        if (!Files.isRegularFile(hint,LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            if (!PROVIDER.equals(DimensionManager.createProviderFor(id).getClass().getName())) return false;
            if (SleepRecord.load(hint,id).tickets==null) return false;
            State pending=new State();
            pending.suspended=true;
            states.put(id,pending);
            return true;
        } catch (IOException | RuntimeException failure) { return false; }
    }

    private static Path record(WorldServer w) throws IOException {
        File dir=w.getChunkSaveLocation();
        if (!dir.isDirectory() || !dir.getCanonicalFile().equals(dir.getAbsoluteFile().toPath().normalize().toFile()))
            throw new IOException("Unsafe save folder");
        return dir.toPath().resolve("nut-private-sleep.v1");
    }

    private static Anchor position(NBTTagCompound tag,boolean world) throws IOException {
        for (String axis:new String[]{"xCoord","yCoord","zCoord"})
            if (!tag.hasKey(axis,99)) throw new IOException("Missing coordinate");
        try {
            return new Anchor(tag.getInteger("xCoord"),tag.getInteger("yCoord"),tag.getInteger("zCoord"),world);
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid coordinates"); }
    }

    private static boolean matching(TileEntity te,Anchor a) {
        return te!=null && !te.isInvalid() && (a.world?WORLD:PASSIVE).equals(te.getClass().getName());
    }
    private static boolean hasSu(Set<Ticket> set) {
        for (Ticket t:set) if (SuBindings.isSu(t)) return true;
        return false;
    }
    private static Set<Anchor> anchors(WorldServer w,Set<Ticket> set) throws IOException {
        Set<Anchor> result=new HashSet<>();
        int expected=0;
        for (Ticket t:set) {
            if (t.world!=w || t.getType()!=ForgeChunkManager.Type.NORMAL)
                throw new IOException("Unsupported ticket");
            Set<ChunkCoordIntPair> covered=t.getChunkList();
            if (!SuBindings.isSu(t)) {
                if (!"Railcraft".equals(t.getModId()) || covered.size()!=9) throw new IOException("Unsupported device");
                Anchor a=position(t.getModData(),!t.isPlayerTicket());
                Chunk c=w.theChunkProviderServer.getChunkIfLoaded(a.x>>4,a.z>>4);
                if (c==null || !result.add(a) || !matching(w.getTileEntity(a.x,a.y,a.z),a))
                    throw new IOException("Anchor identity");
                for (ChunkCoordIntPair pair:covered) if (Math.abs((a.x>>4)-pair.chunkXPos)>1 || Math.abs((a.z>>4)-pair.chunkZPos)>1)
                    throw new IOException("Changed coverage");
            }
            for (ChunkCoordIntPair pair:covered) if (!w.getPersistentChunks().containsEntry(pair,t))
                throw new IOException("Untracked ticket");
            expected+=covered.size();
        }
        if (result.size()>SleepRecord.LIMIT || w.getPersistentChunks().size()!=expected)
            throw new IOException("Unknown coverage");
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
        if (s.suspended) {
            s.suspended=false;
            // Never leave SU permanently gated after a rejected admission.
            try { SuBindings.refresh(); }
            catch (ReflectiveOperationException problem) {
                FMLLog.warning("[NutSleep] dim=%d needs manual SU verification",id);
            }
        }
        FMLLog.warning("[NutSleep] dim=%d disarmed: %s",id,reason);
    }

    // eBackup holds isInBackup from before obtaining its world snapshot on
    // this thread until archive completion. A detach between that snapshot and
    // a later save would invalidate the queued World identity and abort backup.
    // No new snapshot can interleave between this check and synchronous detach.
    private static boolean backupInProgress() throws ReflectiveOperationException {
        org.bukkit.plugin.Plugin plugin=org.bukkit.Bukkit.getPluginManager().getPlugin("eBackup");
        if (plugin==null) return false;
        if (!"dev.espi.ebackup.eBackup".equals(plugin.getClass().getName()) || !plugin.isEnabled())
            throw new IllegalStateException("Unknown backup adapter");
        java.lang.reflect.Field field=plugin.getClass().getDeclaredField("isInBackup");
        field.setAccessible(true);
        Object flag=field.get(plugin);
        if (!(flag instanceof java.util.concurrent.atomic.AtomicBoolean))
            throw new IllegalStateException("Unexpected backup state");
        return ((java.util.concurrent.atomic.AtomicBoolean)flag).get();
    }

    private static void defer(State s,int id) {
        // No change has been submitted. Require entirely fresh evidence, back off
        // under repeated IO pressure, and bound alert volume per world.
        s.busy=Math.min(4,s.busy+1);
        s.grace=60 << (s.busy-1);
        if (s.busy==1 || s.busy==3)
            FMLLog.warning("[NutSleep] dim=%d busy, defer=%d ticks before new evidence",id,s.grace);
    }

    public static void drain() {
        State s=candidate;
        candidate=null;
        if (s==null || s.blocked || s.suspended || s.detector.score==0 || !policy.available(System.nanoTime())) return;
        s.detector.reset();
        WorldServer w=s.instance.get();
        if (w==null) return;
        int id=w.provider.dimensionId;
        try {
            s.cancelled=false;
            if (!supported() || !SuBindings.installed()) { fail(s,id,"version or missing SU gate"); return; }
            if (!safe(w,s)) { defer(s,id); return; }
            try {
                if (backupInProgress()) {
                    FMLLog.info("[NutSleep] dim=%d backup active",id);
                    defer(s,id);
                    return;
                }
            } catch (ReflectiveOperationException | IllegalStateException | SecurityException unknown) {
                fail(s,id,"unverified backup state");
                return;
            }
            if (Files.exists(record(w),LinkOption.NOFOLLOW_LINKS)) { fail(s,id,"pending record"); return; }
            s.tickets=ForgeChunkManager.nutTickets(w);
            if (s.tickets.isEmpty() || w.getPersistentChunks().isEmpty()) { s.grace=600; return; }
            s.targets=anchors(w,s.tickets);
            s.hasSu=hasSu(s.tickets);
            s.bindings=new SuBindings(w,s.tickets);
            s.busy=0;
            s.failures=w.theChunkProviderServer.nutSaveErrors();
            if (s.failures!=0) { fail(s,id,"prior write failure"); return; }
            for (Object value:w.theChunkProviderServer.loadedChunks.toArray()) {
                Chunk c=(Chunk)value;
                if (c==null || c.worldObj!=w || !c.isChunkLoaded) { fail(s,id,"unstable chunks"); return; }
                c.setChunkModified();
            }
            saving=s;
            long start=System.nanoTime();
            boolean done;
            try { done=MinecraftServer.getServer().server.unloadWorld(w.getWorld(),true); }
            finally { policy.completed(System.nanoTime()); }
            if (done && s.marked && DimensionManager.getWorld(id)==null) {
                s.suspended=true;
                ForgeChunkManager.nutRetire(w);
                s.bindings.retire();
                FMLLog.info("[NutSleep] dim=%d detached anchors=%d ms=%d",id,s.targets.size(),(System.nanoTime()-start)/1000000);
                s.bind(null);
            } else fail(s,id,"detach cancelled");
        } catch (SuBindings.Pending pending) { defer(s,id); }
        catch (IOException failure) { fail(s,id,failure.getMessage()); }
        catch (ReflectiveOperationException | IllegalStateException problem) {
            if (saving!=null && !(problem instanceof ReflectiveOperationException)) throw (IllegalStateException)problem;
            fail(s,id,"SU cache check");
        }
        finally { saving=null; s.bindings=null; s.targets=null; s.tickets=null; s.expectedTickets=null; s.marked=false; }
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
            int count=0;
            NBTTagList groups=nbt.getTagList("TicketList",10);
            for (int i=0;i<groups.tagCount();i++) count+=groups.getCompoundTagAt(i).getTagList("Tickets",10).tagCount();
            if (count!=s.tickets.size()) return reject(id,"ticket count");
            s.bindings=new SuBindings(w,s.tickets);
            SleepRecord.write(path,id,s.targets,s.hasSu);
            s.marked=true;
            return true;
        } catch (IOException | ReflectiveOperationException | IllegalStateException failure) { fail(s,id,"checkpoint "+failure.getClass().getSimpleName()); return false; }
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
        if (DimensionManager.getWorld(id)!=w) return;
        State s=track(id,w);
        if (s==null) return;
        s.detector.reset();
        s.grace=60;
        if (candidate==s) candidate=null;
        if (saving==s) { s.cancelled=true; return; }
        if (!(AUTO || RECOVER) || s.visiting!=0 || !supported() || s.blocked) return;
        try {
            Path path=record(w);
            if (!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) {
                if (s.suspended) fail(s,id,"missing recovery record");
                return;
            }
            SleepRecord recovery=SleepRecord.load(path,id);
            Set<Anchor> loc=recovery.anchors;
            s.hasSu=recovery.su;
            AnvilChunkLoader loader=(AnvilChunkLoader)w.theChunkProviderServer.currentChunkLoader;
            for (Anchor a:loc) if (!loader.chunkExists(w,a.x>>4,a.z>>4)) throw new IOException("Missing anchor chunk");
            for (Anchor a:loc) {
                w.theChunkProviderServer.loadChunk(a.x>>4,a.z>>4);
                if (!matching(w.getTileEntity(a.x,a.y,a.z),a)) throw new IOException("Missing anchor");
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
                    || !matching(w.getTileEntity(a.x,a.y,a.z),a)) {
                s.visiting=0;
                s.targets=null;
                fail(s,id,"anchor changed during admission");
                return;
            }
            w.theChunkProviderServer.loadChunk(a.x>>4,a.z>>4);
        }
        s.permitted=new HashSet<>(s.targets);
        s.suspended=false;
        s.visiting=3;
        s.retries=0;
        try { SuBindings.refresh(); }
        catch (ReflectiveOperationException problem) { fail(s,id,"SU refresh"); }
    }

    public static boolean visiting(TileEntity te,World w) {
        if (!(w instanceof WorldServer) || Thread.currentThread()!=MinecraftServer.getServer().primaryThread) return false;
        boolean world=WORLD.equals(te.getClass().getName());
        if (!world && !PASSIVE.equals(te.getClass().getName())) return false;
        State s=states.get(w.provider.dimensionId);
        return s!=null && s.visiting>0 && s.instance.get()==w && !te.isInvalid() && s.permitted.remove(new Anchor(te.xCoord,te.yCoord,te.zCoord,world));
    }
}