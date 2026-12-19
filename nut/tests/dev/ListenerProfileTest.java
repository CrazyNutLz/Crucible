package io.github.crucible.nut;

import cpw.mods.fml.common.eventhandler.ASMEventHandler;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.IEventListener;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Direct FML wrappers, including the constructor used by Crucible plugins. */
public final class ListenerProfileTest {
    private static final AtomicInteger count = new AtomicInteger();

    @SubscribeEvent public void onTick(TickEvent.WorldTickEvent event) { count.incrementAndGet(); }

    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static ASMEventHandler wrapper(Method method, IEventListener callback) {
        return new ASMEventHandler(callback, ListenerProfileTest.class, method, null, "private-instance-label");
    }

    public static void main(String[] args) throws Exception {
        TickProfile profile = TickProfile.ACTIVE;
        require(profile != null);
        int stride = Integer.getInteger("nut.listenerStride", 0);
        Method method = ListenerProfileTest.class.getMethod("onTick", TickEvent.WorldTickEvent.class);
        ASMEventHandler ordinary = new ASMEventHandler(new ListenerProfileTest(), method, null);
        TickEvent.WorldTickEvent start = new TickEvent.WorldTickEvent(Side.SERVER, TickEvent.Phase.START, null);
        TickEvent.WorldTickEvent end = new TickEvent.WorldTickEvent(Side.SERVER, TickEvent.Phase.END, null);
        ordinary.invoke(start); // before any world
        profile.beginWorld(31);
        Thread other = new Thread(() -> ordinary.invoke(end));
        other.start();
        other.join();
        ordinary.invoke(new TickEvent.WorldTickEvent(Side.CLIENT, TickEvent.Phase.END, null));
        ASMEventHandler nested = wrapper(method, event -> {
            count.incrementAndGet();
            ordinary.invoke(end);
        });
        nested.invoke(start);
        RuntimeException cause = new IllegalStateException("listener fault");
        ASMEventHandler broken = wrapper(method, event -> { throw cause; });
        try {
            broken.invoke(end);
            throw new AssertionError("lost listener failure");
        } catch (RuntimeException caught) {
            require(caught == cause);
        }
        for (int i = 0; i < 510; i++) ordinary.invoke(i % 2 == 0 ? end : start);
        profile.endWorld(1000);
        ordinary.invoke(end);
        require(count.get() == 516);
        Field field = TickProfile.class.getDeclaredField("active");
        field.setAccessible(true);
        ProfileWindow window = (ProfileWindow) field.get(profile);
        List<String> rows = new ArrayList<>();
        window.publish(rows::add, 8, 1);
        require(!rows.toString().contains("private-instance-label"));
        if (stride == 0 || Integer.bitCount(stride) != 1 || stride > 65536) {
            require(window.listenerCalls == 0 && !rows.toString().contains("listenerStride="));
        } else {
            require(window.listenerCalls == 512 && window.listenerSamples == 512 / stride);
            require(rows.toString().contains("method=io.github.crucible.nut.ListenerProfileTest.onTick"));
            if (stride == 1) {
                require(rows.toString().contains("phase=START") && rows.toString().contains("phase=END"));
                require(rows.stream().filter(s -> s.contains("[NutListener]") && s.contains(" samples=256 ")).count() == 2);
            }
        }
        window.clear();
        require(window.listenerCalls == 0 && window.listenerSamples == 0 && window.listenerNanos == 0);
        profile.close();
        require(profile.await(5000));
        System.out.println("PASS: FML listener phase, nested, foreign, side, failure and unchanged invocation count " + stride);
    }
}
