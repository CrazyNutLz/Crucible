package nut.labmeter;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Only allowlisted server, Forge and Nut classes. No retransformation and no
 * changes to class structure, method arguments, branch conditions or return values.
 * Time nested operations inclusively. All timing runs are separate from the A/B/C.
 */
public final class MatrixWeaver implements ClassFileTransformer, Opcodes {
    private static final String MC = "net/minecraft/", WS = MC + "world/",
            ANVIL = WS + "chunk/storage/AnvilChunkLoader", STORE = WS + "storage/",
            REGION = WS + "chunk/storage/RegionFile", NUT = "io/github/crucible/nut/",
            GZIP = NUT + "ParallelGzip", NBT = MC + "nbt/CompressedStreamTools",
            OWNER = "nut/labmeter/MatrixCounters", FORGE = "net/minecraftforge/common/ForgeChunkManager";
    private static final Map<String, Map<String, Integer>> hooks = new HashMap<>();
    private static int next;

    private static int label(String name) {
        MatrixCounters.label(++next, name);
        return next;
    }

    private static int timed(String owner, String method, String name) {
        int id = label(name);
        hooks.computeIfAbsent(owner, key -> new HashMap<>()).put(method, id);
        return id;
    }

    private static final int residence = label("pendingResidence");
    private static final int monitor = label("anvilMonitor");
    private static final int fileQueueLock = label("fileQueueLock");
    private static final int handoff = label("chunkDataEvent");
    private static final int worldEvent = label("worldSaveEvent");
    private static final int open = label("streamOpen");
    private static final int rename = label("levelRotation");
    private static final int disk = label("randomFileWrite");
    private static final int seek = label("randomFileSeek");
    private static final int gzipDisk = label("gzipWrite");
    private static final int gzipClose = label("outputClose");
    private static final int regionCall = label("regionCall");
    private static final int wait = label("futureGet");
    private static final int data = label("encoder");
    private static final int written = timed(ANVIL, "func_75821_a", "writePending");
    private static final int save = timed(WS + "WorldServer", "func_73044_a", "saveAllChunks");
    private static final int snapshot = timed(ANVIL, "func_75816_a", "anvilSave");

    static {
        timed(MC + "server/MinecraftServer", "func_71267_a", "saveWorlds");
        timed(WS + "WorldServer", "func_73042_a", "saveLevel");
        timed(WS + "gen/ChunkProviderServer", "func_73151_a", "saveChunks");
        timed(STORE + "SaveHandler", "func_75762_c", "sessionLock");
        timed(STORE + "SaveHandler", "func_75755_a", "worldInfo");
        timed(STORE + "MapStorage", "func_75744_a", "mapStorage");
        timed(STORE + "ThreadedFileIOBase", "func_75735_a", "queueIO");
        timed(STORE + "ThreadedFileIOBase", "func_75734_a", "waitForFinish");
        timed(REGION + "Cache", "func_76551_a", "clearRegions");
        timed(REGION, "<init>", "openRegion");
        timed(WS + "chunk/storage/AnvilSaveHandler", "func_75759_a", "flush");
        timed("cpw/mods/fml/common/FMLCommonHandler", "handleWorldDataSave", "fmlHandler");
        timed("cpw/mods/fml/common/FMLContainer", "getDataForWriting", "fmlWrite");
        timed(NUT + "RegistryBatch", "reuse", "registryCompare");
        timed(NUT + "RegistryBatch", "capture", "registryCapture");
        timed("cpw/mods/fml/common/registry/GameData", "buildItemDataList", "registryBuild");
        timed(MC + "nbt/NutItemData", "writePacked", "packedList");
        timed(NBT, "func_74799_a", "gzipNbt");
        timed(NBT, "func_74800_a", "rootNbt");
        timed(FORGE, "saveWorld", "saveTickets");
        timed(FORGE, "getPersistentChunksFor", "ticketRead");
        timed("net/minecraftforge/common/DimensionManager", "getWorld", "dimensionLookup");
        timed(WS + "WorldServer", "func_72939_s", "entityGate");
        timed(WS + "World", "func_72904_c", "rangeCheck");
        timed(ANVIL, "func_75820_a", "snapshot");
        timed(ANVIL, "func_75824_a", "enqueue");
        timed(REGION, "func_76706_a", "writeRegion");
        timed(REGION + "Cache", "func_76552_d", "regionStream");
        timed(NUT + "ChunkDeflater", "close", "zlibClose");
        timed(GZIP, "writeFile", "gzipFile");
        timed(GZIP, "compress", "workerCompress");
        timed(GZIP, "deflate", "workerDeflate");
        timed(GZIP, "finish", "gzipFinish");
        timed(GZIP + "$Payload", "writeTo", "sharedWrite");
        timed(WS + "World", "func_72903_x", "selectActive");
        timed(WS + "WorldServer", "func_147456_g", "activeTick");
        timed(WS + "WorldServer", "func_72955_a", "scheduled");
        timed(WS + "gen/ChunkProviderServer", "func_73156_b", "unloadChunks");
        timed(MC + "server/management/PlayerManager", "func_72693_b", "playerChunks");
        timed(MC + "entity/EntityTracker", "func_72788_a", "tracker");
        timed(WS + "World", "func_72939_s", "entityAndTile");
        hooks.put(ANVIL + "$PendingChunk", Map.of());
        hooks.put(REGION + "$ChunkBuffer", Map.of());
        hooks.put(GZIP + "$Part", Map.of());
    }

    private static InsnList call(String method, int id) {
        InsnList ops = new InsnList();
        if (id != 0) ops.add(new IntInsnNode(BIPUSH, id));
        ops.add(new MethodInsnNode(INVOKESTATIC, OWNER, method, id == 0 ? "()V" : "(I)V", false));
        return ops;
    }

    private static InsnList reference(boolean start) {
        InsnList ops = new InsnList();
        ops.add(new VarInsnNode(ALOAD, start ? 1 : 0));
        if (start) ops.add(new IntInsnNode(BIPUSH, residence));
        ops.add(new MethodInsnNode(INVOKESTATIC, OWNER, start ? "dequeue" : "enqueue",
                start ? "(Ljava/lang/Object;I)V" : "(Ljava/lang/Object;)V", false));
        return ops;
    }

    private static InsnList observeSave(String method, boolean decision) {
        InsnList ops = new InsnList();
        // Leave the original boolean on the stack for the vanilla branch.
        if (decision) ops.add(new org.objectweb.asm.tree.InsnNode(DUP));
        ops.add(new VarInsnNode(ALOAD, 0));
        ops.add(new MethodInsnNode(INVOKESTATIC, OWNER, method,
                decision ? "(ZLjava/lang/Object;)V" : "(Ljava/lang/Object;)V", false));
        return ops;
    }

    private static int around(String owner, int id, MethodInsnNode op) {
        if (op.name.equals("post")) return id == save ? worldEvent : id == snapshot ? handoff : 0;
        if (op.owner.equals("java/io/File") && owner.equals(STORE + "SaveHandler")
                && (op.name.equals("renameTo") || op.name.equals("delete") || op.name.equals("exists"))) return rename;
        if (op.owner.equals("java/io/RandomAccessFile") && owner.equals(REGION)) {
            if (op.name.startsWith("write")) return disk;
            if (op.name.equals("seek")) return seek;
        }
        if (owner.startsWith(GZIP)) {
            if (op.owner.equals("java/io/OutputStream")) {
                if (op.name.equals("write")) return gzipDisk;
                if (op.name.equals("close")) return gzipClose;
            }
            if (op.owner.equals(GZIP + "$Encoder") && op.name.equals("write")) return data;
            if (op.name.equals("get") && op.owner.startsWith("java/util/concurrent/")) return wait;
        }
        if (op.owner.equals(REGION) && op.name.equals("func_76706_a")) return regionCall;
        return 0;
    }

    private static void observe(String owner, MethodNode m) {
        int id = hooks.get(owner).getOrDefault(m.name, 0);
        if (m.instructions.size() == 0) return;
        AbstractInsnNode[] original = m.instructions.toArray();
        boolean pump = owner.equals(STORE + "ThreadedFileIOBase");
        boolean barrier = pump && m.name.equals("func_75734_a");
        if (barrier) m.instructions.insert(call("waitPoint", 1));
        if (owner.equals(MC + "server/MinecraftServer") && m.name.equals("func_71217_p"))
            m.instructions.insert(call("tick", 0));
        if (owner.equals(WS + "World") && m.name.equals("func_72939_s") && m.desc.equals("()V"))
            m.instructions.insert(call("entityBody", 0));
        if (id != 0) {
            m.instructions.insert(call("begin", id));
            if (id == written) m.instructions.insert(reference(true));
            if (id == save) m.instructions.insert(observeSave("saveEntry", false));
        }
        for (AbstractInsnNode op : original) {
            int code = op.getOpcode();
            if (code >= IRETURN && code <= RETURN) {
                if (owner.equals(ANVIL + "$PendingChunk") && m.name.equals("<init>"))
                    m.instructions.insertBefore(op, reference(false));
                if (id != 0) m.instructions.insertBefore(op, call("end", id));
                if (id == written) m.instructions.insertBefore(op, call("written", 0));
                if (barrier) m.instructions.insertBefore(op, call("waitPoint", -1));
            }
            if (code == MONITORENTER && (owner.equals(ANVIL) || pump)) {
                int target = pump ? fileQueueLock : monitor;
                m.instructions.insertBefore(op, call("begin", target));
                m.instructions.insert(op, call("end", target));
            }
            if (op instanceof TypeInsnNode type && code == NEW && type.desc.equals("java/io/FileOutputStream"))
                m.instructions.insertBefore(op, call("begin", open));
            if (op instanceof MethodInsnNode invoke) {
                if (pump && invoke.name.equals("func_75814_c") && invoke.desc.equals("()Z")
                        && invoke.getOpcode() == INVOKEINTERFACE) {
                    InsnList probe = new InsnList();
                    probe.add(new org.objectweb.asm.tree.InsnNode(DUP));
                    probe.add(new MethodInsnNode(INVOKESTATIC, OWNER, "task", "(Ljava/lang/Object;)V", false));
                    m.instructions.insertBefore(op, probe);
                    m.instructions.insert(op, call("taskDone", 0));
                }
                if (invoke.name.equals("<init>") && invoke.owner.equals("java/io/FileOutputStream"))
                    m.instructions.insert(op, call("end", open));
                if (id == save && invoke.name.equals("func_73157_c") && invoke.desc.equals("()Z"))
                    m.instructions.insert(op, observeSave("saveGate", true));
                int target = around(owner, id, invoke);
                if (target == worldEvent) m.instructions.insert(op, observeSave("savePosted", false));
                if (target == 0) continue;
                m.instructions.insertBefore(op, call("begin", target));
                m.instructions.insert(op, call("end", target));
            }
        }
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> old,
                                      ProtectionDomain domain, byte[] bytes) {
        if (old != null || !hooks.containsKey(name)) return null;
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);
            if (!name.equals(node.name)) throw new IllegalStateException("class mismatch");
            for (MethodNode method : node.methods) observe(name, method);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            return writer.toByteArray();
        } catch (Throwable failure) {
            MatrixCounters.invalid();
            failure.printStackTrace();
            return null;
        }
    }
}
