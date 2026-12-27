package nut.test;

import java.lang.reflect.Method;
import java.util.Collection;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * Disposable GTNH lab only. Assemble real turbines, two tin cables, electric
 * furnaces, two hoppers, chests and one bricked blast furnace per dimension.
 * No tick callbacks are invoked by the probe. After the initial steam fill,
 * all observations are read-only, including on an old-core restart.
 */
final class IndustrialProbe {
    private static Class<?> type(String name) throws Exception {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static Object field(Class<?> owner, String name) throws Exception {
        return owner.getField(name).get(null);
    }

    private static Object read(Object object, String name) throws Exception {
        return object.getClass().getField(name).get(object);
    }

    private static Object get(Object object, String name) throws Exception {
        return object.getClass().getMethod(name).invoke(object);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private final Class<?> side = type("net.minecraftforge.common.util.ForgeDirection");
    private final Class<?> api = type("gregtech.api.GregTechAPI");
    private final Class<?> list = type("gregtech.api.enums.ItemList");
    private final Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
    private final Class<?> item = type("net.minecraft.item.Item");
    private final Class<?> stack = type("net.minecraft.item.ItemStack");
    private final Class<?> block = type("net.minecraft.block.Block");
    private final Class<?> world = type("net.minecraft.world.World");
    private final Class<?> fluid = type("net.minecraftforge.fluids.FluidStack");
    private final Method lookup = world.getMethod("func_147438_o", int.class, int.class, int.class);
    private final Method place = world.getMethod("func_147465_d", int.class, int.class, int.class, block, int.class, int.class);
    private final Method set = type("net.minecraft.inventory.IInventory").getMethod("func_70299_a", int.class, stack);
    private final Method slot = type("net.minecraft.inventory.IInventory").getMethod("func_70301_a", int.class);
    private final Method steam = type("gregtech.api.util.GTModHandler").getMethod("getSteam", long.class);
    private final Object east = field(side, "EAST"), west = field(side, "WEST"), south = field(side, "SOUTH");
    private final Object machine = get(field(list, "Machine_LV_E_Furnace"), "getBlock");

    private final class Machine {
        final short id;
        final int metadata;
        final Object prototype;

        Machine(Object stack) throws Exception {
            id = ((Integer) get(stack, "func_77960_j")).shortValue();
            prototype = ((Object[]) field(api, "METATILEENTITIES"))[id];
            metadata = (Byte) get(prototype, "getTileEntityBaseType");
        }

        Object at(Object handle, int x, int y, int z, boolean build, Object facing) throws Exception {
            if (build) put(handle, x, y, z, machine, metadata);
            Object tile = lookup.invoke(handle, x, y, z);
            require(tile != null, "missing tile " + id + " at " + x + "," + y + "," + z);
            if (build) {
                tile.getClass().getMethod("setInitialValuesAsNBT", nbt, short.class).invoke(tile, null, id);
                if (facing != null) {
                    tile.getClass().getMethod("setFrontFacing", side).invoke(tile, facing);
                    get(tile, "enableWorking");
                }
            }
            require((Integer) get(tile, "getMetaTileID") == id, "wrong machine " + id);
            return tile;
        }
    }

    private final Machine turbine, furnace, tin, blast;
    private final int input, output, lines;
    private final long[] clocks, timers;
    private final int duration;
    private final Object[] ingredients, results;
    private final long loss;
    private final int fuelPerUse, euPerUse;
    private final String recipe;
    private static final int STEAM = 21000;
    private static final int BATCH = Integer.getInteger("nut.lab.industrialBatch", 4);
    private static final boolean STOCK = Boolean.getBoolean("nut.lab.supplyChests");
    private static final boolean FORK = Boolean.getBoolean("nut.lab.forkIndustry");
    private static final int LOADS = FORK ? 2 : 1;
    private final int expectedAmps, budget;
    private final int[] supplied;
    private long deliveredSteam;
    private boolean started;

    private Object entryStack(String name) throws Exception {
        return list.getMethod("get", long.class, Object[].class).invoke(field(list, name), 1L, new Object[0]);
    }

    // Each synthetic owner links a TecTech dynamo and a GT energy hatch
    // in separate dimensions. Only the initial transmitter is charged.
    // The global balance and all later transfers belong entirely to GT.
    private Machine transmitter, receiver;
    private Method balance;
    private int[] previousCharge;

    String wireless(int perPair, boolean build, int round, boolean last) throws Exception {
        require(Bukkit.isPrimaryThread() && perPair >= 1 && perPair <= 25 && clocks.length % 2 == 0,
                "invalid wireless setup");
        int count = perPair * clocks.length / 2;
        if (transmitter == null) {
            Class<?> tt = type("tectech.thing.CustomItemList");
            transmitter = new Machine(tt.getMethod("get", long.class, Object[].class)
                    .invoke(field(tt, "eM_dynamoWirelessMulti"), 1L, new Object[0]));
            receiver = new Machine(entryStack("Wireless_Hatch_Energy_LV"));
            Class<?> network = type("gregtech.common.misc.WirelessNetworkManager");
            balance = network.getMethod("getUserEU", java.util.UUID.class);
            require((Long) field(network, "ticks_between_energy_addition") == 2000L
                    && (Long) get(receiver.prototype, "maxEUStore") == 256000L
                    && receiver.prototype.getClass().getName().endsWith(".MTEWirelessEnergy")
                    && transmitter.prototype.getClass().getName().endsWith(".MTEHatchWirelessDynamoMulti"),
                    "changed wireless machines or cadence");
            previousCharge = new int[count];
        }
        long pending = 0, delivered = 0, credit = 0;
        for (int d = 0; d < clocks.length; d += 2) {
            Object a = get(Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d)), "getHandle");
            Object b = get(Bukkit.getWorld("PERSONAL_DIM_" + (1101 + d)), "getHandle");
            for (int j = 0; j < perPair; ++j) {
                int index = d / 2 * perPair + j;
                int x = 1 + j % 5 * 3, z = 1 + j / 5 * 3;
                java.util.UUID owner = java.util.UUID.nameUUIDFromBytes(("nut.lab.wireless." + index)
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                int target = index % 2 == 0 ? 256000 : 128000;
                int source = target + index + 1;
                Object tx = transmitter.at(j % 2 == 0 ? a : b, x, 165, z, build, east);
                Object rx = receiver.at(j % 2 == 0 ? b : a, x, 165, z, build, west);
                if (build) {
                    for (Object t : new Object[]{tx, rx}) {
                        t.getClass().getMethod("setOwnerName", String.class).invoke(t, "NutLab" + index);
                        t.getClass().getMethod("setOwnerUuid", java.util.UUID.class).invoke(t, owner);
                    }
                    require((Boolean) tx.getClass().getMethod("setStoredEU", long.class).invoke(tx, (long) source),
                            "transmitter refused initial buffer");
                }
                require(owner.equals(get(tx, "getOwnerUuid")) && owner.equals(get(rx, "getOwnerUuid")),
                        "wireless owner drift at " + index);
                long sent = (Long) get(tx, "getStoredEU");
                long received = (Long) get(rx, "getStoredEU");
                long global = ((java.math.BigInteger) balance.invoke(null, owner)).longValueExact();
                require((sent == source || sent == 0) && received >= previousCharge[index] && received <= target
                        && received % 128000 == 0 && global >= 0 && sent + received + global == source,
                        "wireless conservation " + index + " tx=" + sent + " rx=" + received + " stored=" + global);
                if (build) require(sent == source, "unexpected initial transfer");
                if (last || round == 0 && !build)
                    require(sent == 0 && received == target && global == index + 1,
                            "wireless completion " + index + " tx=" + sent + " rx=" + received + " stored=" + global);
                previousCharge[index] = (int) received;
                pending += sent;
                delivered += received;
                credit += global;
            }
        }
        return "wireless round=" + round + " links=" + count + " dynamo=" + transmitter.id + " hatch=" + receiver.id
                + " pending=" + pending + " delivered=" + delivered + " global=" + credit;
    }

    private int itemId(Object v) throws Exception {
        return (Integer) item.getMethod("func_150891_b", item).invoke(null, get(v, "func_77973_b"));
    }

    private String fingerprint(Object[] items) throws Exception {
        StringBuilder text = new StringBuilder();
        for (Object v : items) {
            if (text.length() != 0) text.append('+');
            if (v == null) {
                text.append('_');
                continue;
            }
            if ((Integer) read(v, "field_77994_a") < 1
                    || (Integer) get(v, "func_77960_j") == 32767 || (Boolean) get(v, "func_77942_o")) return null;
            text.append(itemId(v)).append('.').append(get(v, "func_77960_j"))
                    .append('x').append(read(v, "field_77994_a"));
        }
        return text.toString();
    }

    IndustrialProbe(int dimensions, int lines) throws Exception {
        require(Bukkit.isPrimaryThread(), "async industry setup");
        this.lines = lines;
        clocks = new long[dimensions];
        timers = new long[dimensions * (lines * (3 + LOADS) + 1)];
        furnace = new Machine(entryStack("Machine_LV_E_Furnace"));
        input = (Integer) get(furnace.prototype, "getInputSlot");
        output = (Integer) get(furnace.prototype, "getOutputSlot");
        turbine = new Machine(entryStack("Generator_Steam_Turbine_LV"));
        blast = new Machine(entryStack("Machine_Bricked_BlastFurnace"));
        Class<?> prefixes = type("gregtech.api.enums.OrePrefixes");
        Object material = field(type("gregtech.api.enums.Materials"), "Tin");
        tin = new Machine(type("gregtech.api.util.GTOreDictUnificator").getMethod("get", prefixes, Object.class, long.class)
                .invoke(null, field(prefixes, "cableGt01"), material, 1L));
        loss = 2L * (Long) read(tin.prototype, "mCableLossPerMeter");
        Object fuel = steam.invoke(null, (long) STEAM);
        Class<?> model = turbine.prototype.getClass();
        fuelPerUse = (Integer) model.getMethod("consumedFluidPerOperation", fluid).invoke(turbine.prototype, fuel);
        euPerUse = (Integer) model.getMethod("getFuelValue", fluid).invoke(turbine.prototype, fuel);
        require(loss > 0 && loss < 32 && fuelPerUse > 0 && euPerUse > 0, "unexpected LV setup");

        // Enough steam to finish exactly the configured batch and leave the
        // same tank reserve as the four-item control. No machine state edits.
        expectedAmps = LOADS * ((BATCH * 512 + 2048 + 29) / 30);
        int target = 3072 + expectedAmps * 33;
        require(target % euPerUse == 0 && loss == 2 && BATCH >= 4 && BATCH <= (STOCK ? 1536 : 128),
                "invalid line budget");
        budget = 3283 + target / euPerUse * fuelPerUse;
        require(FORK || BATCH != 4 || budget == STEAM, "changed fuel recipe");
        supplied = new int[dimensions * lines];

        // Select the same ordinary two-input ingot recipe in every JVM.
        // Clone its inputs only. Never change the recipe or its time or outputs.
        Object chosen = null;
        String best = null;
        int registered = 0;
        String example = null;
        for (Object candidate : (Collection<?>) get(get(blast.prototype, "getRecipeMap"), "getAllRecipes")) {
            registered++;
            int ticks = (Integer) read(candidate, "mDuration");
            Object[] in = (Object[]) read(candidate, "mInputs"), out = (Object[]) read(candidate, "mOutputs");
            // The recipe emitter leaves a hole for a second ore. Preserve
            // that slot between the iron and the additive, also on output.
            if (in.length == 0 || in[0] == null || itemId(in[0]) != 265) continue;
            if (example == null) example = ticks + " " + fingerprint(in) + ">" + fingerprint(out);
            if (ticks != 7200 || (in.length != 2 && in.length != 3) || in.length == 3 && in[1] != null
                    || in[in.length - 1] == null || out.length < 1 || out.length > 3 || out[0] == null
                    || itemId(in[in.length - 1]) != 263) continue;
            String a = fingerprint(in), b = fingerprint(out);
            if (a == null || b == null) continue;
            String key = a + ">" + b + "-" + ticks;
            if (best == null || key.compareTo(best) < 0) {
                chosen = candidate;
                best = key;
            }
        }
        require(chosen != null, "no suitable iron ingot blast recipe in " + registered + " entries, first iron " + example);
        ingredients = (Object[]) read(chosen, "mInputs");
        results = (Object[]) read(chosen, "mOutputs");
        duration = (Integer) read(chosen, "mDuration");
        recipe = best;
    }

    private void put(Object handle, int x, int y, int z, Object what, int metadata) throws Exception {
        require((Boolean) world.getMethod("func_147437_c", int.class, int.class, int.class).invoke(handle, x, y, z),
                "occupied test block " + x + "," + y + "," + z);
        require((Boolean) place.invoke(handle, x, y, z, what, metadata, 3), "placement failed " + x + "," + y + "," + z);
    }

    private Inventory inventory(World w, int x, int y, int z, Material type, boolean build) {
        Block b = w.getBlockAt(x, y, z);
        if (build) {
            require(b.getType() == Material.AIR, "occupied inventory position");
            b.setType(type);
        }
        require(b.getType() == type, "lost " + type);
        return ((InventoryHolder) b.getState()).getInventory();
    }

    private int items(Inventory inventory, Material expected) {
        int count = 0;
        for (ItemStack v : inventory.getContents()) {
            if (v == null || v.getType() == Material.AIR) continue;
            require(v.getType() == expected && v.getDurability() == 0, "wrong transport item " + v);
            count += v.getAmount();
        }
        return count;
    }

    private int count(Object tile, int index, int id) throws Exception {
        Object v = slot.invoke(tile, index);
        if (v == null) return 0;
        require(itemId(v) == id && (Integer) get(v, "func_77960_j") == 0, "wrong furnace item in " + index);
        return (Integer) read(v, "field_77994_a");
    }

    private static final boolean SPAN = Boolean.getBoolean("nut.lab.spanIndustry");
    private static int x(int i) {
        if (!SPAN) return 1 + 5 * (i % 3);
        // Keep the first line local. Split at the generator, cable pair, or
        // receiver on the east edge, and at the receiver on the west edge.
        return i % 3 == 0 ? 1 : i % 3 == 1 ? 15 - (i / 3 % 3) : -3;
    }
    private static final boolean DENSE = Boolean.getBoolean("nut.lab.denseIndustry");
    private static int y(int i) { return 105 + 6 * ((DENSE ? i % 180 : i) / 15); }
    private static int z(int i) {
        return (SPAN && i % 3 == 2 ? 2 : 1) + 3 * ((i / 3) % 5) - (DENSE ? 15 * (i / 180) : 0);
    }

    int fill() throws Exception {
        require(Bukkit.isPrimaryThread(), "async fuel");
        if (deliveredSteam == (long) budget * supplied.length) return 0;
        long before = deliveredSteam;
        for (int d = 0; d < clocks.length; d++) {
            Object handle = get(Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d)), "getHandle");
            for (int j = 0; j < lines; j++) {
                Object t = turbine.at(handle, x(j), y(j), z(j), false, east);
                Object tank = read(get(t, "getMetaTileEntity"), "mFluid");
                int level = tank == null ? 0 : (Integer) read(tank, "amount");
                int index = d * lines + j;
                int amount = Math.min(STEAM - level, budget - supplied[index]);
                require(amount >= 0, "overfilled turbine");
                if (amount == 0) continue;
                Object fuel = steam.invoke(null, (long) amount);
                int filled = (Integer) t.getClass().getMethod("fill", side, fluid, boolean.class).invoke(t, west, fuel, true);
                require(filled == amount, "steam accepted " + filled + "/" + amount);
                deliveredSteam += filled;
                supplied[index] += filled;
            }
        }
        return Math.toIntExact(deliveredSteam - before);
    }

    private void timer(Object tile, int index, long elapsed) throws Exception {
        long now = (Long) get(tile, "getTimer");
        if (started) require(now - timers[index] == elapsed, "timer " + index + " changed by "
                + (now - timers[index]) + ", world " + elapsed);
        timers[index] = now;
    }

    /** Disposable private-world matrix. Input and steam enter only in setup ticks. */
    final class Site {
        private final World level;
        private final Object handle;
        private final Lane[] lanes;
        private int target;

        Site(World level) throws Exception {
            require(Bukkit.isPrimaryThread() && !STOCK && !FORK && BATCH == 8, "unsupported matrix fixture");
            this.level = level;
            this.handle = get(level, "getHandle");
            this.lanes = new Lane[lines];
        }

        void anchorAt(int cx, int cz, boolean install) throws Exception {
            int x = cx * 16 + 4, z = cz * 16 + 4;
            if (install) {
                level.getChunkAt(cx, cz);
                Object type = field(type("mods.railcraft.common.blocks.machine.alpha.EnumMachineAlpha"), "ADMIN_ANCHOR");
                require((Boolean) get(type, "isEnabled"), "admin anchor unavailable");
                put(handle, x, 95, z, get(type, "getBlock"), (Integer) get(get(type, "getItem"), "func_77960_j"));
            } else {
                Object a = lookup.invoke(handle, x, 95, z);
                require(a != null && a.getClass().getName().endsWith(".TileAnchorAdmin"), "missing matrix anchor");
                level.getBlockAt(x, 95, z).setType(Material.AIR);
            }
        }

        private final class Lane {
            final Object[] nodes;
            final Inventory in, out, chest;
            final long[] last = new long[4];
            int filled;
            long clock = -1;

            Lane(int j, boolean build) throws Exception {
                int x = x(j), y = y(j), z = z(j);
                Object gen = turbine.at(handle, x, y, z, build, east);
                Object load = furnace.at(handle, x + 3, y, z, build, south);
                Object mte = get(load, "getMetaTileEntity");
                if (build) mte.getClass().getMethod("setMainFacing", side).invoke(mte, field(side, "NORTH"));
                Object a = tin.at(handle, x + 1, y, z, build, null);
                Object b = tin.at(handle, x + 2, y, z, build, null);
                if (build) connected(a, true, false);
                if (build) connected(b, true, false);
                nodes = new Object[]{gen, a, b, load};
                chest = inventory(level, x + 3, y - 2, z, Material.CHEST, build);
                out = inventory(level, x + 3, y - 1, z, Material.HOPPER, build);
                in = inventory(level, x + 3, y + 1, z, Material.HOPPER, build);
            }

            int tank() throws Exception {
                Object contents = read(get(nodes[0], "getMetaTileEntity"), "mFluid");
                return contents == null ? 0 : (Integer) read(contents, "amount");
            }

            void fuel(boolean finish) throws Exception {
                int amount = Math.min(STEAM - tank(), steamBudget() - filled);
                require(amount >= 0, "fuel overflow");
                if (amount > 0) {
                    Object t = nodes[0];
                    int actual = (Integer) t.getClass().getMethod("fill", side, fluid, boolean.class)
                            .invoke(t, west, steam.invoke(null, (long) amount), true);
                    require(actual == amount, "rejected matrix steam");
                    filled += actual;
                }
                require(!finish || filled == steamBudget(), "short steam " + filled + "/" + steamBudget());
            }

            int check(long time, boolean finish) throws Exception {
                for (int k = 0; k < nodes.length; ++k) {
                    long now = (Long) get(nodes[k], "getTimer");
                    require(clock < 0 || now - last[k] == time - clock,
                            "matrix clock drift " + k + " dt=" + (time - clock) + " vs " + (now - last[k]));
                    last[k] = now;
                }
                clock = time;
                require(connected(nodes[1], false, false) && connected(nodes[2], false, false), "disconnected line");
                Object load = nodes[3];
                int remaining = items(in, Material.COBBLESTONE) + count(load, input, 4);
                int pending = items(out, Material.STONE) + count(load, output, 1);
                int made = items(chest, Material.STONE);
                int max = (Integer) get(load, "getMaxProgress"), progress = (Integer) get(load, "getProgress");
                require((max == 0 || max == 128) && remaining + pending + made + (max > 0 ? 1 : 0) == target,
                        "matrix material balance " + remaining + "/" + pending + "/" + made + "/" + max);
                long g = (Long) get(get(nodes[0], "getMetaTileEntity"), "getEUVar");
                long e = (Long) get(get(load, "getMetaTileEntity"), "getEUVar");
                int consumed = filled - tank();
                long production = consumed / fuelPerUse * euPerUse;
                long work = (made + pending) * 512L + 4L * progress;
                require(g >= 0 && e >= 0 && consumed >= 0 && consumed % fuelPerUse == 0 && production >= g
                        && (production - g) % 33 == 0 && (production - g) / 33 * 30 == e + work,
                        "matrix packet balance " + production + "/" + g + "/" + e + "/" + work);
                if (finish) require(made == target && filled == steamBudget() && tank() == (target == 0 ? 0 : 3283)
                        && g == (target == 0 ? 0 : 3072) && e == 30L * amps() - work,
                        "matrix end target=" + target + " made=" + made + " tank=" + tank() + " EU=" + g + "/" + e);
                return made;
            }
        }

        private int amps() { return target == 0 ? 0 : (target * 512 + 2048 + 29) / 30; }
        private int steamBudget() { return target == 0 ? 0 : 3283 + (3072 + 33 * amps()) / euPerUse * fuelPerUse; }

        void install() throws Exception {
            require(lanes[0] == null, "duplicate site installation " + level.getName());
            require(anchor(handle, false), "site setup without an active ticket " + level.getName());
            for (int j = 0; j < lines; ++j) lanes[j] = new Lane(j, true);
        }

        /** Reopen a finished matrix batch without replacing blocks or refilling a single tank. */
        void resume(int items) throws Exception {
            require(Bukkit.isPrimaryThread() && lanes[0] == null && items > 0 && items <= 64
                    && items % BATCH == 0 && anchor(handle, false), "invalid resume " + level.getName());
            target = items;
            for (int j = 0; j < lines; ++j) {
                lanes[j] = new Lane(j, false);
                // The closed-form budget belongs to the test ledger only. The counters,
                // energy, sides, cable connections and inventories come from live tiles.
                lanes[j].filled = steamBudget();
            }
            require(audit(true) == target * lines, "restored batch mismatch " + level.getName());
        }

        // Longer runs without any inventory injection during the timed windows.
        void runBatch(int size) throws Exception {
            require(target == 0 && size > 0 && size <= 64 && size % BATCH == 0, "one bounded batch");
            target = size;
            require((3072 + 33 * amps()) % euPerUse == 0, "fractional fuel");
            for (Lane lane : lanes) {
                require(items(lane.in, Material.COBBLESTONE) == 0, "non-empty hopper");
                lane.in.setItem(0, new ItemStack(Material.COBBLESTONE, size));
            }
            topUpSteam();
        }

        void topUpSteam() throws Exception {
            for (Lane lane : lanes) if (lane.filled < steamBudget()) lane.fuel(false);
        }

        int blastProgress(boolean build) throws Exception {
            Object tile = blastAt(handle, build);
            if (build) return 0;
            Object m = get(tile, "getMetaTileEntity");
            int step = (Integer) read(m, "mProgresstime");
            int max = (Integer) read(m, "mMaxProgresstime");
            require((Boolean) read(m, "mMachine") && (completed(tile)
                    ? max == 0 && step == 0 : max == duration && step > 0 && step < duration),
                    "invalid blast output or progress " + step + "/" + max);
            return max == 0 ? duration : step;
        }

        void supply(boolean topUp) throws Exception {
            if (!topUp) target += BATCH;
            for (Lane lane : lanes) {
                if (!topUp) {
                    require(items(lane.in, Material.COBBLESTONE) == 0, "previous batch unfinished");
                    lane.in.setItem(0, new ItemStack(Material.COBBLESTONE, BATCH));
                }
                lane.fuel(topUp);
            }
        }

        int audit(boolean finish) throws Exception {
            require(anchor(handle, false), "ticket lost");
            int made = 0;
            for (Lane lane : lanes) made += lane.check(level.getFullTime(), finish);
            return made;
        }
    }

    private boolean anchorsStaged;

    // In this fixture, machines use the real active-chunk policy. Let the
    // normal Railcraft anchor take its tickets before placing the first line.
    void stageAnchors(boolean build) throws Exception {
        require(Bukkit.isPrimaryThread() && !started && !anchorsStaged, "invalid anchor setup");
        for (int d = 0; d < clocks.length; d++)
            anchor(get(Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d)), "getHandle"), build);
        anchorsStaged = true;
    }

    String verifyAdmission(int round) throws Exception {
        require(Bukkit.isPrimaryThread() && anchorsStaged && round >= 0, "missing anchor setup");
        Object cfg = field(type("net.minecraft.server.MinecraftServer"), "tileEntityConfig");
        require((Boolean) get(read(cfg, "skipTileEntityTicks"), "getValue"), "active chunk policy disabled");
        if (round > 0) {
            java.util.Map<?, ?> cache = (java.util.Map<?, ?>) field(
                    type("net.minecraftforge.cauldron.CauldronHooks"), "tileEntityCache");
            for (String name : new String[]{"gregtech.api.metatileentity.BaseMetaTileEntity",
                    "gregtech.api.metatileentity.BaseMetaPipeEntity", "net.minecraft.tileentity.TileEntityHopper"}) {
                Object rule = cache.get(type(name));
                require(rule != null && !(Boolean) read(rule, "tickNoPlayers")
                        && (Integer) read(rule, "tickInterval") == 1, "unexpected activation rule " + name);
            }
        }
        Class<?> pair = type("net.minecraft.world.ChunkCoordIntPair");
        Method contains = type("com.google.common.collect.Multimap").getMethod("containsKey", Object.class);
        Method active = type("net.minecraft.world.World").getMethod("isActiveChunk", int.class, int.class);
        int chunks = 0;
        for (int d = 0; d < clocks.length; d++) {
            Object handle = get(Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d)), "getHandle");
            require(anchor(handle, false), "inactive anchor " + d);
            Object tickets = get(handle, "getPersistentChunks");
            for (int cx = -1; cx <= 1; cx++) {
                Object pos = pair.getConstructor(int.class, int.class).newInstance(cx, 0);
                require((Boolean) contains.invoke(tickets, pos) && (Boolean) active.invoke(handle, cx, 0),
                        "inactive industrial chunk " + d + "/" + cx);
                chunks++;
            }
        }
        return "ticketIndustry round=" + round + " chunks=" + chunks + " policyClasses=" + (round == 0 ? 0 : 3);
    }

    private boolean anchor(Object handle, boolean build) throws Exception {
        if (build) {
            Object anchor = field(type("mods.railcraft.common.blocks.machine.alpha.EnumMachineAlpha"), "ADMIN_ANCHOR");
            require((Boolean) get(anchor, "isEnabled"), "Railcraft anchor unavailable");
            put(handle, 4, 95, 4, get(anchor, "getBlock"), (Integer) get(get(anchor, "getItem"), "func_77960_j"));
        }
        Object anchor = lookup.invoke(handle, 4, 95, 4);
        require(anchor != null && anchor.getClass().getName().equals("mods.railcraft.common.blocks.machine.alpha.TileAnchorAdmin"),
                "missing test anchor " + anchor);
        return (Boolean) get(anchor, "hasActiveTicket");
    }

    private Object blastAt(Object handle, boolean build) throws Exception {
        if (build) {
            Object casing = field(api, "sBlockCasings4");
            for (int x = 7; x <= 9; x++) for (int y = 200; y <= 203; y++) for (int z = 6; z <= 8; z++) {
                if (x == 8 && ((z == 7 && y > 200) || (y == 201 && z == 8))) continue;
                put(handle, x, y, z, casing, 15);
            }
        }
        Object controller = blast.at(handle, 8, 201, 8, build, south);
        if (build) for (int i = 0; i < ingredients.length; i++) {
            if (ingredients[i] != null) set.invoke(controller, i, get(ingredients[i], "func_77946_l"));
        }
        return controller;
    }

    private boolean completed(Object controller) throws Exception {
        for (int i = 0; i < 3; i++) {
            if (slot.invoke(controller, i) != null) return false;
            Object got = slot.invoke(controller, i + 3);
            if (i >= results.length || results[i] == null) {
                if (got != null) return false;
            } else if (got == null || !fingerprint(new Object[]{results[i]}).equals(fingerprint(new Object[]{got}))) {
                return false;
            }
        }
        return true;
    }

    private boolean connected(Object pipe, boolean build, boolean branch) throws Exception {
        Object cable = get(pipe, "getMetaTileEntity");
        if (build) {
            Method connect = cable.getClass().getMethod("connect", side);
            connect.invoke(cable, east);
            connect.invoke(cable, west);
            if (branch) connect.invoke(cable, south);
        }
        Method check = cable.getClass().getMethod("isConnectedAtSide", side);
        return (Boolean) check.invoke(cable, east) && (Boolean) check.invoke(cable, west)
                && (!branch || (Boolean) check.invoke(cable, south));
    }

    String check(boolean build, int round, boolean finish, MoveProbe moves) throws Exception {
        require(Bukkit.isPrimaryThread(), "async industry observation");
        int anchors = 0, formed = 0, finished = 0, maxStep = 0, fed = 0, sent = 0, waiting = 0, made = 0, connected = 0;
        long generated = 0, left = 0, stored = 0, transported = 0, burned = 0, overhead = 0;
        int stock = 0;
        for (int d = 0; d < clocks.length; d++) {
            World w = Bukkit.getWorld("PERSONAL_DIM_" + (1100 + d));
            Object handle = get(w, "getHandle");
            long elapsed = w.getFullTime() - clocks[d];
            if (started) require(elapsed > 0, "stationary world " + d);
            clocks[d] = w.getFullTime();
            int index = d * ((3 + LOADS) * lines + 1);
            if (anchor(handle, build && !anchorsStaged)) anchors++;
            Object controller = blastAt(handle, build);
            timer(controller, index++, elapsed);
            Object multi = get(controller, "getMetaTileEntity");
            boolean structure = (Boolean) read(multi, "mMachine");
            boolean steel = completed(controller);
            int step = (Integer) read(multi, "mProgresstime");
            int maximum = (Integer) read(multi, "mMaxProgresstime");
            require(maximum == 0 || maximum == duration, "wrong primitive blast duration " + maximum + " for " + recipe);
            if (structure) formed++;
            if (steel) finished++;
            maxStep = Math.max(maxStep, step);
            boolean partial = Boolean.getBoolean("nut.lab.partialBlast");
            if (finish) require(structure && (partial ? !steel && maximum == duration && step > 0 && step < duration
                    : steel && maximum == 0 && step == 0), "blast outcome in " + d
                    + " formed=" + structure + " output=" + steel + " step=" + step + "/" + maximum + " " + recipe);

            for (int j = 0; j < lines; j++) {
                int x = x(j), y = y(j), z = z(j);
                Object gen = turbine.at(handle, x, y, z, build, east);
                Object smelter = furnace.at(handle, x + 3, y, z, build, south);
                if (build) {
                    Object mte = get(smelter, "getMetaTileEntity");
                    mte.getClass().getMethod("setMainFacing", side).invoke(mte, field(side, "NORTH"));
                }
                Object sideLoad = null;
                if (FORK) {
                    sideLoad = furnace.at(handle, x + 2, y, z + 1, build, east);
                    if (build) {
                        Object mte = get(sideLoad, "getMetaTileEntity");
                        mte.getClass().getMethod("setMainFacing", side).invoke(mte, west);
                    }
                }
                Object first = tin.at(handle, x + 1, y, z, build, null);
                Object second = tin.at(handle, x + 2, y, z, build, null);
                boolean firstOK = connected(first, build, false), secondOK = connected(second, build, FORK);
                if (firstOK && secondOK) connected++;
                timer(gen, index++, elapsed);
                timer(first, index++, elapsed);
                timer(second, index++, elapsed);
                timer(smelter, index++, elapsed);

                if (FORK) timer(sideLoad, index++, elapsed);
                long e = 0, used = 0;
                for (int k = 0; k < LOADS; ++k) {
                    Object load = k == 0 ? smelter : sideLoad;
                    int cx = x + 3 - k, cz = z + k;
                    Inventory box = inventory(w, cx, y - 2, cz, Material.CHEST, build);
                    Inventory out = inventory(w, cx, y - 1, cz, Material.HOPPER, build);
                    Inventory in = inventory(w, cx, y + 1, cz, Material.HOPPER, build);
                    // The longer run uses one ordinary source chest above the input hopper.
                    // Stock it once. Every subsequent item enters via vanilla hopper pulls.
                    Inventory source = STOCK ? inventory(w, cx, y + 2, cz, Material.CHEST, build) : in;
                    require(source.getSize() == (STOCK ? 27 : 5), "unexpected stock inventory");
                    if (build) for (int n = 0; n < BATCH; n += 64)
                        source.setItem(n / 64, new ItemStack(Material.COBBLESTONE, Math.min(64, BATCH - n)));
                    int upstream = STOCK ? items(source, Material.COBBLESTONE) : 0;
                    stock += upstream;
                    int inputs = upstream + items(in, Material.COBBLESTONE) + count(load, input, 4);
                    int pending = items(out, Material.STONE) + count(load, output, 1);
                    int delivered = items(box, Material.STONE);
                    if (moves != null) moves.checkLane((d * lines + j) * LOADS + k, upstream, delivered);
                    int max = (Integer) get(load, "getMaxProgress");
                    int progress = (Integer) get(load, "getProgress");
                    require((max == 0 || max == 128) && inputs + pending + delivered + (max > 0 ? 1 : 0) == BATCH,
                            "material balance " + inputs + "/" + pending + "/" + delivered + " progress " + progress + "/" + max);
                    fed += inputs;
                    waiting += pending;
                    made += delivered;
                    if (max > 0) sent++;
                    long buffer = (Long) get(get(load, "getMetaTileEntity"), "getEUVar");
                    long work = (pending + delivered) * 512L + 4L * progress;
                    require(buffer >= 0 && (work + buffer) % 30 == 0, "non-integral branch packets " + work + "/" + buffer);
                    if (finish) require(delivered == BATCH && buffer == 30L * (expectedAmps / LOADS) - BATCH * 512L,
                            "final furnace " + j + "." + k + " delivered=" + delivered + " EU=" + buffer);
                    e += buffer;
                    used += work;
                }
                Object generator = get(gen, "getMetaTileEntity");
                Object tank = read(generator, "mFluid");
                int steamLeft = tank == null ? 0 : (Integer) read(tank, "amount");
                long g = (Long) get(generator, "getEUVar");
                int lane = d * lines + j;
                if (!build && !started) {
                    // Only a completed furnace batch is eligible for a restart.
                    supplied[lane] = budget;
                    deliveredSteam += budget;
                }
                int consumed = supplied[lane] - steamLeft;
                long production = consumed / fuelPerUse * euPerUse;
                // GT BaseMetaTileEntity debits voltage + 2^(tier-1) per emitted packet.
                // For LV the generator spends 33 EU, emits 32, and two tin cables
                // deliver 30. Use raw EU, since getStoredEU clamps a final full packet.
                long voltage = (Long) get(gen, "getOutputVoltage");
                require(voltage == 32, "unexpected LV voltage " + voltage);
                long amps = (production - g) / (voltage + 1);
                if (build) require(steamLeft == 0 && g == 0 && e == 0, "unexpected energy at setup");
                if (!build) {
                    require(steamLeft >= 0 && steamLeft <= STEAM && consumed > 0 && consumed % fuelPerUse == 0
                            && amps > 0 && production == g + (voltage + 1) * amps && amps * (voltage - loss) == used + e,
                            "line energy " + j + " generated=" + production + " kept=" + g + " amps=" + amps
                            + " loss=" + loss + " spent=" + used + " stored=" + e + " tank=" + steamLeft);
                }
                if (finish) require(firstOK && secondOK && amps == expectedAmps
                        && supplied[lane] == budget && steamLeft == 3283
                        && g == 3072 && e == 30L * expectedAmps - LOADS * BATCH * 512L, "line " + j
                        + " connected=" + firstOK + "/" + secondOK + " tank=" + steamLeft + " EU=" + g + "/" + e);
                overhead += amps;
                generated += production;
                left += steamLeft;
                stored += g + e;
                transported += amps * loss;
                burned += used;
            }
        }
        started = true;
        return "industrial round=" + round + " lines=" + (lines * clocks.length) + " furnaces=" + furnace.id
                + " turbine=" + turbine.id + " tin=" + tin.id + " blast=" + blast.id + " recipe=" + recipe
                + " anchors=" + anchors + " formed=" + formed + " completed=" + finished + " blastStep=" + maxStep
                + " connected=" + connected + " inputs=" + fed + " running=" + sent + " waiting=" + waiting
                + " delivered=" + made + " steam=" + left + " generated=" + generated
                + " stored=" + stored + " emitterLoss=" + overhead + " cableLoss=" + transported
                + " used=" + burned + " timer=" + timers[0] + " batch=" + BATCH + " supplied=" + deliveredSteam
                + (STOCK ? " stock=" + stock : "") + (FORK ? " loads=" + LOADS : "");
    }
}
