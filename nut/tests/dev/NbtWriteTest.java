package net.minecraft.nbt;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/** Run against the actual patched, deobfuscated NBT classes. */
public final class NbtWriteTest {
    private static final String GT = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String[] KEYS = ("id x y z mID mWasShutdown mStoredSteam shutDownReason mEUt mActive "
            + "mRedstone mItemTransfer mDisableMultiStack mOutputDisabled mDisableFilter mStoredEnergy nbtVersion "
            + "mMuffler mColor mRedstoneSided mFacing mLockUpgrade mOwnerUuid mMainFacing mWorks mProgresstime "
            + "mFluidTransfer mOwnerName mLightValue mOtherUpgrades shutDownReasonID mInputDisabled Inventory "
            + "mAllowInputFromOutputSide mMaxProgresstime").split(" ");
    private static final Field MAP;
    private static volatile NBTTagCompound sink;

    static {
        try {
            MAP = NBTTagCompound.class.getDeclaredField("tagMap");
            MAP.setAccessible(true);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, NBTBase> fields(NBTTagCompound tag) throws Exception {
        return (Map<String, NBTBase>) MAP.get(tag);
    }

    private static final class HookMap extends HashMap<String, NBTBase> {
        int reads;
        @Override public NBTBase get(Object key) {
            ++reads;
            return new NBTTagString("read-through");
        }
    }

    private static byte[] encode(NBTTagCompound tag, boolean reference) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            if (reference) {
                Map<String, NBTBase> map = fields(tag);
                for (String key : map.keySet()) {
                    NBTBase value = map.get(key);
                    out.writeByte(value.getId());
                    if (value.getId() != 0) {
                        out.writeUTF(key);
                        if (value instanceof NBTTagCompound) out.write(encode((NBTTagCompound) value, true));
                        else value.write(out);
                    }
                }
                out.writeByte(0);
            } else tag.write(out);
        }
        return bytes.toByteArray();
    }

    private static NBTTagCompound machine(boolean reserve) {
        NBTTagCompound tag = new NBTTagCompound();
        if (reserve) tag.nutReserveTileData(GT);
        for (int i = 0; i < KEYS.length; ++i) tag.setInteger(KEYS[i], i);
        return tag;
    }

    private static void compare() throws Exception {
        check(KEYS.length == 35);
        check(Arrays.equals(encode(machine(false), true), encode(machine(true), false)));
        NBTTagCompound tag = new NBTTagCompound();
        Map<String, NBTBase> empty = fields(tag);
        tag.nutReserveTileData("gregtech.api.metatileentity.BaseMetaPipeEntity");
        check(fields(tag) == empty);
        tag.nutReserveTileData(GT);
        check((fields(tag) != empty) == Boolean.getBoolean("nut.reserveTileTags"));
        check(Arrays.equals(encode(tag, true), encode(tag, false)));
        tag.setString("Aa", "水\000a");
        tag.setString("BB", "same hash");
        Map<String, NBTBase> before = fields(tag);
        tag.nutReserveTileData(GT);
        check(before == fields(tag));
        tag.setTag("child", machine(true));
        tag.setByteArray("array", new byte[]{-1, 0, 3});
        tag.setString("", "empty key");
        tag.setString("水\000", "🚂");
        Random rnd = new Random(527L);
        for (int i = 0; i < 96; ++i) {
            tag.setLong("t" + rnd.nextInt(127), rnd.nextLong());
            check(Arrays.equals(encode(tag, true), encode(tag, false)));
        }
        try {
            tag.write(new DataOutputStream(new ByteArrayOutputStream()) {
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    throw new IOException("injected");
                }
            });
            throw new AssertionError("ignored write failure");
        } catch (IOException expected) {
            check("injected".equals(expected.getMessage()));
        }
        HookMap hooked = new HookMap();
        MAP.set(tag, hooked);
        tag.nutReserveTileData(GT);
        check(fields(tag) == hooked);
        tag.setInteger("k", -1);
        check(Arrays.equals(encode(tag, true), encode(tag, false)) && hooked.reads == 2);
    }

    private static void bench() throws Exception {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        int n = 20000;
        NBTTagCompound tag = machine(true);
        ByteArrayOutputStream buf = new ByteArrayOutputStream(2048);
        DataOutputStream out = new DataOutputStream(buf);
        long[] writes = new long[7], alloc = new long[7];
        for (int j = -5; j < writes.length; ++j) {
            long base = mx.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; ++i) sink = machine(true);
            long bytes = mx.getThreadAllocatedBytes(tid) - base;
            long time = System.nanoTime();
            for (int i = 0; i < n; ++i) {
                buf.reset();
                tag.write(out);
            }
            if (j >= 0) {
                writes[j] = (System.nanoTime() - time) / n;
                alloc[j] = bytes / n;
            }
        }
        Arrays.sort(writes);
        Arrays.sort(alloc);
        System.out.println("NBT reserved=" + Boolean.getBoolean("nut.reserveTileTags")
                + " direct=" + Boolean.getBoolean("nut.directTagWrite") + " tagBytes=" + buf.size()
                + " buildAllocation=" + alloc[3] + " writeNs=" + writes[3]);
    }

    public static void main(String[] args) throws Exception {
        compare();
        if (args.length > 0) bench();
        System.out.println("PASS: NBT key order, collisions, modified UTF, nested tags, custom map and failure propagation");
    }
}
