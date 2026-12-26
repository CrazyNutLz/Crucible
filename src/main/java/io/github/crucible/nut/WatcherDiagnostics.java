package io.github.crucible.nut;

import org.apache.logging.log4j.LogManager;

/** Only reached after a failed spawn metadata write. Never retain an entity or its data. */
public final class WatcherDiagnostics {
    private WatcherDiagnostics() {}

    private static long last;
    private static boolean reported;

    public static synchronized void report(Object entity, int field, int type) {
        long now = System.nanoTime();
        if (reported && now - last < 60_000_000_000L) return;
        last = now;
        reported = true;
        LogManager.getLogger("NutWatcher").warn("[NutWatcher] encode failed entity="
                + (entity == null ? "unknown" : entity.getClass().getName())
                + " field=" + field + " type=" + type);
    }
}
