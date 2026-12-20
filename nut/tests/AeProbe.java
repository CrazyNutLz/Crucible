package nut.test;

import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Small independent ME grids for the disposable, loopback-only pack fixture.
 * One finite charge and one filled input cell per I/O port, on first creation only.
 * Only AE2 moves items, consumes power, schedules nodes and writes cell contents.
 */
final class AeProbe {
    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static Object get(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what);
    }

    private static final boolean STANDARD = Boolean.getBoolean("nut.lab.aeStandard");
    private static final int PORTS = Integer.getInteger("nut.lab.aePorts", 1);
    private static final Material[] INPUTS = {Material.STONE, Material.COBBLESTONE, Material.DIRT, Material.GLASS};
    private static final String API = "appeng.api.";
    private static final String STORAGE = API + "storage.";
    private static final String DEFS = API + "definitions.";
    private final Class<?> stack = type("net.minecraft.item.ItemStack");
    private final Class<?> world = type("net.minecraft.world.World");
    private final Class<?> inv = type("net.minecraft.inventory.IInventory");
    private final Class<?> aeStack = type(STORAGE + "data.IAEStack");
    private final Class<?> aeInv = type(STORAGE + "IMEInventory");
    private final Class<?> action = type(API + "config.Actionable");
    private final Class<?> channel = type(STORAGE + "StorageChannel");
    private final Class<?> actor = type(API + "networking.security.BaseActionSource");
    private final Class<?> helper = type(STORAGE + "IStorageHelper");
    private final Class<?> box = type("com.google.common.base.Optional");
    private final Object modulate = action.getField("MODULATE").get(null);
    private final Object items = channel.getField("ITEMS").get(null);
    private final Method lookup = world.getMethod("func_147438_o", int.class, int.class, int.class);
    private final Method air = world.getMethod("func_147437_c", int.class, int.class, int.class);
    private final Method place = world.getMethod("func_147465_d", int.class, int.class, int.class,
            type("net.minecraft.block.Block"), int.class, int.class);
    private final Method set = inv.getMethod("func_70299_a", int.class, stack);
    private final Method slot = inv.getMethod("func_70301_a", int.class);
    private final Method cell = type(STORAGE + "ICellRegistry").getMethod("getCellInventory", stack,
            type(STORAGE + "ISaveProvider"), channel);
    private final Method list = aeInv.getMethod("getAvailableItems", type(STORAGE + "data.IItemList"));
    private final Method capacity = aeStack.getMethod("getStackSize");
    private final Method cellAt = type("appeng.tile.storage.TileDrive").getMethod("getCellInvBySlot", int.class);
    private final Object powerBlock, driveBlock, portBlock, cellItem, storage, registry;
    private final Object[] samples = new Object[PORTS];
    private final Object[] kinds = new Object[PORTS];
    private final int worlds, lines, batch;
    private final long[] delivered;
    private final double[] remaining;
    private final boolean[] observed;

    private Object block(Object blocks, String name) throws Exception {
        Object def = type(DEFS + "IBlocks").getMethod(name).invoke(blocks);
        return box.getMethod("get").invoke(type(DEFS + "IBlockDefinition").getMethod("maybeBlock").invoke(def));
    }

    AeProbe(int worlds, int lines, int batch) throws Exception {
        require(Bukkit.isPrimaryThread() && worlds >= 1 && worlds <= 32 && lines >= 1 && lines <= 84
                && worlds * lines <= 512 && batch >= 1024 && batch <= 1300000, "AE fixture limits");
        require(PORTS == 1 || PORTS == 4 && !STANDARD && batch <= 300000 && worlds * lines <= 128,
                "shared drive limits");
        this.worlds = worlds;
        this.lines = lines;
        this.batch = batch;
        delivered = new long[worlds * lines * PORTS];
        remaining = new double[worlds * lines];
        observed = new boolean[worlds];
        Object api = type(API + "AEApi").getMethod("instance").invoke(null);
        Class<?> app = type(API + "IAppEngApi");
        Object defs = app.getMethod("definitions").invoke(api);
        Object blocks = type(DEFS + "IDefinitions").getMethod("blocks").invoke(defs);
        powerBlock = block(blocks, STANDARD ? "energyCell" : "energyCellDense");
        driveBlock = block(blocks, "drive");
        portBlock = block(blocks, "iOPort");
        Object entries = type(DEFS + "IDefinitions").getMethod("items").invoke(defs);
        cellItem = type(DEFS + "IItems").getMethod("cell256k").invoke(entries);
        storage = app.getMethod("storage").invoke(api);
        registry = type(API + "features.IRegistryContainer").getMethod("cell").invoke(app.getMethod("registries").invoke(api));
        Class<?> craft = type(Bukkit.getServer().getClass().getPackage().getName() + ".inventory.CraftItemStack");
        for (int p = 0; p < PORTS; p++) {
            samples[p] = craft.getMethod("asNMSCopy", ItemStack.class).invoke(null, new ItemStack(INPUTS[p], 1));
            kinds[p] = get(samples[p], "func_77973_b");
            require(kinds[p] != null, "missing ME item " + p);
        }
    }

    private Object newCell(int size, int kind) throws Exception {
        Object value = type(DEFS + "IItemDefinition").getMethod("maybeStack", int.class).invoke(cellItem, 1);
        Object result = box.getMethod("get").invoke(value);
        if (size > 0) {
            Object target = cell.invoke(registry, result, null, items);
            Object input = helper.getMethod("createItemStack", stack).invoke(storage, samples[kind]);
            aeStack.getMethod("setStackSize", long.class).invoke(input, (long) size);
            Object left = aeInv.getMethod("injectItems", aeStack, action, actor)
                    .invoke(target, input, modulate, actor.getConstructor().newInstance());
            require(left == null && single(cell.invoke(registry, result, null, items), kind) == size, "AE initial cell contents");
        }
        return result;
    }

    private long[] counts(Object handler) throws Exception {
        require(handler != null, "missing AE storage handler");
        Object view = list.invoke(handler, helper.getMethod("createItemList").invoke(storage));
        long[] quantity = new long[PORTS];
        for (Object entry : (Iterable<?>) view) {
            Object content = type(STORAGE + "data.IAEItemStack").getMethod("getItemStack").invoke(entry);
            Object item = get(content, "func_77973_b");
            int p = 0;
            while (p < PORTS && item != kinds[p]) p++;
            require(p < PORTS && quantity[p] == 0 && (Integer) get(content, "func_77960_j") == 0
                    && !(Boolean) get(content, "func_77942_o"), "unexpected AE item");
            quantity[p] = (Long) capacity.invoke(entry);
            require(quantity[p] > 0, "empty AE item");
        }
        return quantity;
    }

    private long single(Object handler, int port) throws Exception {
        long[] amounts = counts(handler);
        for (int p = 0; p < PORTS; p++)
            require(p == port || amounts[p] == 0, "foreign ME input " + port);
        return amounts[port];
    }

    private Object at(Object handle, int x, int y, int z, Object what, boolean create) throws Exception {
        if (create) {
            require((Boolean) air.invoke(handle, x, y, z), "occupied ME fixture block");
            require((Boolean) place.invoke(handle, x, y, z, what, 0, 3), "ME placement failed");
        }
        Object tile = lookup.invoke(handle, x, y, z);
        require(tile != null && get(tile, "func_145838_q") == what, "missing ME block at " + x + "," + y + "," + z);
        return tile;
    }

    private Object handle(int dimension) throws Exception {
        return get(Bukkit.getWorld("PERSONAL_DIM_" + (1100 + dimension)), "getHandle");
    }

    private static int x(int line) { return 1 + 5 * (line % 3); }
    private static int y(int line) { return 180 + 3 * (line / (PORTS == 1 ? 21 : 12)); }
    private static int z(int line) { return PORTS == 1 ? 1 + 2 * (line / 3 % 7) : 2 + 4 * (line / 3 % 4); }

    // One finite energy cell west of one drive. Independent I/O ports on
    // the east, north, south and upper faces must join that same live grid.
    private Object port(Object handle, int j, int p, boolean create) throws Exception {
        return at(handle, x(j) + (p == 0 ? 2 : 1), y(j) + (p == 3 ? 1 : 0),
                z(j) + (p == 1 ? -1 : p == 2 ? 1 : 0), portBlock, create);
    }

    // Nodes are only ready after block placement returns to the main loop.
    void supply() throws Exception {
        require(Bukkit.isPrimaryThread(), "async ME supply");
        for (int d = 0; d < worlds; d++) {
            Object handle = handle(d);
            for (int j = 0; j < lines; j++) {
                int i = d * lines + j;
                Object power = at(handle, x(j), y(j), z(j), powerBlock, false);
                Object drive = at(handle, x(j) + 1, y(j), z(j), driveBlock, false);
                require(remaining[i] == 0 && (Double) get(power, "getAECurrentPower") == 0
                        && slot.invoke(drive, 0) == null, "repeated ME supply");
                remaining[i] = (Double) get(power, "getAEMaxPower");
                double spill = (Double) power.getClass().getMethod("injectAEPower", double.class, action)
                        .invoke(power, remaining[i], modulate);
                require(remaining[i] > 0 && spill == 0, "ME power spill");
                set.invoke(drive, 0, newCell(0, 0));
                for (int p = 0; p < PORTS; ++p) {
                    Object port = port(handle, j, p, false);
                    require(slot.invoke(port, 0) == null && slot.invoke(port, 6) == null, "non-empty ME port");
                    set.invoke(port, 0, newCell(batch - (i * PORTS + p), p));
                }
            }
        }
    }

    // Anchors may load a grid before the first tick. Observe existing chunks
    // during enable, then previously absent chunks on the initial fixture visit.
    // The automatic save is observed on the event's tick, before the next update.
    String checkpoint(org.bukkit.World w, boolean loading) throws Exception {
        require(Bukkit.isPrimaryThread(), "async ME checkpoint");
        for (int d = 0; d < worlds; d++) {
            if (!w.getName().equals("PERSONAL_DIM_" + (1100 + d))) continue;
            if (loading && (observed[d] || !w.isChunkLoaded(0, 0))) return null;
            Object world = get(w, "getHandle");
            StringBuilder values = new StringBuilder();
            for (int j = 0; j < lines; j++) {
                Object power = at(world, x(j), y(j), z(j), powerBlock, false);
                if (j != 0) values.append(',');
                values.append((Double) get(power, "getAECurrentPower"));
            }
            if (loading) observed[d] = true;
            return "NutProbe " + (loading ? "aeLoaded" : "aeStored") + " index=" + d
                    + " clock=" + get(world, "func_82737_E") + " energy=" + values;
        }
        return null;
    }

    String check(boolean create, int round, boolean last) throws Exception {
        require(Bukkit.isPrimaryThread() && (!create || round == 0), "invalid ME check");
        IdentityHashMap<Object, Boolean> grids = new IdentityHashMap<Object, Boolean>();
        long total = 0;
        long[] totals = new long[PORTS];
        double charge = 0;
        int done = 0;
        for (int d = 0; d < worlds; d++) {
            Object handle = handle(d);
            for (int j = 0; j < lines; j++) {
                int i = d * lines + j;
                Object power = at(handle, x(j), y(j), z(j), powerBlock, create);
                if (round == 0) {
                    String type = STANDARD ? "TileEnergyCell" : "TileDenseEnergyCell";
                    // This pack multiplies the base capacities by UsageMultiplier=10.
                    double capacity = (Double) get(power, "getAEMaxPower");
                    require(power.getClass().getName().equals("appeng.tile.networking." + type)
                            && capacity == (STANDARD ? 2000000.0 : 16000000.0),
                            "unexpected ME power cell " + i + " " + power.getClass().getName() + " capacity=" + capacity);
                }
                Object drive = at(handle, x(j) + 1, y(j), z(j), driveBlock, create);
                if (create) {
                    for (int p = 0; p < PORTS; ++p) port(handle, j, p, true);
                    continue;
                }

                Object grid = null;
                if (round > 0) {
                    Object proxy = get(drive, "getProxy");
                    grid = get(proxy, "getGrid");
                    require(grid != null && grids.put(grid, Boolean.TRUE) == null
                            && grid == get(get(power, "getProxy"), "getGrid") && (Boolean) get(proxy, "isActive"),
                            "ME drive not independent and active " + i);
                }
                double ae = (Double) get(power, "getAECurrentPower");
                require(ae > 0 && ae <= (Double) get(power, "getAEMaxPower")
                        && (remaining[i] == 0 || ae < remaining[i]), "unexpected ME power " + i + " " + ae);
                remaining[i] = ae;
                charge += ae;
                Object dest = slot.invoke(drive, 0);
                require(dest != null, "missing ME storage cell " + i);
                long[] stored = counts(round == 0 ? cell.invoke(registry, dest, null, items) : cellAt.invoke(drive, 0));
                for (int p = 0; p < PORTS; ++p) {
                    int lane = i * PORTS + p;
                    Object port = port(handle, j, p, false);
                    if (round > 0) {
                        Object proxy = get(port, "getProxy");
                        require(grid == get(proxy, "getGrid") && (Boolean) get(proxy, "isActive"),
                                "ME port not on drive grid " + lane);
                    }
                    Object input = slot.invoke(port, 0), output = slot.invoke(port, 6);
                    require((input == null) != (output == null), "ME cell slots " + lane);
                    long moved = stored[p];
                    long left = single(cell.invoke(registry, input == null ? output : input, null, items), p);
                    require(moved >= delivered[lane] && moved + left == batch - lane && (output == null || left == 0),
                            "ME item balance " + lane + " " + moved + "+" + left);
                    delivered[lane] = moved;
                    total += moved;
                    totals[p] += moved;
                    if (output != null) done++;
                    require(round != 0 && !last || output != null, "unfinished ME transfer " + lane + " moved=" + moved);
                }
            }
        }
        return "ae round=" + round + " grids=" + grids.size() + " delivered=" + total + " finished=" + done
                + " charge=" + charge + (PORTS == 1 ? "" : " ports=" + PORTS + " items=" + totals[0] + ","
                + totals[1] + "," + totals[2] + "," + totals[3]);
    }
}
