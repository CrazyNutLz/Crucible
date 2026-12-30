package io.github.crucible.nut;

import java.util.Locale;
import net.minecraftforge.cauldron.configuration.ConfigBase;
import net.minecraftforge.cauldron.configuration.WorldConfig;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

public final class NutDiagnosticsTest {
    static void expect(String... parts) {
        String json = NutDiagnostics.nutSnapshotV1();
        if (json.length() > 16384 || !json.startsWith("{\"v\":1,\"source\":\"core\"") || !json.endsWith("}"))
            throw new AssertionError(json);
        for (String part : parts) {
            if (part.startsWith("!") ? json.contains(part.substring(1)) : !json.contains(part))
                throw new AssertionError(part + " in " + json);
        }
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.GERMANY);
        expect("\"savePhase\":\"unknown\"", "!lastSave", "!window", "!lastFlush");
        long now = System.currentTimeMillis();
        long[] samples = new long[100];
        for (int i = 0; i < samples.length; i++) samples[i] = (i + 1) * 1000000L;
        samples[99] = 2300000000L;
        TickMetrics.row(now, 5, 100, 6250000000L, 0, samples, 1, samples[99], samples[99], 3);
        expect("\"window\":5", "\"tps\":16.0", "\"p95Ms\":95.0", "\"p99Ms\":99.0",
                "\"maxMs\":2300.0", "\"over100\":1", "\"saveTicks\":1", "\"droppedWindows\":3");
        TickMetrics.row(now - 181000, 6, 100, 6250000000L, 0, samples, 1, samples[99], samples[99], 3);
        expect("!windowAtMs", "!p95Ms");

        Object server = new Object();
        try (WorldSaveBatch batch = new WorldSaveBatch(true, server)) {
            expect("\"savePhase\":\"saving\"", "\"saveId\":1", "!lastSaveOk");
            try (WorldSaveBatch nested = new WorldSaveBatch(false, server)) { nested.complete(); }
            expect("\"saveId\":1", "!lastSaveOk");
            batch.worldSaved(-1, WorldSaveBatch.now(), WorldSaveBatch.now());
            batch.complete();
        }
        boolean timing = Boolean.parseBoolean(System.getProperty("nut.saveTimings", "true"));
        expect("\"savePhase\":\"idle\"", "\"lastSaveOk\":true", "\"worlds\":1",
                timing ? "\"lastSaveMs\":" : "!lastSaveMs", timing ? "gzipFallbacksTotal" : "!gzipFallbacksTotal",
                "!ocSweep", "!gtStopFailures");
        try (WorldSaveBatch incomplete = new WorldSaveBatch(false, server)) {
            expect("\"saveId\":2", "\"lastSaveId\":1");
        }
        expect("\"savePhase\":\"failed\"", "\"lastSaveOk\":false", "\"lastSaveId\":2");
        RuntimeException original = new IllegalStateException("private test marker");
        try (WorldSaveBatch batch = new WorldSaveBatch(true)) {
            ConfigBase config = new ConfigBase("sample.yml", "test") {
                public void load() {}
                protected void addCommands() {}
                public void save() { throw original; }
            };
            batch.save(new WorldConfig("private", config));
            batch.complete();
        } catch (RuntimeException ex) {
            if (ex != original) throw ex;
        }
        expect("\"lastSaveId\":3", "\"lastSaveOk\":false", "!private");
        try (WorldSaveBatch.Shutdown stop = WorldSaveBatch.shutdown(server);
                WorldSaveBatch closing = new WorldSaveBatch(false, server)) {
            expect("\"savePhase\":\"stopping\"");
            WorldSaveBatch.gtStopAttempt(false);
            closing.complete();
        }
        expect("\"gtStopFailures\":1", "\"lastSaveOk\":false", "\"lastSaveId\":4");
        if (FlushTiming.ENABLED) {
            FlushTiming.Sample a = FlushTiming.start(), b = FlushTiming.start();
            a.drained();
            a.finish(false);
            expect("!lastFlush");
            b.drained();
            b.finish(true);
            expect("\"lastFlushOk\":true", "\"lastFlushInterrupted\":true", "lastFlushAtMs");
            FlushTiming.start();
            expect("!lastFlush");
        }
        System.out.println("PASS: diagnostics window, stale data, nested, aborted, failed config and GT save, barrier");
    }
}
