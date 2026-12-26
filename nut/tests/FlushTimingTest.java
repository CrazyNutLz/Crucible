package io.github.crucible.nut;

import java.util.HashMap;
import java.util.Map;

public final class FlushTimingTest {
    private static Map<String, Long> parse(String line, boolean interrupted) {
        if (!line.startsWith("[NutFlush] ") || !line.endsWith(" interrupted=" + interrupted))
            throw new AssertionError(line);
        Map<String, Long> result = new HashMap<>();
        for (String token : line.split(" ")) {
            if (!token.contains("=") || token.startsWith("interrupted")) continue;
            String[] pair = token.split("=");
            result.put(pair[0], Long.parseLong(pair[1]));
        }
        return result;
    }

    public static void main(String[] args) throws Exception {
        boolean on = Boolean.parseBoolean(args[0]);
        if (FlushTiming.ENABLED != on || (FlushTiming.start() != null) != on)
            throw new AssertionError("default or flag");
        if (on) {
            String loader = "net.minecraft.world.chunk.storage.AnvilChunkLoader";
            if (!FlushTiming.isAnvil(loader) || !FlushTiming.isAnvil(loader + "$$Lambda/0x1")
                    || FlushTiming.isAnvil(loader + "Child") || FlushTiming.isAnvil(loader + "$PendingChunk"))
                throw new AssertionError("callback class");
            Object task = new Object() {
                @Override public String toString() { throw new AssertionError("unexpected callback"); }
            };
            FlushTiming.enter(task);
            Thread.sleep(30);
            FlushTiming.Sample sample = FlushTiming.start();
            Thread.sleep(2);
            FlushTiming.leave();
            FlushTiming.Sample overlapping = FlushTiming.start();
            FlushTiming.enter(task);
            FlushTiming.leave();
            sample.drained();
            FlushTiming.enter(task);
            FlushTiming.leave();
            overlapping.drained();
            long threshold = FlushTiming.SLOW_NS;
            Map<String, Long> a = parse(sample.line(threshold, true), true);
            Map<String, Long> b = parse(overlapping.line(threshold, false), false);
            if (a.size() != 6 || a.get("anvilCalls") != 0 || a.get("anvilNs") != 0
                    || a.get("otherCalls") != 2 || b.get("otherCalls") != 2
                    || a.get("otherNs") <= 0 || a.get("otherNs") > a.get("waitNs")
                    || a.get("clearNs") != threshold) throw new AssertionError(a + " " + b);
            long remaining = threshold - a.get("waitNs");
            if (remaining > 0 && (sample.line(remaining - 1, false) != null
                    || sample.line(remaining, false) == null)) throw new AssertionError("slow boundary");
        }
        System.out.println("PASS: flush timing " + on);
    }
}
