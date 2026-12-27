package nut.test;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Only used inside the guarded, synthetic CandidateProbe test. A private
 * NetworkSystem with no endpoints, no MinecraftServer, and no real handler.
 * The synthetic delay is inside the first warm-up window. Never distribute.
 */
final class EmbeddedProbe {
    private final ClassLoader loader;
    private int received, ticks, disconnects;
    private final Object[] messages = new Object[55];

    EmbeddedProbe(ClassLoader loader) {
        this.loader = loader;
    }

    private Class<?> type(String name) throws Exception {
        return Class.forName(name, true, loader);
    }

    private static void need(boolean condition, String name) {
        if (!condition) throw new AssertionError("embedded " + name);
    }

    private Object call(Object proxy, Method method, Object[] args) throws Exception {
        switch (method.getName()) {
            case "func_147347_a":
                need(received < messages.length && messages[received] == args[0], "delivery order");
                if (++received == 1) Thread.sleep(740L);
                return null;
            case "func_147233_a": ++ticks; return null;
            case "func_147231_a": ++disconnects; return null;
            case "func_147232_a": return null;
            case "toString": return "embedded-only";
            case "hashCode": return System.identityHashCode(proxy);
            case "equals": return proxy == args[0];
            default: throw new AssertionError(method.getName());
        }
    }

    @SuppressWarnings("unchecked")
    String exercise(boolean diagnostic) throws Exception {
        Class<?> system = type("net.minecraft.network.NetworkSystem");
        Class<?> manager = type("net.minecraft.network.NetworkManager");
        Class<?> packet = type("net.minecraft.network.play.client.C03PacketPlayer");
        Class<?> play = type("net.minecraft.network.play.INetHandlerPlayServer");
        Class<?> netty = type("io.netty.channel.embedded.EmbeddedChannel");
        Class<?> wd = type("org.spigotmc.WatchdogThread");
        AtomicReference<?> current = (AtomicReference<?>) wd.getField("currentPacket").get(null);
        need(current.get() == null && ticks == 0 && received == 0, "busy");
        Object detached = system.getConstructor(type("net.minecraft.server.MinecraftServer"))
                .newInstance(new Object[] {null});
        Field list = system.getDeclaredField("field_151272_f");
        list.setAccessible(true);
        List<Object> only = (List<Object>) list.get(detached);
        need(only.isEmpty(), "list not empty");
        Object listener = Proxy.newProxyInstance(play.getClassLoader(), new Class<?>[] {play}, this::call);
        Object handler = manager.getConstructor(boolean.class).newInstance(false);
        Object pipeline = Array.newInstance(type("io.netty.channel.ChannelHandler"), 1);
        Array.set(pipeline, 0, handler);
        Method drain = system.getMethod("func_151269_c");
        Method inbound = netty.getMethod("writeInbound", Object[].class);
        Method close = netty.getMethod("finish");
        Class<?> watch = diagnostic ? type("io.github.crucible.nut.StallWatch") : null;
        Method mark = diagnostic ? watch.getMethod("mark", int.class) : null;
        int entry = diagnostic ? watch.getField("ENTRY").getInt(null) : 0;
        int scheduler = diagnostic ? watch.getField("SCHEDULER").getInt(null) : 0;
        Object channel = netty.getConstructor(pipeline.getClass()).newInstance(pipeline);
        boolean closed = false;
        try {
            manager.getMethod("func_150719_a", type("net.minecraft.network.INetHandler")).invoke(handler, listener);
            only.add(handler);
            for (int i = 0; i < messages.length; i++) messages[i] = packet.getConstructor().newInstance();
            inbound.invoke(channel, (Object) messages);
            need(received == 0, "not queued");
            if (diagnostic) mark.invoke(null, entry);
            drain.invoke(detached);
            int first = received;
            need(current.get() == null && ticks == 1 && first > 0, "first drain");
            drain.invoke(detached);
            need(current.get() == null && ticks == 2 && received == messages.length, "second drain");
            close.invoke(channel);
            closed = true;
            drain.invoke(detached);
            need(disconnects == 1 && only.isEmpty() && ticks == 2, "disconnect");
            return "embedded first=" + first + " next=" + (received - first)
                    + " ticks=" + ticks + " disconnect=" + disconnects;
        } finally {
            if (diagnostic) mark.invoke(null, scheduler);
            if (!closed) close.invoke(channel);
        }
    }
}
