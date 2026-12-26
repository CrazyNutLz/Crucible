import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import net.minecraftforge.cauldron.configuration.ConfigBase;
import net.minecraftforge.cauldron.configuration.WorldConfig;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

/** Only run in a disposable directory with copies of the three configuration files. */
public final class YamlBench {
    static final class Backing extends ConfigBase {
        Backing(String name) { super(name, name); }
        protected void addCommands() {}
        protected void load() {}
    }

    public static void main(String[] args) throws Exception {
        if (!Files.isRegularFile(Paths.get("temporary-benchmark-only"))) throw new IllegalStateException();
        String[] files = {"cauldron.yml", "tileentities.yml", "entities.yml"};
        Backing[] cfg = new Backing[3];
        byte[][] expected = new byte[3][];
        for (int j = 0; j < files.length; ++j) {
            cfg[j] = new Backing(files[j]);
            cfg[j].save();
            expected[j] = Files.readAllBytes(Paths.get(files[j]));
        }
        WorldConfig[][] worlds = new WorldConfig[261][3];
        for (int i = 0; i < worlds.length; ++i) {
            for (int j = 0; j < files.length; ++j) {
                worlds[i][j] = new WorldConfig("world" + i, cfg[j]);
            }
        }
        boolean shutdown = Boolean.getBoolean("nut.mergeShutdownConfigs");
        Object server = new Object();
        for (int round = 0; round < 4; round++) {
            for (boolean candidate : new boolean[]{round % 2 == 1, round % 2 == 0}) {
                try (WorldSaveBatch.Shutdown stop = shutdown && candidate ? WorldSaveBatch.shutdown(server) : null;
                        WorldSaveBatch batch = new WorldSaveBatch(candidate && !shutdown, server)) {
                    for (int i = 0; i < worlds.length; ++i) {
                        batch.worldSaved(i, WorldSaveBatch.now(), WorldSaveBatch.now());
                        for (WorldConfig config : worlds[i]) batch.save(config);
                    }
                    batch.complete();
                }
                for (int j = 0; j < files.length; ++j) {
                    if (!Arrays.equals(expected[j], Files.readAllBytes(Paths.get(files[j])))) {
                        throw new AssertionError(files[j]);
                    }
                }
            }
        }
    }
}
