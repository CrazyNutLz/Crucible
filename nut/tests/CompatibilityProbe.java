package nut.test;

import java.io.File;
import java.lang.reflect.*;
import java.util.Arrays;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Development fixture only. No real world, network connection or player is required. */
public final class CompatibilityProbe extends JavaPlugin {
    private static Class<?> mc(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private void guard() throws Exception {
        File root = new File(".").getCanonicalFile();
        require(root.getName().startsWith("nut-pack-") && root.getPath().equals(System.getProperty("nut.lab.root"))
                && new File(root, ".isolated").isFile() && !new File(root, ".passed").exists()
                && Boolean.getBoolean("nut.lab.compat") && Bukkit.isPrimaryThread()
                && "127.0.0.1".equals(Bukkit.getIp()) && Bukkit.getPort() == 35978
                && Bukkit.getOnlinePlayers().isEmpty(), "isolated empty lab only");
    }

    private interface Check { void run() throws Exception; }

    private void test(String label, Check work) {
        try {
            guard();
            work.run();
            getLogger().info("NutCompat PASS " + label);
        } catch (Throwable failure) {
            getLogger().severe("NutCompat FAILED " + label);
            failure.printStackTrace();
        }
    }

    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            test("inventory", this::inventory);
            if (Boolean.getBoolean("nut.lab.detachedWatcher")) {
                test("detachedWatcher", this::detachedWatcher);
            } else {
                test("charge", this::charge);
                test("worldEdit", this::worldEdit);
            }
            getLogger().info("NutCompat checks finished");
        }, 8L);
    }

    private void inventory() throws Exception {
        Class<?> basic = mc("net.minecraft.inventory.InventoryBasic");
        Object raw = basic.getConstructor(String.class, boolean.class, int.class).newInstance("NutLab", false, 9);
        Inventory inv = (Inventory) mc("org.bukkit.craftbukkit.v1_7_R4.inventory.CraftInventory")
                .getConstructor(mc("net.minecraft.inventory.IInventory")).newInstance(raw);
        require(inv.getContents().length == 9 && !inv.contains(Material.STONE), "empty query");
        inv.setItem(5, new ItemStack(Material.STONE, 17));
        for (int i = 0; i < 100; ++i)
            require(inv.contains(Material.STONE) && !inv.contains(Material.DIAMOND), "collect-to-cursor query");
        require(inv.getItem(5).getAmount() == 17, "inventory query changed amount");
        inv.clear(5);
        require(!inv.contains(Material.STONE) && inv.getItem(5) == null, "cleared slot");
    }

    private static byte[] encode(Object entity) throws Exception {
        Object data = entity.getClass().getMethod("func_70096_w").invoke(entity);
        Class<?> buffer = mc("io.netty.buffer.ByteBuf");
        Class<?> packet = mc("net.minecraft.network.PacketBuffer");
        Object raw = mc("io.netty.buffer.Unpooled").getMethod("buffer").invoke(null);
        try {
            Object dest = packet.getConstructor(buffer).newInstance(raw);
            data.getClass().getMethod("func_151509_a", packet).invoke(data, dest);
            byte[] bytes = new byte[(int)buffer.getMethod("readableBytes").invoke(raw)];
            buffer.getMethod("getBytes", int.class, byte[].class).invoke(raw, 0, bytes);
            return bytes;
        } finally {
            buffer.getMethod("release").invoke(raw);
        }
    }

    private static Object fieldTwo(Object entity) throws Exception {
        Object watcher = entity.getClass().getMethod("func_70096_w").invoke(entity);
        for (Object slot : (List<?>) watcher.getClass().getMethod("func_75685_c").invoke(watcher)) {
            Class<?> type = slot.getClass();
            if ((int) type.getMethod("func_75672_a").invoke(slot) != 2) continue;
            require((int)type.getMethod("func_75674_c").invoke(slot) == 2, "not an integer field");
            return type.getMethod("func_75669_b").invoke(slot);
        }
        throw new AssertionError("missing watcher 2");
    }

    // Exercise the actual transformed watcher even without either optional compatibility switch.
    private void detachedWatcher() throws Exception {
        final String ns = "crazypants.enderzoo.charge.";
        Object w = Bukkit.getWorlds().get(0);
        Object handle = w.getClass().getMethod("getHandle").invoke(w);
        Class<?> registry = mc(ns + "ChargeRegister"), entity = mc(ns + "EntityPrimedCharge");
        Object register = registry.getField("instance").get(null);
        for (int id = 0; id < 3; ++id) {
            Object type = registry.getMethod("getCharge", int.class).invoke(register, id);
            Object live = entity.getConstructor(mc(ns + "ICharge"), mc("net.minecraft.world.World"),
                    double.class, double.class, double.class, mc("net.minecraft.entity.EntityLivingBase"))
                    .newInstance(type, handle, 9.5, 89.5, 9.5, null);
            byte[] bytes = encode(live);
            Object watcher = entity.getMethod("func_70096_w").invoke(live);
            require(bytes.length > 4 && Integer.valueOf(id).equals(fieldTwo(live))
                    && Integer.valueOf(id).equals(watcher.getClass().getMethod("func_75679_c", int.class).invoke(watcher, 2))
                    && Arrays.equals(bytes, encode(live)), "transformed watcher changed");
        }
    }

    // Use detached objects only. Never spawn or tick a charge in the world.
    private void charge() throws Exception {
        final String ns = "crazypants.enderzoo.charge.";
        Class<?> world = mc("net.minecraft.world.World");
        Object handle = Bukkit.getWorlds().get(0).getClass().getMethod("getHandle").invoke(Bukkit.getWorlds().get(0));
        Class<?> entity = mc(ns + "EntityPrimedCharge"), registry = mc(ns + "ChargeRegister");
        Object register = registry.getField("instance").get(null);
        Class<?> nbt = mc("net.minecraft.nbt.NBTTagCompound");
        Method exists = nbt.getMethod("func_74764_b", String.class);
        Method number = nbt.getMethod("func_74762_e", String.class);
        Method save = entity.getMethod("func_70109_d", nbt);
        Method load = entity.getMethod("func_70020_e", nbt);
        Method old = entity.getDeclaredMethod("func_70037_a", nbt);
        old.setAccessible(true);
        int tested = 0, broken = 0, clientLookups = 0;
        Method getter = registry.getMethod("getCharge", int.class).getReturnType().getMethod("getID");
        for (int id = 0; id < 3; id++) {
            Object type = registry.getMethod("getCharge", int.class).invoke(register, id);
            require(type != null && Integer.valueOf(id).equals(getter.invoke(type)), "unrecognized charge registration");
            try {
                type.getClass().getMethod("getID");
            } catch (LinkageError missing) {
                clientLookups++;
                getLogger().info("NutCompat concrete lookup unavailable " + missing.getClass().getSimpleName());
            }
            Object live = entity.getConstructor(mc(ns + "ICharge"), world, double.class, double.class, double.class,
                    mc("net.minecraft.entity.EntityLivingBase")).newInstance(type, handle, 9.5, 89.5, 9.5, null);
            entity.getMethod("setFuse", int.class).invoke(live, 41);
            Object input = nbt.newInstance();
            save.invoke(live, input);
            require((boolean) exists.invoke(input, "chargeID") && !(boolean) exists.invoke(input, "charge")
                    && (int) number.invoke(input, "chargeID") == id, "unexpected saved keys");
            byte[] before = encode(live);
            Object original = entity.getConstructor(world).newInstance(handle);
            old.invoke(original, input);
            require(fieldTwo(original) == null, "missing negative control");
            try {
                encode(original);
                throw new AssertionError("expected original integer failure");
            } catch (InvocationTargetException expected) {
                if (!(expected.getCause() instanceof NullPointerException)) throw expected;
                broken++;
            }
            // Positive control for the original reader, separate from the core under test.
            Object reference = entity.getConstructor(world).newInstance(handle);
            Object withKey = nbt.newInstance();
            save.invoke(live, withKey);
            nbt.getMethod("func_74768_a", String.class, int.class).invoke(withKey, "charge", id);
            old.invoke(reference, withKey);
            require(Integer.valueOf(id).equals(fieldTwo(reference))
                    && (int)entity.getMethod("getFuse").invoke(reference) == 41, "reference read");

            Object again = entity.getConstructor(world).newInstance(handle);
            load.invoke(again, input);
            require(!(boolean)exists.invoke(input, "charge"), "mutated original tag");
            require(Integer.valueOf(id).equals(fieldTwo(again)) && (int)entity.getMethod("getFuse").invoke(again) == 41,
                    "lost saved id or fuse");
            Object output = nbt.newInstance();
            save.invoke(again, output);
            require((boolean)exists.invoke(output, "chargeID") && (int)number.invoke(output, "chargeID") == id
                    && !(boolean)exists.invoke(output, "charge"), "unexpected extra data on disk");
            require(Arrays.equals(before, encode(again)), "different watcher packet");
            tested++;
        }
        require(tested == 3 && tested == broken, "incomplete charge test");
        getLogger().info("NutCompat detached=" + tested + " originalNulls=" + broken + " identical=" + tested
                + " unavailableLookups=" + clientLookups);
        require(registry.getMethod("getCharge", int.class).invoke(register, 9999) == null, "test ID in use");
        Object unknown = nbt.newInstance();
        nbt.getMethod("func_74768_a", String.class, int.class).invoke(unknown, "chargeID", 9999);
        nbt.getMethod("func_74774_a", String.class, byte.class).invoke(unknown, "Fuse", (byte) 41);
        Class<?> shim = mc("io.github.crucible.nut.ChargeRead");
        require(shim.getMethod("input", Class.class, nbt).invoke(null, entity, unknown) == unknown
                && !(boolean)exists.invoke(unknown, "charge"), "unregistered id accepted");
    }

    private void worldEdit() throws Exception {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("WorldEdit");
        require(plugin != null && plugin.isEnabled(), "no test WorldEdit");
        ClassLoader cl = plugin.getClass().getClassLoader();
        String ns = "com.sk89q.worldedit.";
        Class<?> bw = cl.loadClass(ns + "bukkit.BukkitWorld");
        Class<?> vector = cl.loadClass(ns + "Vector");
        Class<?> descriptor = cl.loadClass(ns + "blocks.BaseBlock");
        Class<?> session = cl.loadClass(ns + "EditSession");
        Method set = cl.loadClass(ns + "bukkit.DefaultNmsBlock").getMethod("setSafely", bw, vector,
                cl.loadClass(ns + "foundation.Block"), boolean.class);
        World w = Bukkit.getWorlds().get(0);
        Object wrapper = bw.getConstructor(World.class).newInstance(w);
        Object pos = vector.getConstructor(int.class, int.class, int.class).newInstance(10, 92, 10);
        Block target = w.getBlockAt(10, 92, 10), lamp = w.getBlockAt(11, 92, 10);
        require(target.getType() == Material.AIR && lamp.getType() == Material.AIR, "fixture not empty");
        try {
            lamp.setType(Material.REDSTONE_LAMP_OFF);
            Constructor<?> state = descriptor.getConstructor(int.class, int.class);
            Object source = state.newInstance(Material.REDSTONE_BLOCK.getId(), 0);
            set.invoke(null, wrapper, pos, source, true);
            require(target.getType() == Material.REDSTONE_BLOCK && lamp.getType() == Material.REDSTONE_LAMP_ON,
                    "block write or neighbor update failed");
            set.invoke(null, wrapper, pos, state.newInstance(0, 0), true);
            require(target.getType() == Material.AIR, "revert");
            Constructor<?> edit = session.getConstructor(cl.loadClass(ns + "LocalWorld"), int.class);
            Object first = edit.newInstance(wrapper, 4), undo = edit.newInstance(wrapper, 4);
            session.getMethod("setBlock", vector, descriptor).invoke(first, pos, state.newInstance(1, 0));
            session.getMethod("flushQueue").invoke(first);
            require(target.getType() == Material.STONE, "edit session");
            session.getMethod("undo", session).invoke(first, undo);
            session.getMethod("flushQueue").invoke(undo);
            require(target.getType() == Material.AIR, "undo session");
        } finally {
            target.setType(Material.AIR);
            lamp.setType(Material.AIR);
        }
    }
}
