package io.github.crucible.nut;

import cpw.mods.fml.common.eventhandler.ASMEventHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class ServerEventTest {
    private static final AtomicInteger calls = new AtomicInteger();

    @SubscribeEvent public void onTick(TickEvent event) { calls.incrementAndGet(); }

    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        TickProfile p = TickProfile.ACTIVE;
        require(p != null);
        TickEvent.ServerTickEvent start = new TickEvent.ServerTickEvent(TickEvent.Phase.START);
        TickEvent.ServerTickEvent end = new TickEvent.ServerTickEvent(TickEvent.Phase.END);
        Method method = ServerEventTest.class.getMethod("onTick", TickEvent.class);
        ASMEventHandler handler = new ASMEventHandler(new ServerEventTest(), method, null);
        ASMEventHandler nested = new ASMEventHandler(event -> {
            calls.incrementAndGet();
            handler.invoke(start);
        }, null, method, null, "private detector");
        RuntimeException failure = new IllegalArgumentException("probe");
        ASMEventHandler broken = new ASMEventHandler(event -> { throw failure; }, null, method, null, "private detector");
        handler.invoke(start);
        p.beginServer(false);
        handler.invoke(end); // wrong phase
        Thread worker = new Thread(() -> handler.invoke(start));
        worker.start();
        worker.join();
        p.beginServer(false);
        handler.invoke(start); // nested dispatch
        p.endServer();
        nested.invoke(start); // nested callback
        try {
            broken.invoke(start);
            throw new AssertionError("exception swallowed");
        } catch (RuntimeException e) {
            require(e == failure);
        }
        handler.invoke(start);
        p.endServer();
        p.beginWorld(31);
        handler.invoke(start);
        p.endWorld(300);
        p.beginServer(true);
        handler.invoke(end);
        p.endServer();
        handler.invoke(end);
        require(calls.get() == 10);
        Field f = TickProfile.class.getDeclaredField("active");
        f.setAccessible(true);
        ProfileWindow window = (ProfileWindow) f.get(p);
        List<String> lines = new ArrayList<>();
        window.publish(lines::add, 8, 1);
        boolean enabled = Boolean.getBoolean("nut.profileServerEvents");
        require(enabled == TickProfile.SERVER_EVENTS && !lines.toString().contains("private detector"));
        require(lines.get(0).contains("preCalls=1 postCalls=1") == enabled);
        if (enabled) {
            require(lines.get(0).contains("serverHandlers=4 ") && lines.get(0).contains("serverOverflow=0"));
            require(lines.stream().filter(s -> s.contains("[NutServerEvent]")).count() == 2);
            String base = " method=io.github.crucible.nut.ServerEventTest.onTick calls=";
            require(lines.toString().contains("phase=START" + base + "3 "));
            require(lines.toString().contains("phase=END" + base + "1 "));
        } else {
            require(!lines.toString().contains("[NutServerEvent]"));
        }
        require(window.listenerCalls == 0);
        window.clear();
        lines.clear();
        window.publish(lines::add, 8, 1);
        require(!lines.toString().contains("[NutServerEvent]"));
        if (enabled) require(lines.get(0).contains("serverHandlers=0 serverHandlerNs=0"));
        p.close();
        require(p.await(5000));
        System.out.println("PASS: server events, outer phase, nesting, failures, foreign exclusion, reset " + enabled);
    }
}
