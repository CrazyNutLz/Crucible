package net.minecraftforge.cauldron;

import java.util.Random;

/** Compare the real Cauldron hook at wrap-around and on custom tick intervals. */
public final class IntervalTest {
    private static void test(long tick, int period) {
        if (CauldronHooks.due(tick, period) != (tick % period == 0L))
            throw new AssertionError(tick + "/" + period);
    }

    public static void main(String[] args) {
        Random random = new Random(710);
        for (int period : new int[]{1, 2, 3, 10, 20, 200, 300, 1200, 6000, 65536, Integer.MAX_VALUE}) {
            for (long tick : new long[]{Long.MIN_VALUE, -1, 0, 1, 2, 1200, 6000, Long.MAX_VALUE})
                test(tick, period);
            for (int i = 0; i < 20000; i++) test(random.nextLong(), period);
        }
        try {
            CauldronHooks.due(123, 0);
            throw new AssertionError("zero divisor masked");
        } catch (ArithmeticException expected) {
            // Normally excluded by both callers' original positive interval guards.
        }
        System.out.println("PASS: original cadence on 220088 world times, including signed overflow");
    }
}
