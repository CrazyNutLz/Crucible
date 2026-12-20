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
    private final Object powerBlock, driveBlock, portBlock, cellItem, storage, registry, stone;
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
        this.worlds = worlds;
        this.lines = lines;
        this.batch = batch;
        delivered = new long[worlds * lines];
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
        stone = craft.getMethod("asNMSCopy", ItemStack.class).invoke(null, new ItemStack(Material.STONE, 1));
    }

    private Object newCell(int size) throws Exception {
        Object value = type(DEFS + "IItemDefinition").getMethod("maybeStack", int.class).invoke(cellItem, 1);
        Object result = box.getMethod("get").invoke(value);
        if (size > 0) {
            Object target = cell.invoke(registry, result, null, items);
            Object input = helper.getMethod("createItemStack", stack).invoke(storage, stone);
            aeStack.getMethod("setStackSize", long.class).invoke(input, (long) size);
            Object left = aeInv.getMethod("injectItems", aeStack, action, actor)
                    .invoke(target, input, modulate, actor.getConstructor().newInstance());
            require(left == null && count(cell.invoke(registry, result, null, items)) == size, "AE initial cell contents");
        }
        return result;
    }

    private long count(Object handler) throws Exception {
        require(handler != null, "missing AE storage handler");
        Object view = list.invoke(handler, helper.getMethod("createItemList").invoke(storage));
        long quantity = 0;
        for (Object entry : (Iterable<?>) view) {
            Object content = type(STORAGE + "data.IAEItemStack").getMethod("getItemStack").invoke(entry);
            require(quantity == 0 && get(content, "func_77973_b") == get(stone, "func_77973_b")
                    && (Integer) get(content, "func_77960_j") == 0, "unexpected AE item");
            quantity = (Long) capacity.invoke(entry);
            require(quantity > 0, "empty AE item");
        }
        return quantity;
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
    private static int y(int line) { return 180 + 3 * (line / 21); }
    private static int z(int line) { return 1 + 2 * (line / 3 % 7); }

    // Nodes are only ready after block placement returns to the main loop.
    void supply() throws Exception {
        require(Bukkit.isPrimaryThread(), "async ME supply");
        for (int d = 0; d < worlds; d++) {
            Object handle = handle(d);
            for (int j = 0; j < lines; j++) {
                int i = d * lines + j;
                Object power = at(handle, x(j), y(j), z(j), powerBlock, false);
                Object drive = at(handle, x(j) + 1, y(j), z(j), driveBlock, false);
                Object port = at(handle, x(j) + 2, y(j), z(j), portBlock, false);
                require(remaining[i] == 0 && (Double) get(power, "getAECurrentPower") == 0
                        && slot.invoke(drive, 0) == null && slot.invoke(port, 0) == null, "repeated ME supply");
                remaining[i] = (Double) get(power, "getAEMaxPower");
                double spill = (Double) power.getClass().getMethod("injectAEPower", double.class, action)
                        .invoke(power, remaining[i], modulate);
                require(remaining[i] > 0 && spill == 0, "ME power spill");
                set.invoke(drive, 0, newCell(0));
                set.invoke(port, 0, newCell(batch - i));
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
                Object port = at(handle, x(j) + 2, y(j), z(j), portBlock, create);
                if (round == 0) {
                    if (!create) {
                        Object dest = slot.invoke(drive, 0), empty = slot.invoke(port, 6);
                        require(dest != null && empty != null && slot.invoke(port, 0) == null, "ME restart slots " + i);
                        long moved = count(cell.invoke(registry, dest, null, items));
                        require(moved == batch - i && count(cell.invoke(registry, empty, null, items)) == 0,
                                "ME restart item mismatch " + i);
                        delivered[i] = moved;
                        remaining[i] = (Double) get(power, "getAECurrentPower");
                        require(remaining[i] > 0, "ME restart cell has no power");
                        total += moved;
                        charge += remaining[i];
                        done++;
                    }
                    continue;
                }
                Object proxy = get(drive, "getProxy");
                Object grid = get(proxy, "getGrid");
                Object other = get(port, "getProxy");
                require(grid != null && grids.put(grid, Boolean.TRUE) == null
                        && grid == get(other, "getGrid") && grid == get(get(power, "getProxy"), "getGrid")
                        && (Boolean) get(proxy, "isActive") && (Boolean) get(other, "isActive"),
                        "ME grid not independent and active " + i);
                double ae = (Double) get(power, "getAECurrentPower");
                require(ae > 0 && ae <= (Double) get(power, "getAEMaxPower")
                        && (remaining[i] == 0 || ae < remaining[i]), "unexpected ME power " + i + " " + ae);
                remaining[i] = ae;
                charge += ae;
                Object input = slot.invoke(port, 0), output = slot.invoke(port, 6);
                require((input == null) != (output == null) && slot.invoke(drive, 0) != null, "ME cell slots " + i);
                long moved = count(cellAt.invoke(drive, 0));
                long left = count(cell.invoke(registry, input == null ? output : input, null, items));
                require(moved >= delivered[i] && moved + left == batch - i && (output == null || left == 0),
                        "ME item balance " + i + " " + moved + "+" + left);
                delivered[i] = moved;
                total += moved;
                if (output != null) done++;
                require(!last || output != null, "unfinished ME transfer " + i + " moved=" + moved);
            }
        }
        return "ae round=" + round + " grids=" + grids.size() + " delivered=" + total + " finished=" + done
                + " charge=" + charge;
    }
}
