package nut.labmeter;

import java.io.File;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Optional startup-only instrumentation for a disposable matrix lab, never a release dependency.
 * Package this class alone with Premain-Class and the lab counter jar in Boot-Class-Path.
 * The ASM reader has its own class loader, away from both Forge and plugins.
 */
public final class MatrixAgent {
    public static void premain(String args, Instrumentation inst) throws Exception {
        Path root = new File(".").getCanonicalFile().toPath();
        if (!root.toString().equals(System.getProperty("nut.lab.root"))
                || !root.getFileName().toString().startsWith("nut-pack-")
                || !Files.readString(root.resolve(".isolated")).equals("256")
                || !Files.readString(root.resolve(".matrix")).equals("profile")
                || Integer.getInteger("nut.profileTicks", 0) != 400
                || Integer.getInteger("nut.tickReport", 0) != 400)
            throw new IllegalStateException("isolated synthetic profile required");
        Properties props = new Properties();
        try (var in = Files.newInputStream(root.resolve("server.properties"))) {
            props.load(in);
        }
        if (!"127.0.0.1".equals(props.getProperty("server-ip"))
                || !"35978".equals(props.getProperty("server-port"))
                || !"true".equals(props.getProperty("white-list"))
                || !"false".equals(props.getProperty("enable-query"))
                || !"false".equals(props.getProperty("enable-rcon")))
            throw new IllegalStateException("wrong server properties");
        Path asm = root.resolve("libraries/org/ow2/asm");
        URL[] urls = {root.resolve("matrix-weaver.jar").toUri().toURL(),
                asm.resolve("asm/9.9.1/asm-9.9.1.jar").toUri().toURL(),
                asm.resolve("asm-tree/9.9.1/asm-tree-9.9.1.jar").toUri().toURL()};
        for (URL u : urls) {
            Path p = Path.of(u.toURI());
            if (!p.toRealPath().equals(p) || !Files.isRegularFile(p)) throw new IllegalStateException("invalid component");
        }
        ClassLoader privateLoader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        Class<?> hooks = Class.forName("nut.labmeter.MatrixWeaver", true, privateLoader);
        if (MatrixCounters.class.getClassLoader() != null || hooks.getClassLoader() != privateLoader)
            throw new IllegalStateException("unshared counters or wrong tooling");
        MatrixCounters.init();
        inst.addTransformer((ClassFileTransformer) hooks.getConstructor().newInstance(), false);
        System.out.println("NutMeter armed in isolated lab");
    }
}
