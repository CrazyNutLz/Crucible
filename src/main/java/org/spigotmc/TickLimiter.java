package org.spigotmc;

public class TickLimiter {
    private static final boolean TILE_CURSOR = Boolean.getBoolean("nut.tileCursor");

    /** Only these exact implementations have non-reentrant size/get and budget checks. */
    public static boolean simpleTileList(java.util.List<?> list, TickLimiter limiter) {
        if (!io.github.crucible.nut.TickTrial.enabled("tileCursor", TILE_CURSOR)
                || list == null || limiter == null || limiter.getClass() != TickLimiter.class) return false;
        Class<?> type = list.getClass();
        return type == java.util.ArrayList.class || type == io.github.crucible.util.HashedArrayList.class;
    }

    private final int maxTime;
    private long startTime;
    private int tick;
    private boolean shouldContinue;

    public TickLimiter(int maxTime) {
        this.maxTime = maxTime;
    }

    public void initTick() {
        startTime = System.currentTimeMillis();
        tick = 0;
        shouldContinue = true;
    }

    public boolean shouldContinue() {
        if (++tick >= 300 && shouldContinue) {
            tick = 0;
            shouldContinue = System.currentTimeMillis() - startTime < maxTime;
        }
        return shouldContinue;
    }
}
