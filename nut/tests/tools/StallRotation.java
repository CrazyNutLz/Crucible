package io.github.crucible.nut;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import static io.github.crucible.nut.StallWatch.*;

/**
 * Full sized diagnostic rings only, in a disposable folder. Launch twice with
 * "fill" then "resume". Read the result with summarize_stalls.py in both modes.
 */
public final class StallRotation {
    private static final int MIB = 1024 * 1024;
    private static final Path ROOT = Paths.get("logs", "CrucibleNut");

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("rotation");
    }

    private static String label(char c) {
        char[] data = new char[160];
        Arrays.fill(data, c);
        return new String(data);
    }

    private static long sizes(String key, int volumes, long max) throws Exception {
        long total = 0;
        for (int n = 0; n < volumes; ++n) {
            long bytes = Files.size(ROOT.resolve(key + "-" + n + ".csv"));
            check(bytes > 0 && bytes <= max);
            total += bytes;
        }
        return total;
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 1 && Files.isRegularFile(Paths.get(".nut-ring-lab"))
                && !Files.exists(Paths.get("server.properties")));
        boolean fill = args[0].equals("fill");
        check(fill || args[0].equals("resume"));
        if (fill) Files.createDirectory(Paths.get("logs"));
        else check(Files.isDirectory(ROOT) && Files.isSameFile(ROOT, ROOT.toRealPath()));
        long run = fill ? 1798000000000L : 1798100000000L;
        TickMetrics.History stalls = new TickMetrics.History(ROOT, MIB, 4, "stalls-", StallHistory.HEADER);
        TickMetrics.History hot = new TickMetrics.History(ROOT, 2 * MIB, 8, "samples-", HotSamples.HEADER);
        StackTraceElement[] trace = new StackTraceElement[28];
        Arrays.fill(trace, new StackTraceElement(label('C'), label('m'), "neverLog", 8192));
        String frames = StallHistory.frames(trace);
        check(frames.length() < 8192 && !frames.contains("neverLog") && frames.split("\\|").length == 24);
        stalls.append(StallHistory.row(new Event("ready", 0, 0, 0), run, 0, 0, 0));
        int count = fill ? 5100 : 80;
        for (int i = 1; i <= count; ++i) {
            int tick = 2 * i;
            hot.append((run + i * 10000L) + "," + run + "," + tick + "," + tick
                    + ",worlds,50000000,RUNNABLE,-,40000," + i + ",0,0,0," + frames + "\n");
            if (i % 4 != 0) continue;
            Event sample = new Event("stack", tick + 1, tick + 1, 500000000);
            sample.phase = WORLDS;
            sample.phaseNanos = 400000000;
            sample.state = "BLOCKED";
            sample.lock = "sample.Test";
            sample.frames = frames;
            stalls.append(StallHistory.row(sample, run, 0, 0, 0));
            Event end = new Event("end", tick + 1, tick + 1, 700000000);
            end.phase = WORLDS;
            end.phaseNanos = end.nanos;
            end.managers = end.packets = end.errors = 0;
            end.networkNanos = 0;
            end.costs = new long[PHASES.length];
            end.costs[WORLDS] = end.nanos;
            stalls.append(StallHistory.row(end, run, 0, 0, 0));
        }
        try (java.util.stream.Stream<Path> paths = Files.list(ROOT)) {
            check(paths.count() == 12);
        }
        System.out.println("PASS " + args[0] + " stallBytes=" + sizes("stalls", 4, MIB)
                + " sampleBytes=" + sizes("samples", 8, 2 * MIB));
    }
}
