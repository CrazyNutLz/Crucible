import io.github.crucible.nut.EmptyTicketFiles;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

public final class EmptyTicketFilesTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void scope() throws Exception {
        Object world = new Object();
        boolean enabled = Boolean.getBoolean("nut.compareEmptyTickets");
        require(WorldSaveBatch.takeTickets(world) == null);
        try (WorldSaveBatch outer = new WorldSaveBatch(true)) {
            require(WorldSaveBatch.takeTickets(world) == null);
            outer.expectTickets(world);
            require(WorldSaveBatch.takeTickets(new Object()) == null);
            try (WorldSaveBatch nested = new WorldSaveBatch(true)) {
                nested.expectTickets(world);
                require(WorldSaveBatch.takeTickets(world) == null);
            }
            try (WorldSaveBatch.UnloadScope unload = new WorldSaveBatch.UnloadScope(null, null, null)) {
                require(WorldSaveBatch.takeTickets(world) == null);
            }
            FutureTask<EmptyTicketFiles> other = new FutureTask<>(() -> WorldSaveBatch.takeTickets(world));
            new Thread(other).start();
            require(other.get() == null);
            require((WorldSaveBatch.takeTickets(world) != null) == enabled);
            require(WorldSaveBatch.takeTickets(world) == null);
            outer.expectTickets(world);
            outer.expectTickets(null);
            require(WorldSaveBatch.takeTickets(world) == null);
            outer.expectTickets(world);
        }
        require(WorldSaveBatch.takeTickets(world) == null);
        try (WorldSaveBatch verbose = new WorldSaveBatch(false)) {
            verbose.expectTickets(world);
            require(WorldSaveBatch.takeTickets(world) == null);
        }
    }

    public static void main(String[] args) throws Exception {
        scope();
        Path dir = Files.createTempDirectory(Paths.get("."), "nut-forge-");
        Path path = dir.resolve("forcedchunks.dat");
        File file = path.toFile();
        EmptyTicketFiles checks = new EmptyTicketFiles();
        NBTTagCompound data = new NBTTagCompound();
        NBTTagList list = new NBTTagList();
        data.setTag("TicketList", list);
        require(!checks.unchanged(file, data, list) && !file.exists());
        CompressedStreamTools.write(data, file);
        byte[] empty = Files.readAllBytes(path);
        require(empty.length == 22);
        FileTime time = Files.getLastModifiedTime(path);
        require(checks.unchanged(file, data, list) && Files.getLastModifiedTime(path).equals(time));
        for (int i = 0; i < empty.length; ++i) {
            byte[] edit = empty.clone();
            edit[i] ^= 1;
            Files.write(path, edit);
            Files.setLastModifiedTime(path, time);
            require(!checks.unchanged(file, data, list));
            require(Arrays.equals(edit, Files.readAllBytes(path)));
        }
        for (int length : new int[]{0, 21, 23, 1000}) {
            Files.write(path, Arrays.copyOf(empty, length));
            require(!checks.unchanged(file, data, list));
        }
        Files.write(path, empty);
        require(checks.unchanged(file, data, list));
        require(!checks.unchanged(file, data, new NBTTagList()));
        NBTTagCompound other = new NBTTagCompound();
        other.setTag("TicketList", list);
        other.setString("Extra", "test");
        require(!checks.unchanged(file, other, list));
        // Even a byte-identical nonempty record must always go to Forge.
        NBTTagCompound ticket = new NBTTagCompound();
        ticket.setString("Owner", "synthetic");
        list.appendTag(ticket);
        require(!checks.unchanged(file, data, list));
        CompressedStreamTools.write(data, file);
        require(!checks.unchanged(file, data, list));
        NBTTagList cleared = new NBTTagList();
        data.setTag("TicketList", cleared);
        require(!checks.unchanged(file, data, cleared));
        CompressedStreamTools.write(data, file);
        require(checks.unchanged(file, data, cleared));
        require(Arrays.equals(empty, Files.readAllBytes(path)));
        require(checks.stats().contains("emptyTicketHits=3 occupiedTicketWrites=2"));
        System.out.println("PASS: verified empty Forge file, every changed byte, forced ticket transitions and scope");
    }
}
