package io.github.crucible.nut;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Properties;
import org.apache.logging.log4j.LogManager;

/**
 * Diagnostic switchback for stateless, equivalent lookups in isolated labs.
 * No game RNG or time source is used for assignment. A setting is never
 * chosen using measured cost. World and machine ticks always run as usual.
 */
public final class TickTrial {
    private static final TickTrial ACTIVE = create();

    private static TickTrial create() {
        String feature = System.getProperty("nut.lab.trial", "");
        if (feature.isEmpty()) return null;
        int window = Integer.getInteger("nut.tickReport", 0);
        if (!("tileCursor".equals(feature) || "worldListeners".equals(feature) || "control".equals(feature)
                || "tileLookahead".equals(feature) || "smallEntityQueries".equals(feature)
                || "chunkSlots".equals(feature) && Boolean.getBoolean("nut.compactChunkIndex"))
                || "tileCursor".equals(feature) && Boolean.getBoolean("nut.tileLookahead")
                || window < 100 || window > 12000 || Boolean.getBoolean("nut." + feature)) {
            throw new IllegalStateException("Select one supported lab trial and leave its fixed switch off");
        }
        try {
            File root = new File(System.getProperty("nut.lab.root", "")).getCanonicalFile();
            if (!root.equals(new File(".").getCanonicalFile()) || !root.getName().startsWith("nut-pack-")
                    || !new File(root, ".isolated").isFile() || new File(root, ".passed").exists())
                throw new IllegalStateException("Trials require a fresh pack lab");
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(new File(root, "server.properties"))) {
                p.load(in);
            }
            if (!"127.0.0.1".equals(p.getProperty("server-ip")) || !"35978".equals(p.getProperty("server-port"))
                    || !"true".equals(p.getProperty("white-list")) || !"false".equals(p.getProperty("enable-rcon"))
                    || !"false".equals(p.getProperty("enable-query")))
                throw new IllegalStateException("Unexpected lab settings");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot verify isolated lab", e);
        }
        return new TickTrial(feature, window, Integer.getInteger("nut.lab.trialSeed", 1));
    }

    private final String feature;
    private final int seed;
    private final TrialAllocations allocations;
    private final long[][] elapsed;
    private final int[] counts = new int[2];
    private final long[] totals = new long[2];
    private int index, windows;
    private boolean selected;

    TickTrial(String feature, int window, int seed) {
        this.feature = feature;
        this.seed = seed;
        allocations = TrialAllocations.create(window);
        elapsed = new long[][]{new long[window], new long[window]};
        selected = arm(0, seed);
    }

    // Each group of 80 ticks balances both implementations at every offset
    // of common 2, 4, 5, 8, 10 and 20 tick workloads. Complement for -seed.
    static boolean arm(int index, int seed) {
        int position = index % 80;
        int x = (index / 80 * 40 + position % 40) ^ (Math.abs(seed) * 0x9e3779b9);
        x = (x ^ (x >>> 16)) * 0x7feb352d;
        x = (x ^ (x >>> 15)) * 0x846ca68b;
        return (x < 0) ^ (position >= 40) ^ (seed < 0);
    }

    public static boolean testing(String feature) {
        return ACTIVE != null && ACTIVE.feature.equals(feature);
    }

    public static boolean enabled(String feature, boolean fixed) {
        return ACTIVE == null || !ACTIVE.feature.equals(feature) ? fixed : ACTIVE.selected;
    }

    public static void begin() {
        if (ACTIVE != null && ACTIVE.allocations != null) ACTIVE.allocations.begin();
    }

    static void record(long nanos, boolean save, boolean end) {
        if (ACTIVE == null) return;
        String stats = ACTIVE.step(nanos, save, end);
        if (stats != null) LogManager.getLogger("NutTrial").info(stats);
    }

    String step(long nanos, boolean save, boolean end) {
        int slot = selected ? 1 : 0;
        if (allocations != null) allocations.end(save, slot, counts[slot]);
        if (!save) {
            elapsed[slot][counts[slot]++] = nanos;
            totals[slot] += nanos;
        }
        selected = arm(++index, seed);
        if (!end) return null;
        StringBuilder out = new StringBuilder("[NutTrial] feature=").append(feature).append(" seed=").append(seed)
                .append(" window=").append(++windows).append(" lastTick=").append(index);
        for (int i = 0; i < 2; ++i) {
            int n = counts[i];
            long[] times = elapsed[i];
            Arrays.sort(times, 0, n);
            String key = i == 0 ? " a" : " b";
            out.append(key).append("Count=").append(n).append(key).append("Ns=").append(totals[i])
                    .append(key).append("MedianNs=").append(n == 0 ? 0 : times[(n - 1) / 2])
                    .append(key).append("P95Ns=").append(n == 0 ? 0 : times[(n * 95 - 1) / 100])
                    .append(key).append("P99Ns=").append(n == 0 ? 0 : times[(n * 99 - 1) / 100])
                    .append(key).append("MaxNs=").append(n == 0 ? 0 : times[n - 1]);
            if (allocations != null) allocations.append(out, key, i, n);
            totals[i] = 0;
            counts[i] = 0;
        }
        return out.toString();
    }
}
