package io.github.crucible.nut;

import java.util.Arrays;

public final class TickWindowTest {
    private static void test(long[] values, int n, String expected) {
        long[] before = values.clone();
        String actual = TickWindow.slowTicks(values, n);
        if (!actual.equals(" " + expected) || !Arrays.equals(before, values)) throw new AssertionError(actual);
    }

    public static void main(String[] args) {
        test(new long[]{9000000000L}, 0, "ordinaryPeakMs=0.0000 over50=0 over100=0 over1000=0 excessMs=0.0000");
        test(new long[]{3, 50000000, 50100000}, 2,
                "ordinaryPeakMs=50.0000 over50=0 over100=0 over1000=0 excessMs=0.0000");
        test(new long[]{4, 50000000, 50000001, 100000000, 100000001, 1000000000, 1000000001},
                7, "ordinaryPeakMs=1000.0000 over50=5 over100=3 over1000=1 excessMs=2000.0000");
        long[] slow = new long[12000];
        Arrays.fill(slow, 2000000000L);
        test(slow, slow.length, "ordinaryPeakMs=2000.0000 over50=12000 over100=12000 over1000=12000 excessMs=23400000.0000");
        System.out.println("PASS: non-save tick outliers, strict thresholds and excess time");
    }
}
