package thermos;

import net.md_5.specialsource.JarMapping;
import net.md_5.specialsource.JarRemapper;

public class ThermosRemapper extends JarRemapper {
    public ThermosRemapper(JarMapping jarMapping) {
        super(jarMapping);
    }

    // The global inheritance table is shaded for v1_7_R4. WorldEdit 5.6.3
    // invokes two inherited v1_7_R3 World methods through WorldServer instead.
    // Resolve only these signatures from the already loaded parent mapping.
    public static void legacyWorldUpdates(JarMapping mapping) {
        String prefix = "net/minecraft/server/v1_7_R3/";
        inheritWorldMethod(mapping, prefix, "notify (III)V");
        inheritWorldMethod(mapping, prefix, "update (IIIL" + prefix + "Block;)V");
    }

    private static void inheritWorldMethod(JarMapping mapping, String prefix, String signature) {
        String method = mapping.methods.get(prefix + "World/" + signature);
        if (method != null) mapping.methods.putIfAbsent(prefix + "WorldServer/" + signature, method);
    }

    @Override
    public String mapSignature(String signature, boolean typeSignature) {
        try {
            return super.mapSignature(signature, typeSignature);
        } catch (Exception e) {
            return signature;
        }
    }
}
