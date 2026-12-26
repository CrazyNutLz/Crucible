import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;

/** Pass a test copy of EnderZoo 1.3.6. No mod static initialization or world creation. */
public final class ChargeLinkageTest {
    public static void main(String[] args) throws Exception {
        String ns = "crazypants.enderzoo.charge.";
        try (URLClassLoader loader = new URLClassLoader(new URL[]{new File(args[0]).toURI().toURL()},
                ChargeLinkageTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.minecraft.client.")) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        }) {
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
        System.out.println("PASS: three concrete lookups need client classes, registry interface resolves server-side");
    }
}
