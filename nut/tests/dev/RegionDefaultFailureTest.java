import io.github.crucible.nut.RegionCommit;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import net.minecraft.world.chunk.storage.RegionFile;

public final class RegionDefaultFailureTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void failed(DataOutputStream stream, String message) throws Exception {
        stream.writeLong(123L);
        try {
            stream.close();
            throw new AssertionError("silently accepted a write to a closed region");
        } catch (IOException expected) {
            check(expected.getMessage().contains(message));
        }
    }

    public static void main(String[] args) throws Exception {
        check(!RegionCommit.ENABLED && !RegionCommit.GUARD);
        File world = Files.createTempDirectory(Paths.get("."), "nut-default-").toFile();
        File file = new File(world, "region/r.0.0.mca");
        check(file.getParentFile().mkdir());
        RegionFile r = new RegionFile(file);
        DataOutputStream outstanding = r.getChunkDataOutputStream(0, 0);
        r.close();
        byte[] before = Files.readAllBytes(file.toPath());
        check(RegionCommit.mayDetach(world));
        failed(outstanding, "Standard Anvil write failed");
        failed(r.getChunkDataOutputStream(1, 0), "already failed");
        check(!RegionCommit.mayDetach(new File(world, ".")) && RegionCommit.mayDetach(new File(world, "DIM1")));
        check(Arrays.equals(before, Files.readAllBytes(file.toPath())));
        check(RegionCommit.failures() == 1);
        System.out.println("PASS: default Anvil errors visible, failed handle retired, affected world held");
    }
}
