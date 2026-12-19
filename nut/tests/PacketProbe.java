package nut.test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Inflater;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

/** Encode two genuine GTNH bulk packets in memory. Never open a socket or send to a player. */
final class PacketProbe implements Runnable {
    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private final JavaPlugin plugin;
    private final Class<?> packet = type("net.minecraft.network.play.server.S26PacketMapChunkBulk");
    private final Class<?> buffer = type("net.minecraft.network.PacketBuffer");
    private final Class<?> byteBuf = type("io.netty.buffer.ByteBuf");
    private final Class<?> unpooled = type("io.netty.buffer.Unpooled");
    private final Method encode = packet.getMethod("func_148840_b", buffer);
    private final List<Object> chunks = new ArrayList<>();
    private final Object original, changed;
    private final byte[] input, replacement;

    private Field field(String name) throws Exception {
        Field f = packet.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    PacketProbe(JavaPlugin plugin) throws Exception {
        this.plugin = plugin;
        check(Bukkit.isPrimaryThread(), "async packet capture");
        World w = Bukkit.getWorlds().get(0);
        for (Chunk chunk : w.getLoadedChunks()) {
            if (!chunk.isLoaded()) continue;
            chunks.add(chunk.getClass().getMethod("getHandle").invoke(chunk));
            if (chunks.size() == 8) break;
        }
        check(chunks.size() == 8, "eight loaded chunks required for bulk packet");
        original = packet.getConstructor(List.class).newInstance(chunks);
        changed = packet.getConstructor(List.class).newInstance(chunks);
        Field raw = field("field_149268_i");
        input = ((byte[]) raw.get(original)).clone();
        check(input.length >= 65536 && input.length <= 1048576, "unexpected bulk bytes " + input.length);
        replacement = ((byte[]) raw.get(changed)).clone();
        check(Arrays.equals(input, replacement), "different captures before editing");
        // Swap only the second synthetic packet's private buffer. The original
        // world sections and the extraction scratch array are never changed.
        replacement[replacement.length / 2] ^= 11;
        raw.set(changed, replacement.clone());
    }

    private byte[] write(Object value) throws Exception {
        Object b = unpooled.getMethod("buffer").invoke(null);
        try {
            encode.invoke(value, buffer.getConstructor(byteBuf).newInstance(b));
            byte[] result = new byte[(Integer) byteBuf.getMethod("readableBytes").invoke(b)];
            byteBuf.getMethod("readBytes", byte[].class).invoke(b, (Object) result);
            return result;
        } finally {
            byteBuf.getMethod("release").invoke(b);
        }
    }

    private int validate(Object pkt, byte[] raw) throws Exception {
        byte[] bytes = write(pkt);
        check(Arrays.equals(write(pkt), bytes), "second send changed bytes");
        ByteBuffer data = ByteBuffer.wrap(bytes);
        check(data.getShort() == chunks.size(), "wrong bulk count");
        byte[][] arrays = (byte[][]) field("field_149260_f").get(pkt);
        check(arrays != null && arrays.length == chunks.size(), "ChunkAPI arrays missing");
        int total = 0;
        for (byte[] part : arrays) {
            check(data.getInt() == part.length, "ChunkAPI segment length");
            total += part.length;
        }
        check(total == raw.length, "segment sum");
        int length = data.getInt();
        check(length > 0 && length <= data.remaining(), "invalid compressed length");
        check((data.get() != 0) == field("field_149267_h").getBoolean(pkt), "sky mask");
        byte[] packed = new byte[length];
        data.get(packed);
        Inflater client = new Inflater();
        try {
            client.setInput(packed);
            byte[] result = new byte[raw.length + 1];
            int n = client.inflate(result);
            check(n == raw.length && client.finished() && client.getRemaining() == 0
                    && Arrays.equals(raw, Arrays.copyOf(result, n)), "broken zlib content");
        } finally {
            client.end();
        }
        int[] mask = (int[]) field("field_149265_c").get(pkt);
        for (int i = 0; i < chunks.size(); i++) {
            Object chunk = chunks.get(i);
            check(data.getInt() == chunk.getClass().getField("field_76635_g").getInt(chunk)
                    && data.getInt() == chunk.getClass().getField("field_76647_h").getInt(chunk)
                    && (data.getShort() & 65535) == (mask[i] & 65535), "wrong section metadata");
        }
        check(!data.hasRemaining(), "trailing packet bytes");
        return length;
    }

    @Override public void run() {
        try {
            check(Bukkit.isPrimaryThread(), "async packet verification");
            int first = validate(original, input), second = validate(changed, replacement);
            Object stats = type("io.github.crucible.nut.PacketCompression").getMethod("stats").invoke(null);
            plugin.getLogger().info("NutProbe packet chunks=" + chunks.size() + " bytes=" + input.length
                    + " original=" + first + " edited=" + second + " " + stats);
        } catch (Throwable t) {
            plugin.getLogger().severe("NutProbe FAILED bulk packet " + t);
            t.printStackTrace();
        }
    }
}
