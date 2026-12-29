import cpw.mods.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import org.objectweb.asm.commons.Remapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Run in a fresh JVM. The only global FML state here is the fixture's. */
public final class DescriptorTest {
    private static final FMLDeobfuscatingRemapper actual = FMLDeobfuscatingRemapper.INSTANCE;
    private static final Remapper control = new Remapper() {
        @Override public String map(String name) {
            return actual.map(name);
        }
    };

    private static Object apply(Remapper r, String value, int kind) {
        try {
            if (kind == 0) return r.mapType(value);
            if (kind == 1) return r.mapDesc(value);
            return r.mapMethodDesc(value);
        } catch (RuntimeException failure) {
            return failure.getClass();
        }
    }

    private static void same(String value, int kind) {
        Object expected = apply(control, value, kind);
        Object result = apply(actual, value, kind);
        if (!java.util.Objects.equals(expected, result)) {
            throw new AssertionError(kind + " " + value + " expected " + expected + " got " + result);
        }
    }

    private static void cases() {
        for (String value : new String[]{null, "", "X", "I", "[I", "[", "L", "Lx;", "Lx", "Lx$N;",
                "()V", "(Lx;)[Lx;", "([[I)J", "()[[I", "(V)V", "not valid", "[[Lx$N$M;",
                "[]", "$", "$$x", "x$y$N$M", "x/", "x$a/b", "x$1", "x" + "a".repeat(620),
                "(L" + "a".repeat(500) + ";)V"}) {
            for (int kind = 0; kind < 3; kind++) same(value, kind);
        }
    }

    private static void contention() throws Exception {
        // Aa and BB have equal String hashes. Check full keys under same-slot writes.
        if ("Aa".hashCode() != "BB".hashCode()) throw new AssertionError();
        var pool = Executors.newFixedThreadPool(3);
        try {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int n = i;
                jobs.add(() -> {
                    for (int k = 0; k < 8192; k++) {
                        String cl = ((k + n) & 1) == 0 ? "Aa" : "BB";
                        String nested = cl + "$" + (k & 8191);
                        same(nested, 0);
                        same("[L" + cl + ";", 1);
                        same("([L" + cl + ";I)Lx;", 2);
                        same("(Lx;)[[L" + nested + ";", 2);
                    }
                    return null;
                });
            }
            for (var task : pool.invokeAll(jobs)) task.get();
        } finally {
            pool.shutdown();
            if (!pool.awaitTermination(1, TimeUnit.MINUTES)) throw new AssertionError("workers");
        }
    }

    public static void main(String[] args) throws Exception {
        cases();
        for (int i : new int[]{0, 1, 0}) {
            actual.setupLoadOnly(args[i], false);
            String dst = i == 0 ? "first" : "second";
            if (!actual.mapDesc("Lx;").equals("L" + dst + "/X;")) throw new AssertionError("class generation");
            if (!actual.mapMethodDesc("([Lx;)Lx$1;").equals("([L" + dst + "/X;)L" + dst + "/X$1;"))
                throw new AssertionError("descriptor generation");
            cases();
            contention();
        }
        System.out.println("PASS descriptor mapping, owner changes, errors and collisions fast="
                + Boolean.getBoolean("nut.fastRemap"));
    }
}
