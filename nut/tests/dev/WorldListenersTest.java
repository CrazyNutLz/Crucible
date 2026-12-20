package io.github.crucible.nut;

import cpw.mods.fml.common.eventhandler.ASMEventHandler;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.IEventListener;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;

import java.lang.reflect.Method;

public final class WorldListenersTest {
    @SubscribeEvent public void onTick(TickEvent.WorldTickEvent event) {}

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static String run(boolean split) throws Exception {
        TickEvent.WorldTickEvent event = new TickEvent.WorldTickEvent(Side.SERVER, TickEvent.Phase.END, null);
        Method target = WorldListenersTest.class.getMethod("onTick", TickEvent.WorldTickEvent.class);
        StringBuilder log = new StringBuilder();
        IEventListener[] hooks = new IEventListener[7];
        hooks[0] = EventPriority.HIGHEST;
        hooks[1] = new ASMEventHandler(e -> {
            require(e == event);
            log.append(e.getPhase());
            hooks[3] = current -> log.append("/new");
        }, new Object(), target, null, "normal");
        hooks[2] = EventPriority.NORMAL;
        hooks[3] = e -> log.append("/old");
        hooks[4] = new ASMEventHandler(e -> {}, new Object(), target, null, "override") {
            @Override public void invoke(Event e) {
                log.append("/override:").append(e.getPhase());
            }
        };
        IllegalArgumentException sentinel = new IllegalArgumentException();
        hooks[5] = e -> { throw sentinel; };
        hooks[6] = e -> log.append("/unexpected");
        int i = 0;
        try {
            for (; i < hooks.length; i++) {
                if (split) WorldListeners.invoke(hooks[i], event);
                else hooks[i].invoke(event);
            }
            throw new AssertionError("fault not propagated");
        } catch (IllegalArgumentException ex) {
            require(ex == sentinel && i == 5);
        }
        return log.toString();
    }

    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.getBoolean("nut.worldListeners");
        for (TickEvent.Phase phase : TickEvent.Phase.values()) {
            require(WorldListeners.accepts(new TickEvent.WorldTickEvent(Side.SERVER, phase, null)) == enabled);
            require(!WorldListeners.accepts(new TickEvent.WorldTickEvent(Side.CLIENT, phase, null)));
            require(!WorldListeners.accepts(new TickEvent.WorldTickEvent(Side.SERVER, phase, null) {}));
            require(!WorldListeners.accepts(new TickEvent.ServerTickEvent(phase)));
        }
        String baseline = run(false);
        require(baseline.equals("HIGHEST/new/override:NORMAL") && baseline.equals(run(true)));
        System.out.println("PASS: original wrappers, custom listeners, overrides, live slots, priority and throw index");
    }
}
