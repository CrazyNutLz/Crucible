import io.github.crucible.nut.ChargeRead;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;

/** Verify the packaged shim on the original server's obfuscated compound (dh). */
public final class ChargeInputTest {
    private static void probe(Class<?> reader, int id, boolean eligible) {
        dh data = new dh();
        data.a("chargeID", id);
        data.a("Fuse", (byte) 41);
        data.a("other", 92);
        dh result = ChargeRead.input(reader, data);
        boolean expected = Boolean.getBoolean("nut.enderZooChargeRead") && eligible;
        if ((result != data) != expected || data.c("charge") || result.c("charge") != expected
                || (expected && result.f("charge") != id) || result.f("chargeID") != id
                || result.d("Fuse") != 41 || result.f("other") != 92)
            throw new AssertionError("unexpected input for " + id + ", expected copy=" + expected);
        data.a("charge", 37);
        if (ChargeRead.input(reader, data) != data || data.f("charge") != 37)
            throw new AssertionError("overwrote existing state");
    }

    public static void main(String[] args) throws Exception {
        String ns = "crazypants.enderzoo.charge.";
        URL[] paths = {new File(args[1]).toURI().toURL(), new File(args[0]).toURI().toURL()};
        try (URLClassLoader lab = new URLClassLoader(paths, ChargeInputTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.endsWith(".AbsentClientClass")) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        }) {
            Class<?> reader = Class.forName(ns + "EntityPrimedCharge", false, lab);
            Class<?> registry = lab.loadClass(ns + "ChargeRegister");
            Class<?> api = lab.loadClass(ns + "ICharge");
            Class<?> block = lab.loadClass(ns + "BlockEnderCharge");
            if (!block.getProtectionDomain().getCodeSource().getLocation().equals(paths[0])
                    || !registry.getProtectionDomain().getCodeSource().getLocation().equals(paths[1]))
                throw new AssertionError("wrong fixture origin");
            Object instance = registry.getField("instance").get(null);
            Object first = block.getConstructor().newInstance();
            Object second = block.getConstructor().newInstance();
            registry.getMethod("registerCharge", api).invoke(instance, first);
            registry.getMethod("registerCharge", api).invoke(instance, second);
            try {
                block.getMethod("getID");
                throw new AssertionError("client dependency resolved");
            } catch (NoClassDefFoundError expected) {
                if (!expected.getMessage().endsWith("/AbsentClientClass")) throw expected;
            }
            probe(reader, 0, true);
            probe(reader, 1, true);
            probe(reader, 2, false);
            api.getMethod("setID", int.class).invoke(first, 99);
            probe(reader, 0, false);
        }
        System.out.println("PASS: packaged charge reader, real registry, absent client, invalid id, original NBT enabled="
                + Boolean.getBoolean("nut.enderZooChargeRead"));
    }
}
