package org.spigotmc;

public class TickLimiter {
    private static final boolean TILE_CURSOR = Boolean.getBoolean("nut.tileCursor");
    private static final boolean LOOK_AHEAD = Boolean.getBoolean("nut.tileLookahead");

    public static boolean tileLookahead() {
        return io.github.crucible.nut.TickTrial.enabled("tileLookahead", LOOK_AHEAD);
    }

    /** Only these exact implementations have non-reentrant size/get and budget checks. */
    public static boolean simpleTileList(java.util.List<?> list, TickLimiter limiter) {
        if ((!tileLookahead() && !io.github.crucible.nut.TickTrial.enabled("tileCursor", TILE_CURSOR))
                || list == null || limiter == null || limiter.getClass() != TickLimiter.class) return false;
        Class<?> type = list.getClass();
        return type == java.util.ArrayList.class || type == io.github.crucible.util.HashedArrayList.class;
    }

    /** Only for a simpleTileList. An optional hint never decides whether to tick. */
    public static Object peekTile(java.util.ArrayList<?> tiles, int position, int size) {
        if (position >= size - 2) return null;
        try {
            return tiles.get(position + 2);
        } catch (IndexOutOfBoundsException staleBound) {
            // Do not turn a disappearing future slot into a failure at the current slot.
            return null;
        }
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
