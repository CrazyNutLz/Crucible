import com.google.common.collect.HashBiMap;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;
import net.md_5.specialsource.InheritanceMap;
import net.md_5.specialsource.JarMapping;
import net.md_5.specialsource.transformer.MavenShade;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import thermos.ThermosRemapper;

/** Optional offline link check. Reads class files, never loads or executes plugin code. */
public final class LegacyMappingTest {
    static final String PREFIX = "net/minecraft/server/v1_7_R3/";
    static final String OWNER = PREFIX + "WorldServer";
    static final String WORLD = "net/minecraft/world/World";
    static final String BLOCK = "Lnet/minecraft/block/Block;";
    static final String UPDATE = "(IIIL" + PREFIX + "Block;)V";
    static final List<String> ORIGINAL = Arrays.asList("notify(III)V", "update(III" + BLOCK + ")V");
    static final List<String> FIXED = Arrays.asList("func_147471_g(III)V", "func_147444_c(III" + BLOCK + ")V");

    private static BufferedReader input(ZipFile zip, String path) throws Exception {
        return new BufferedReader(new InputStreamReader(zip.getInputStream(zip.getEntry(path)), StandardCharsets.UTF_8));
    }

    static void load(ZipFile jar, String version, JarMapping m) throws Exception {
        try (BufferedReader file = input(jar, "mappings/"+version+"/cb2numpkg.srg")) {
            m.loadMappings(file, new MavenShade(Collections.singletonMap(
                    "net.minecraft.server", "net.minecraft.server." + version)), null, false);
        }
    }

    static List<String> inspect(byte[] transformed) {
        ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);
        List<String> calls = new ArrayList<>();
        for (Object entry : node.methods) {
            MethodNode method = (MethodNode)entry;
            if (!method.name.equals("setSafely")) continue;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode)) continue;
                MethodInsnNode call = (MethodInsnNode)insn;
                if (call.owner.equals(WORLD + "Server") && (call.desc.equals("(III)V")
                        || call.desc.equals("(III" + BLOCK + ")V"))) calls.add(call.name + call.desc);
            }
        }
        return calls;
    }

    static void check(boolean ok, Object message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        try (ZipFile core = new ZipFile(args[0]); ZipFile plugin = new ZipFile(args[1])) {
            JarMapping current = new JarMapping();
            load(core, "v1_7_R4", current);
            InheritanceMap inherit = new InheritanceMap();
            try (BufferedReader file = input(core, "mappings/v1_7_R4/nms.inheritmap")) {
                inherit.load(file, HashBiMap.create(current.classes).inverse());
            }
            JarMapping legacy = new JarMapping();
            load(core, "v1_7_R4", legacy);
            load(core, "v1_7_R3", legacy);
            legacy.setInheritanceMap(inherit);
            byte[] source;
            try (InputStream in = plugin.getInputStream(plugin.getEntry(
                    "com/sk89q/worldedit/bukkit/DefaultNmsBlock.class"))) {
                java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0;) data.write(buf, 0, n);
                source = data.toByteArray();
            }
            ThermosRemapper remapper = new ThermosRemapper(legacy);
            List<String> before = inspect(remapper.remapClassFile(source, net.md_5.specialsource.repo.RuntimeRepo.getInstance()));
            System.out.println("Inherited lookup " + before);
            check(before.equals(ORIGINAL), before);
            int count = legacy.methods.size();
            ThermosRemapper.legacyWorldUpdates(legacy);
            ThermosRemapper.legacyWorldUpdates(legacy);
            List<String> after = inspect(remapper.remapClassFile(source, net.md_5.specialsource.repo.RuntimeRepo.getInstance()));
            check(after.equals(FIXED), after);
            check(legacy.methods.size() == count + 2, "unexpected new mappings");
            // The packaged server stores vanilla classes as binpatches. Verify
            // the R4 SRG targets against the corresponding real merged dev methods.
            JarMapping dev = new JarMapping();
            try (BufferedReader file = input(core, "mappings/v1_7_R4/cb2pkgmcp.srg")) {
                dev.loadMappings(file, new MavenShade(Collections.singletonMap(
                        "net.minecraft.server", "net.minecraft.server.v1_7_R4")), null, false);
            }
            ClassNode world = new ClassNode();
            try (InputStream in = LegacyMappingTest.class.getResourceAsStream("/" + WORLD + ".class")) {
                new ClassReader(in).accept(world, ClassReader.SKIP_CODE);
            }
            List<String> api = new ArrayList<>();
            for (Object entry : world.methods) {
                MethodNode m = (MethodNode)entry;
                if ((m.access & 1) != 0) api.add(m.name + m.desc);
            }
            String parent = "net/minecraft/server/v1_7_R4/World/";
            int i = 0;
            for (String signature : new String[]{"notify (III)V", "update " + UPDATE.replace("v1_7_R3", "v1_7_R4")}) {
                String descriptor = signature.substring(signature.indexOf('(')).replace("server/v1_7_R4", "block");
                check((current.methods.get(parent + signature) + descriptor).equals(after.get(i++)), signature);
                check(api.contains(dev.methods.get(parent + signature) + descriptor), "missing dev target " + signature);
            }
            JarMapping untouched = new JarMapping();
            ThermosRemapper.legacyWorldUpdates(untouched);
            check(untouched.methods.isEmpty(), "missing mappings invented");
            String existing = OWNER + "/notify (III)V";
            legacy.methods.put(existing, "custom");
            ThermosRemapper.legacyWorldUpdates(legacy);
            check("custom".equals(legacy.methods.get(existing)), "explicit mapping overwritten");
            System.out.println("PASS: WorldEdit v1_7_R3 setSafely -> " + after);
        }
    }
}
