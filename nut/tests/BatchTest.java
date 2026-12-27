import net.minecraftforge.cauldron.configuration.ConfigBase;
import net.minecraftforge.cauldron.configuration.WorldConfig;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;

public final class BatchTest {
    static final class Config extends ConfigBase {
        int value, saved, calls;
        Config(String name) { super(name, name); }
        public void load() {}
        protected void addCommands() {}
        public void save() { saved = value; calls++; }
        // Identical values must not collapse distinct configs.
        public int hashCode() { return 1; }
        public boolean equals(Object other) { return other instanceof Config; }
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void fileRoundTrip() {
        ConfigBase real = new ConfigBase("roundtrip.yml", "test") {
            public void load() {}
            protected void addCommands() {}
        };
        try (WorldSaveBatch batch = new WorldSaveBatch(true)) {
            WorldConfig first = new WorldConfig("first", real);
            first.set("world-settings.first.flag", true);
            batch.save(first);
            WorldConfig last = new WorldConfig("last", real);
            last.set("world-settings.last.number", 42);
            last.set("world-settings.first.flag", false);
            batch.save(last);
            batch.complete();
        }
        YamlConfiguration result = YamlConfiguration.loadConfiguration(new File("roundtrip.yml"));
        check(result.isBoolean("world-settings.first.flag") && !result.getBoolean("world-settings.first.flag"));
        check(result.getInt("world-settings.last.number") == 42);
    }

    static void verbosePass(Object server, boolean merged) {
        Config sample = new Config("shutdown");
        try (WorldSaveBatch batch = new WorldSaveBatch(false, server)) {
            check(WorldSaveBatch.registry() == null && WorldSaveBatch.lists() == null);
            check(WorldSaveBatch.takeTickets(server) == null);
            for (int i = 1; i <= 261; i++) {
                sample.value = i;
                batch.save(new WorldConfig("w" + i, sample));
                check(sample.calls == (merged ? 0 : i));
            }
            batch.complete();
        }
        check(sample.calls == (merged ? 1 : 261) && sample.saved == 261);
    }

    static void shutdown(boolean enabled) throws Exception {
        Object server = new Object();
        boolean mergeStop = enabled && Boolean.getBoolean("nut.mergeShutdownConfigs");
        verbosePass(server, false);
        try (WorldSaveBatch.Shutdown stop = WorldSaveBatch.shutdown(server)) {
            check((stop != null) == (mergeStop || Boolean.getBoolean("nut.saveGtOnStop")));
            check(WorldSaveBatch.shutdown(server) == null);
            verbosePass(new Object(), false);
            java.util.concurrent.FutureTask<Void> other = new java.util.concurrent.FutureTask<>(() -> {
                verbosePass(server, false);
                return null;
            });
            new Thread(other).start();
            other.get(10, java.util.concurrent.TimeUnit.SECONDS);
            verbosePass(server, mergeStop);
            verbosePass(server, false);
        }
        Config first = new Config("earlier");
        RuntimeException failure = new RuntimeException("later world failed during shutdown");
        try (WorldSaveBatch.Shutdown stop = WorldSaveBatch.shutdown(server);
                WorldSaveBatch batch = new WorldSaveBatch(false, server)) {
            first.value = 17;
            batch.save(new WorldConfig("first", first));
            verbosePass(server, false);
            first.value = 19;
            throw failure;
        } catch (RuntimeException ex) {
            check(ex == failure && first.calls == 1 && first.saved == (mergeStop ? 19 : 17));
        }
        verbosePass(server, false);
        try (WorldSaveBatch outer = new WorldSaveBatch(true)) {
            check(WorldSaveBatch.shutdown(server) == null);
            verbosePass(server, false);
        }
    }

    public static void main(String[] args) throws Exception {
        boolean enabled = Boolean.parseBoolean(System.getProperty("nut.mergeWorldConfigs", "true"));
        Config[] configs = {new Config("a"), new Config("b"), new Config("c")};
        for (boolean silent : new boolean[]{true, true, false}) {
            for (Config c : configs) c.calls = 0;
            boolean merged = enabled && silent;
            try (WorldSaveBatch batch = new WorldSaveBatch(silent)) {
                batch.save(null);
                for (int i = 1; i <= 261; i++) {
                    batch.worldSaved(i, WorldSaveBatch.now(), WorldSaveBatch.now());
                    for (Config c : configs) {
                        c.value = i;
                        batch.save(new WorldConfig("world" + i, c));
                        check(c.calls == (merged ? 0 : i));
                    }
                }
                batch.complete();
            }
            for (Config c : configs) check(c.calls == (merged ? 1 : 261) && c.saved == 261);
        }
        RuntimeException failure = new RuntimeException("later world failed");
        Config first = new Config("first");
        try (WorldSaveBatch batch = new WorldSaveBatch(true)) {
            first.value = 42;
            batch.save(new WorldConfig("first", first));
            throw failure;
        } catch (RuntimeException ex) {
            check(ex == failure && first.calls == 1 && first.saved == 42);
        }
        fileRoundTrip();
        shutdown(enabled);
        System.out.println("PASS merge=" + enabled + " shutdown=" + Boolean.getBoolean("nut.mergeShutdownConfigs"));
    }
}
