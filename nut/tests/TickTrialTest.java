package io.github.crucible.nut;

import java.util.Random;

public final class TickTrialTest {
    private static void expect(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void invalid(Runnable task) {
        try {
            task.run();
            throw new AssertionError("invalid trial accepted");
        } catch (IllegalStateException expected) {}
    }

    private static void allocations() {
        long[] counter = {1000};
        TrialAllocations a = new TrialAllocations(100, () -> counter[0]);
        invalid(() -> a.end(false, 0, 0));
        invalid(() -> new TrialAllocations(100, () -> -1).begin());
        a.begin();
        invalid(a::begin);
        counter[0] += 999999;
        a.end(true, 1, 0);
        for (int i = 0; i < 100; ++i) {
            counter[0] += 123; // allocations outside the tick
            a.begin();
            counter[0] += 100 - i;
            a.end(false, 0, i);
            a.begin();
            a.end(false, 1, i);
        }
        StringBuilder out = new StringBuilder();
        a.append(out, " a", 0, 100);
        a.append(out, " b", 1, 100);
        expect(out.toString().equals(" aBytes=5050 aMedianBytes=50 aP95Bytes=95 aMaxBytes=100"
                + " bBytes=0 bMedianBytes=0 bP95Bytes=0 bMaxBytes=0"));
        out.setLength(0);
        a.append(out, " a", 0, 0);
        expect(out.toString().equals(" aBytes=0 aMedianBytes=0 aP95Bytes=0 aMaxBytes=0"));
        a.begin();
        --counter[0];
        invalid(() -> a.end(false, 1, 0));
    }

    public static void main(String[] args) {
        allocations();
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
