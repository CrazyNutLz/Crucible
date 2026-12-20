package io.github.crucible.nut;

import java.util.Random;

public final class TickTrialTest {
    private static void expect(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        expect(!TickTrial.enabled("control", false) && TickTrial.enabled("control", true));
        Random rng = new Random(123);
        for (int seed : new int[]{1, 21, 97, Integer.MAX_VALUE}) {
            for (int t = 0; t < 18000; ++t) {
                expect(TickTrial.arm(t, seed) != TickTrial.arm(t, -seed));
                if (t % 80 < 40) expect(TickTrial.arm(t, seed) != TickTrial.arm(t + 40, seed));
            }
            for (int period : new int[]{100, 175, 280, 600, 850, 6000, 12000}) {
                TickTrial clock = new TickTrial("control", period, seed);
                int seen = 0;
                for (int window = 1; window <= 3; window++) {
                    int[] count = new int[2];
                    long[] total = new long[2];
                    for (int i = 1; i <= period; i++) {
                        long dt = 1 + rng.nextInt(1500000000);
                        int k = TickTrial.arm(seen++, seed) ? 1 : 0;
                        if (i < period) {
                            count[k]++;
                            total[k] += dt;
                        }
                        String report = clock.step(dt, i == period, i == period);
                        if (i == period) {
                            expect(report.contains(" window=" + window + " lastTick=" + seen));
                            expect(report.contains(" aCount=" + count[0] + " aNs=" + total[0] + " "));
                            expect(report.contains(" bCount=" + count[1] + " bNs=" + total[1] + " "));
                        } else expect(report == null);
                    }
                }
            }
        }
        System.out.println("PASS: balanced, complementary tick trials and exact per-arm elapsed time");
    }
}
