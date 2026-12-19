package nut.test;

import java.lang.reflect.Method;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

/**
 * Disposable lab only. Uses the pack's own GT machine, recipe, inventory and
 * energy code. No mod jar or core class is on this test plugin's compile path
 * apart from Bukkit. All calls run on the server thread.
 */
final class MachineProbe {
    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private final Class<?> block = type("net.minecraft.block.Block");
    private final Class<?> world = type("net.minecraft.world.World");
    private final Class<?> tile = type("gregtech.api.metatileentity.BaseMetaTileEntity");
    private final Class<?> stack = type("net.minecraft.item.ItemStack");
    private final Class<?> craftStack = type(Bukkit.getServer().getClass().getPackage().getName() + ".inventory.CraftItemStack");
    private final Method inputStack = craftStack.getMethod("asNMSCopy", ItemStack.class);
    private final Method copy = craftStack.getMethod("asBukkitCopy", stack);
    private final Method place = world.getMethod("func_147465_d", int.class, int.class, int.class, block, int.class, int.class);
    private final Method lookup = world.getMethod("func_147438_o", int.class, int.class, int.class);
    private final Method init = tile.getMethod("setInitialValuesAsNBT", type("net.minecraft.nbt.NBTTagCompound"), short.class);
    private final Method set = tile.getMethod("func_70299_a", int.class, stack);
    private final Method get = tile.getMethod("func_70301_a", int.class);
    private final Method capacity = tile.getMethod("getEUCapacity");
    private final Method charge = tile.getMethod("setStoredEU", long.class);
    private final Method energy = tile.getMethod("getStoredEU");
    private final Method timer = tile.getMethod("getTimer");
    private final Method meta = tile.getMethod("getMetaTileID");
    private final Method progress = tile.getMethod("getProgress");
    private final Method maximum = tile.getMethod("getMaxProgress");
    private final Class<?> side = type("net.minecraftforge.common.util.ForgeDirection");
    private final Method front = tile.getMethod("setFrontFacing", side);
    private final Method mte = tile.getMethod("getMetaTileEntity");
    private final Method enable = tile.getMethod("enableWorking");
    private final Method main;
    private final Material ingredient, result;
    private final short id;
    private final int blockMeta, input, output;
    private final Object machine;
    private final int size;
    private final long[] timers, clocks;
    private final int finalProducts = Integer.getInteger("nut.lab.products", 1);
    private final boolean sustain = Boolean.getBoolean("nut.lab.sustain");
    private final boolean refilled = Boolean.getBoolean("nut.lab.refilled");
    private boolean started;

    MachineProbe(int count, int dimensions) throws Exception {
        Class<?> entries = type("gregtech.api.enums.ItemList");
        Object furnace = entries.getField("Machine_LV_E_Furnace").get(null);
        machine = entries.getMethod("getBlock").invoke(furnace);
        Object item = entries.getMethod("get", long.class, Object[].class).invoke(furnace, 1L, new Object[0]);
        id = ((Number) stack.getMethod("func_77960_j").invoke(item)).shortValue();
        Object prototype = ((Object[]) type("gregtech.api.GregTechAPI").getField("METATILEENTITIES").get(null))[id];
        blockMeta = (Byte) prototype.getClass().getMethod("getTileEntityBaseType").invoke(prototype);
        input = (Integer) prototype.getClass().getMethod("getInputSlot").invoke(prototype);
        output = (Integer) prototype.getClass().getMethod("getOutputSlot").invoke(prototype);
        main = prototype.getClass().getMethod("setMainFacing", side);
        Class<?> recipes = type("net.minecraft.item.crafting.FurnaceRecipes");
        Object registry = recipes.getMethod("func_77602_a").invoke(null);
        Method smelt = recipes.getMethod("func_151395_a", stack);
        ingredient = Material.COBBLESTONE;
        result = Material.STONE;
        Object actual = smelt.invoke(registry, inputStack.invoke(null, new ItemStack(ingredient, 1)));
        if (actual == null) throw new IllegalStateException("pack changed its smelting recipe");
        verify(actual, result, 1);
        size = count;
        timers = new long[count * dimensions];
        clocks = new long[dimensions];
    }

    String check(boolean seed, boolean mustFinish, int round) throws Exception {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("async GT test");
        int products = sustain ? Math.max(1, Math.min(round, finalProducts)) : finalProducts;
        int inputs = 0, outputs = 0, running = 0;
        long stored = 0;
        for (int d = 0; d < clocks.length; d++) {
            World w = Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d));
            Object handle = w.getClass().getMethod("getHandle").invoke(w);
            long now = w.getFullTime();
            for (int j = 0; j < size; j++) {
                int x = 1 + 2 * (j % 8), y = 110 + 2 * (j / 64), z = 1 + 2 * ((j / 8) % 8);
                if (seed && (w.getBlockAt(x, y, z).getType() != Material.AIR
                        || !(Boolean) place.invoke(handle, x, y, z, machine, blockMeta, 3)))
                    throw new IllegalStateException("cannot place test furnace " + j);
                Object te = lookup.invoke(handle, x, y, z);
                if (!tile.isInstance(te)) throw new IllegalStateException("missing GT tile " + d + "/" + j + " got " + te);
                if (seed) {
                    init.invoke(te, null, id);
                    front.invoke(te, side.getField("SOUTH").get(null));
                    main.invoke(mte.invoke(te), side.getField("NORTH").get(null));
                    enable.invoke(te);
                    charge.invoke(te, capacity.invoke(te));
                    set.invoke(te, input, inputStack.invoke(null, new ItemStack(ingredient, 1)));
                }
                if ((Integer) meta.invoke(te) != id) throw new IllegalStateException("machine ID changed");
                int n = d * size + j;
                long tick = (Long) timer.invoke(te);
                if (started && (now <= clocks[d] || tick - timers[n] != now - clocks[d]))
                    throw new IllegalStateException("GT timer " + n + " advanced " + (tick - timers[n])
                            + " over " + (now - clocks[d]) + " world ticks");
                timers[n] = tick;
                Object in = get.invoke(te, input), out = get.invoke(te, output);
                if (in != null) {
                    verify(in, ingredient, 1);
                    inputs++;
                }
                if (out != null) {
                    int amount = verify(out, result, products);
                    if (mustFinish && amount != products) throw new IllegalStateException("missing output " + n);
                    outputs += amount;
                }
                if ((Integer) maximum.invoke(te) > 0) running++;
                long eu = (Long) energy.invoke(te);
                if (mustFinish && eu != (refilled ? 1536 : 2048 - products * 512))
                    throw new IllegalStateException("energy mismatch in " + n + " EU=" + eu);
                stored += eu;
                if ((in != null && out != null) || (mustFinish && (out == null || (Integer) progress.invoke(te) != 0)))
                    throw new IllegalStateException("recipe " + n + " in=" + in + " out=" + out
                            + " progress=" + progress.invoke(te) + "/" + maximum.invoke(te) + " EU=" + energy.invoke(te));
                if (sustain && round > 0 && round < finalProducts) {
                    // Refill only after verifying the previous batch's inventory,
                    // elapsed ticks and energy. GT performs every recipe itself.
                    charge.invoke(te, capacity.invoke(te));
                    set.invoke(te, input, inputStack.invoke(null, new ItemStack(ingredient, 1)));
                }
            }
            clocks[d] = now;
        }
        started = true;
        return "GT machines=" + timers.length + " id=" + id + " inputs=" + inputs + " running=" + running
                + " outputs=" + outputs + " EU=" + stored + " timer0=" + timers[0] + " recipe=" + ingredient + "->" + result;
    }

    void startSecond(boolean verify) throws Exception {
        if (!Bukkit.isPrimaryThread() || finalProducts != 1) throw new IllegalStateException("wrong stage");
        for (int d = 0; d < clocks.length; d++) {
            World w = Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d));
            Object handle = w.getClass().getMethod("getHandle").invoke(w);
            for (int j = 0; j < size; j++) {
                Object te = lookup.invoke(handle, 1 + 2 * (j % 8), 110 + 2 * (j / 64), 1 + 2 * ((j / 8) % 8));
                verify(get.invoke(te, output), result, 1);
                if (get.invoke(te, input) != null) throw new IllegalStateException("input not consumed");
                if (!verify) {
                    if ((Long) energy.invoke(te) != 1536L) throw new IllegalStateException("wrong start EU");
                    set.invoke(te, input, inputStack.invoke(null, new ItemStack(ingredient, 1)));
                } else {
                    int step = (Integer) progress.invoke(te);
                    if (step <= 0 || step >= (Integer) maximum.invoke(te)) throw new IllegalStateException("progress " + step);
                }
            }
        }
    }

    private int verify(Object nms, Material material, int maximum) throws Exception {
        ItemStack item = (ItemStack) copy.invoke(null, nms);
        if (item.getType() != material || item.getAmount() < 1 || item.getAmount() > maximum || item.getDurability() != 0)
            throw new IllegalStateException("bad furnace inventory " + item);
        return item.getAmount();
    }
}
