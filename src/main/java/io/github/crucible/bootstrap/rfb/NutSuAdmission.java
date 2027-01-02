package io.github.crucible.bootstrap.rfb;

import com.gtnewhorizons.retrofuturabootstrap.api.*;
import java.util.jar.Manifest;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** A single pre-request gate. Never change claims, load flags or SU's permission calculation. */
public final class NutSuAdmission implements RfbClassTransformer {
    @Override public String id() { return "nut-su-admission"; }

    @Override public boolean shouldTransformClass(ExtensibleClassLoader loader, Context context, Manifest manifest,
            String name, ClassNodeHandle handle) {
        return "serverutils.data.ServerUtilitiesLoadedChunkManager".equals(name) && handle.isPresent();
    }
    @Override public boolean transformClassIfNeeded(ExtensibleClassLoader loader, Context context, Manifest manifest,
            String name, ClassNodeHandle handle) {
        ClassNode c=handle.getNode();
        if (c==null) return false;
        for (FieldNode field:c.fields) if ("nutSleepGate".equals(field.name)) return false;
        for (MethodNode m:c.methods) {
            if (!"forceChunk".equals(m.name) || !"(Lnet/minecraft/server/MinecraftServer;Lserverutils/data/ClaimedChunk;)V".equals(m.desc)
                    || (m.access & ACC_STATIC)!=0) continue;
            boolean position=false, dimension=false;
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode()==INVOKEVIRTUAL) {
                    MethodInsnNode call=(MethodInsnNode)insn;
                    position|="serverutils/data/ClaimedChunk".equals(call.owner) && "getPos".equals(call.name)
                            && "()Lserverutils/lib/math/ChunkDimPos;".equals(call.desc);
                } else if (insn.getOpcode()==GETFIELD) {
                    FieldInsnNode fld=(FieldInsnNode)insn;
                    dimension|="serverutils/lib/math/ChunkDimPos".equals(fld.owner) && "dim".equals(fld.name) && "I".equals(fld.desc);
                }
            }
            if (!position || !dimension) return false;
            InsnList code=new InsnList();
            LabelNode pass=new LabelNode();
            code.add(new VarInsnNode(ALOAD,2));
            code.add(new MethodInsnNode(INVOKEVIRTUAL,"serverutils/data/ClaimedChunk","getPos","()Lserverutils/lib/math/ChunkDimPos;",false));
            code.add(new FieldInsnNode(GETFIELD,"serverutils/lib/math/ChunkDimPos","dim","I"));
            code.add(new MethodInsnNode(INVOKESTATIC,"io/github/crucible/nut/PrivateSleep","holdSu","(I)Z",false));
            code.add(new JumpInsnNode(IFEQ,pass));
            code.add(new InsnNode(RETURN));
            code.add(pass);
            code.add(new FrameNode(F_SAME,0,null,0,null));
            m.instructions.insert(code);
            c.fields.add(new FieldNode(ACC_STATIC|ACC_PUBLIC|ACC_FINAL|ACC_SYNTHETIC,"nutSleepGate","Z",null,1));
            m.maxStack=Math.max(1,m.maxStack);
            System.out.println("[NutSleep] installed SU admission hook");
            return true;
        }
        return false;
    }
}