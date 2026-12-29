import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.world.chunk.NibbleArray;

/** Read only the live byte storage. Exercise Spigot's null and mutable representations. */
public final class SectionIndexTest {
    private static int probes;

    private static void require(boolean test) {
        if (!test) throw new AssertionError("nibble probe " + probes);
    }

    private static void probe(NibbleArray n, int depth, int x, int y, int z) {
        ++probes;
        int offset = (y << (depth + 4)) | (z << depth) | x;
        byte[] memory = n.data;
        if (memory == null) {
            require(n.get(x, y, z) == n.getTrivialArrayValue());
        } else if (offset < 0 || (offset >> 1) >= memory.length) {
            try {
                n.get(x, y, z);
                throw new AssertionError("no array bounds failure");
            } catch (ArrayIndexOutOfBoundsException expected) {
                // Original code accesses the array directly, without clamping.
            }
        } else {
            int expected = (memory[offset >> 1] >>> (4 * (offset & 1))) & 15;
            require(n.get(x, y, z) == expected);
        }
        require(n.data == memory);
    }

    public static void main(String[] args) throws Exception {
        Field feature = NibbleArray.class.getDeclaredField("NUT_SECTION_INDEX");
        feature.setAccessible(true);
        require(feature.getBoolean(null) == Boolean.parseBoolean(args[0]));
        for (int pattern = 0; pattern < 256; ++pattern) {
            byte[] memory = new byte[2048];
            Arrays.fill(memory, (byte) pattern);
            NibbleArray n = new NibbleArray(memory, 4);
            require(n.isTrivialArray() == (pattern % 17 == 0));
            for (int i = 0; i < 4096; ++i) {
                int x = i & 15, y = i >>> 8, z = i >>> 4 & 15;
                probe(n, 4, x, y, z);
                require(n.get(x, y, z) == ((pattern >>> ((i & 1) << 2)) & 15));
            }
            n.forceToNonTrivialArray();
            for (int x = 0; x < 16; ++x) probe(n, 4, x, 9, 11);
        }
        Random rng = new Random(25871L);
        for (int depth = -65; depth <= 66; ++depth) {
            byte[] memory = new byte[2048];
            rng.nextBytes(memory);
            NibbleArray n = new NibbleArray(memory, depth);
            for (int i = 0; i < 256; ++i) {
                probe(n, depth, rng.nextInt(64) - 32, rng.nextInt(64) - 32, rng.nextInt(64) - 32);
                probe(n, depth, rng.nextInt(16), rng.nextInt(16), rng.nextInt(16));
            }
        }
        NibbleArray n = new NibbleArray(4096, 4);
        probe(n, 4, -1, 22, -35);
        for (int i = 0; i < 80000; ++i) {
            int x = rng.nextInt(16), y = rng.nextInt(16), z = rng.nextInt(16);
            int value = rng.nextInt(16);
            n.set(x, y, z, value);
            probe(n, 4, x, y, z);
            require(n.get(x, y, z) == value);
            probe(n, 4, x ^ 1, y, z);
            if (i % 256 == 0) {
                n.data = new byte[2048];
                rng.nextBytes(n.data);
                probe(n, 4, x, y, z);
            }
        }
        System.out.println("PASS nut.sectionIndex=" + args[0] + " reads=" + probes);
    }
}
