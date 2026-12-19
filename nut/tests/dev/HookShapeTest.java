import java.io.InputStream;
import java.nio.file.Paths;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Check the two instruction sequences matched by GTNH's MobiusCore at launch. */
public final class HookShapeTest {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static boolean load(AbstractInsnNode node, int local) {
        return node instanceof VarInsnNode && node.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) node).var == local;
    }

    private static void inspect(ZipFile jar, boolean forge) throws Exception {
        String prefix = "cpw/mods/fml/common/eventhandler/";
        String name = forge ? prefix + "ASMEventHandler" : "net/minecraft/world/World";
        String caller = forge ? "invoke" : "updateEntities";
        String target = forge ? prefix + "IEventListener" : "net/minecraft/tileentity/TileEntity";
        String callee = forge ? "invoke" : "updateEntity";
        ClassNode clazz = new ClassNode();
        try (InputStream input = jar.getInputStream(jar.getEntry(name + ".class"))) {
            new ClassReader(input).accept(clazz, 0);
        }
        int count = 0;
        for (Object method : clazz.methods) {
            MethodNode m = (MethodNode) method;
            if (!m.name.equals(caller)) continue;
            for (AbstractInsnNode node : m.instructions.toArray()) {
                if (!(node instanceof MethodInsnNode)) continue;
                MethodInsnNode call = (MethodInsnNode) node;
                if (!target.equals(call.owner) || !callee.equals(call.name)) continue;
                ++count;
                AbstractInsnNode prev = node.getPrevious();
                if (forge) {
                    require(node.getOpcode() == Opcodes.INVOKEINTERFACE && load(prev, 1), "handler arg");
                    AbstractInsnNode get = prev.getPrevious();
                    require(get instanceof FieldInsnNode && get.getOpcode() == Opcodes.GETFIELD
                            && ((FieldInsnNode) get).name.equals("handler") && load(get.getPrevious(), 0), "handler target");
                } else {
                    require(node.getOpcode() == Opcodes.INVOKEVIRTUAL && load(prev, 9)
                            && prev.getPrevious() instanceof LineNumberNode, "tile update frame");
                }
            }
        }
        require(count == 1, name + "." + caller + " expected one matched call, got " + count);
    }

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; ++i) {
            try (ZipFile jar = new ZipFile(Paths.get(args[i]).toFile())) {
                inspect(jar, true);
                // Minecraft classes ship as binary patches. Inspect the patched dev class.
                if (i == 0) inspect(jar, false);
            }
        }
        System.out.println("PASS: single FML wrapper and tile update injection points");
    }
}
