package io.github.crucible.nut;

import cpw.mods.fml.common.eventhandler.ASMEventHandler;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.IEventListener;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;

/** Trial for the non-Timings world event loop. No listener or event is cached. */
public final class WorldListeners {
    private static final boolean ENABLED = Boolean.getBoolean("nut.worldListeners");

    private WorldListeners() {}

    public static boolean accepts(Event event) {
        return TickTrial.enabled("worldListeners", ENABLED)
                && event.getClass() == TickEvent.WorldTickEvent.class
                && ((TickEvent.WorldTickEvent) event).side == Side.SERVER;
    }

    // Use separate virtual call sites for the two common implementations.
    // Always invoke the original handler, including overrides and MobiusCore hooks.
    public static void invoke(IEventListener listener, Event event) {
        if (listener instanceof ASMEventHandler) {
            ((ASMEventHandler) listener).invoke(event);
        } else if (listener instanceof EventPriority) {
            ((EventPriority) listener).invoke(event);
        } else {
            listener.invoke(event);
        }
    }
}
