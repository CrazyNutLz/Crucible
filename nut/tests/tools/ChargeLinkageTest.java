import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;

/** Pass a test copy of EnderZoo 1.3.6. No mod static initialization or world creation. */
public final class ChargeLinkageTest {
    public static void main(String[] args) throws Exception {
        String ns = "crazypants.enderzoo.charge.";
        URL[] paths = {new File(args[0]).toURI().toURL()};
        ClassLoader parent = ChargeLinkageTest.class.getClassLoader();
        java.lang.reflect.Field field = Class.forName("io.github.crucible.nut.ChargeRead").getDeclaredField("KNOWN");
        field.setAccessible(true);
        ClassValue<?> known = (ClassValue<?>)field.get(null);
        try (URLClassLoader loader = new URLClassLoader(paths, parent) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.minecraft.client.")) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        }) {
            Class<?> reader = Class.forName(ns + "EntityPrimedCharge", false, loader);
            if (reader.getClassLoader() != loader || !Boolean.TRUE.equals(known.get(reader)))
                throw new AssertionError("original reader not identified");
            Class<?> register = Class.forName(ns + "ChargeRegister", false, loader);
            Method lookup = register.getMethod("getCharge", int.class);
            Class<?> api = lookup.getReturnType();
            Method getter = api.getMethod("getID");
            if (!api.getName().equals(ns + "ICharge") || getter.getReturnType() != int.class)
                throw new AssertionError("unexpected charge API");
            for (String name : Arrays.asList("BlockConfusingCharge", "BlockConcussionCharge", "BlockEnderCharge")) {
                Class<?> block = Class.forName(ns + name, false, loader);
                if (block.getClassLoader() != loader || !api.isAssignableFrom(block))
                    throw new AssertionError("unverified implementation");
                try {
                    block.getMethod("getID");
                    throw new AssertionError("missing negative control");
                } catch (NoClassDefFoundError expected) {
                    if (!expected.getMessage().startsWith("net/minecraft/client/")) throw expected;
                }
            }
        }
        // Simulate an unexpected resource without modifying the mod or executing its initializer.
        try (URLClassLoader changed = new URLClassLoader(paths, parent) {
            @Override public java.io.InputStream getResourceAsStream(String name) {
                if (name.endsWith("/EntityPrimedCharge.class")) return new java.io.ByteArrayInputStream(new byte[]{1});
                return super.getResourceAsStream(name);
            }
        }) {
            Class<?> reader = Class.forName(ns + "EntityPrimedCharge", false, changed);
            if (reader.getClassLoader() != changed || !Boolean.FALSE.equals(known.get(reader)))
                throw new AssertionError("unexpected reader accepted");
        }
        System.out.println("PASS: pinned reader, unknown resource rejected, three concrete lookups need client "
                + "classes, registry interface resolves server-side");
    }
}
