package io.github.crucible.nut;

import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.NetworkSystem;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.IChatComponent;

import static io.github.crucible.nut.StallWatch.*;

/** Run only against the deobfuscated development JAR in a disposable directory.
 * No port, real player or external server. All packets stay inside EmbeddedChannel. */
public final class StallDispatch {
    private final NetworkSystem network = new NetworkSystem(null);
    private final NetworkManager manager = new NetworkManager(false);
    private final EmbeddedChannel channel = new EmbeddedChannel(manager);
    private final Handler handler = new Handler();
    private final List<NetworkManager> connections;
    private int seq;
    private StallWatch w;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void delay() {
        try {
            Thread.sleep(700);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Handler implements INetHandler {
        int calls, next, transitions, closed, ticks, urgent;
        boolean slowTick, slowClose, failClose;
        public void onConnectionStateTransition(EnumConnectionState a, EnumConnectionState b) {
            ++transitions;
        }
        public void onNetworkTick() {
            if (slowTick) delay();
            ++ticks;
        }
        public void onDisconnect(IChatComponent reason) {
            ++closed;
            if (slowClose) delay();
            if (failClose) throw new IllegalStateException("expected disposable disconnect");
        }
        public String toString() { return "neverRecordHandler"; }
    }

    private static final class Message extends Packet {
        final int n;
        final boolean slow;
        Message(int n, boolean slow) { this.n = n; this.slow = slow; }
        public void readPacketData(PacketBuffer b) { throw new AssertionError(); }
        public void writePacketData(PacketBuffer b) { throw new AssertionError(); }
        public String toString() { return "neverRecordPacket"; }
        public boolean hasPriority() { return n == -1; }
        public void processPacket(INetHandler h) {
            if (n == -2) throw new IllegalArgumentException("synthetic packet failure");
            Handler t = (Handler) h;
            if (n == -1) { ++t.urgent; return; }
            check(t.next++ == n, "packet order");
            if (slow) delay();
            ++t.calls;
        }
    }

    @SuppressWarnings("unchecked")
    private StallDispatch() throws Exception {
        Field f = NetworkSystem.class.getDeclaredField("networkManagers");
        f.setAccessible(true);
        connections = (List<NetworkManager>) f.get(network);
        check(connections.isEmpty(), "not isolated");
        manager.setNetHandler(handler);
        connections.add(manager);
    }

    private void step() {
        w = begin(++seq);
        try {
            mark(ENTRY);
            network.networkTick();
            mark(EXIT);
        } finally {
            if (w != null) w.finish();
        }
    }

    private void run() throws Exception {
        channel.writeInbound(new Message(-1, false));
        check(handler.urgent == 1, "priority callback");
        for (int i = 0; i < 1005; ++i) channel.writeInbound(new Message(i, false));
        check(handler.calls == 0, "queue bypassed");
        step();
        check(handler.calls == 1001 && handler.ticks == 1, "original drain bound");
        step();
        check(handler.calls == 1005 && handler.ticks == 2, "deferred queue");
        channel.writeInbound(new Message(1005, false));
        channel.config().setAutoRead(false);
        step();
        check(handler.calls == 1005 && handler.ticks == 3, "auto read off");
        channel.config().setAutoRead(true);
        manager.setConnectionState(EnumConnectionState.PLAY);
        channel.writeInbound(new Message(1005, true));
        step();
        check(handler.transitions == 1 && handler.calls == 1006, "connection state");
        handler.slowTick = true;
        step();
        handler.slowTick = false;
        CountDownLatch held = new CountDownLatch(1);
        Thread other = new Thread(() -> {
            synchronized (connections) {
                held.countDown();
                delay();
            }
        });
        other.start();
        check(held.await(3, TimeUnit.SECONDS), "monitor");
        step();
        other.join();
        check(handler.ticks == 6, "handler count");
        channel.writeInbound(new Message(-2, false));
        try {
            manager.processReceivedPackets();
            throw new AssertionError("lost packet exception");
        } catch (IllegalArgumentException expected) {
            check("synthetic packet failure".equals(expected.getMessage()), "propagation");
        }
        System.out.println("watchdogCleared=" + (org.spigotmc.WatchdogThread.currentPacket.get() == null));
        check(org.spigotmc.WatchdogThread.currentPacket.get() == null, "watchdog stale packet after dispatch");
        check(org.spigotmc.WatchdogThread.currentPlayer.get() == null, "watchdog stale handler after dispatch");
        handler.slowClose = true;
        handler.failClose = true;
        channel.finish();
        try {
            step();
            throw new AssertionError("lost disconnect exception");
        } catch (IllegalStateException ok) {
            check(ok.getMessage().equals("expected disposable disconnect"), "wrong error");
        }
        check(handler.closed == 1 && connections.isEmpty(), "disconnect cleanup");
        stop();
        if (ENABLED) {
            Field worker = StallWatch.class.getDeclaredField("worker");
            worker.setAccessible(true);
            ((Thread) worker.get(w)).join(5000);
            check(!((Thread) worker.get(w)).isAlive(), "worker");
        }
        System.out.println("PASS: queued=" + handler.calls + " urgent=" + handler.urgent + " ticks="
                + handler.ticks + " transitions=" + handler.transitions + " disconnect=" + handler.closed);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(".").toRealPath();
        check(Files.isRegularFile(dir.resolve(".nut-dispatch")) && !Files.exists(dir.resolve("server.properties")),
                "requires standalone dispatch fixture");
        Files.createDirectories(dir.resolve("logs"));
        new StallDispatch().run();
    }
}
