import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * JDK 21, offline. Keep only method names and counters, never sampled values,
 * JVM properties, object contents, source paths or recorded event messages.
 * Categories are mutually exclusive. Methods within one stack are inclusive.
 */
public final class HotStacks {
    private static final String SERVER = "net.minecraft.server.MinecraftServer.";
    private static final String WORLD = "net.minecraft.world.World.";
    private static final String BUS = "cpw.mods.fml.common.eventhandler.";
    private static final String FML = "cpw.mods.fml.common.FMLCommonHandler.";

    private static final class Table {
        final Map<String, Long> data = new HashMap<>();
        long total;

        void add(String key, long weight) {
            data.merge(key, weight, Long::sum);
            total += weight;
        }

        void print(String title, int limit) {
            if (data.isEmpty()) return;
            System.out.printf("## %s %d%n", title, total);
            data.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                    .thenComparing(Map.Entry.comparingByKey())).limit(limit)
                    .forEach(e -> System.out.println(e.getValue() + " " + e.getKey()));
        }
    }

    private static final class Profile {
        final Table phase = new Table(), leaf = new Table(), frameType = new Table(),
                inclusive = new Table(), route = new Table(), payload = new Table(), core = new Table(),
                bci = new Table(), source = new Table();
        long samples;

        void record(List<String> stack, String bucket, RecordedFrame top, String object, long weight) {
            ++samples;
            phase.add(bucket, weight);
            String site = stack.get(0) + ":" + top.getLineNumber();
            leaf.add(site, weight);
            // JFR uses the runtime method after all pack transforms. A sample
            // can be attributed to a nearby safepoint, not the exact instruction.
            bci.add(site + " bci=" + top.getBytecodeIndex() + " " + top.getType(), weight);
            frameType.add(top.getType(), weight);
            route.add(String.join(" <- ", stack.subList(0, Math.min(stack.size(), 5))), weight);
            if (object != null) {
                payload.add(object, weight);
                source.add(object + " at " + site, weight);
            }
            Set<String> seen = new HashSet<>();
            boolean first = true;
            for (String m : stack) {
                if (seen.add(m)) inclusive.add(m, weight);
                if (first && isCore(m)) {
                    core.add(m, weight);
                    first = false;
                }
            }
        }

        void print(String group, int n) {
            System.out.println(group + " samples " + samples);
            phase.print(group + " phases", n);
            payload.print(group + " allocated class", n);
            frameType.print(group + " frame type", n);
            leaf.print(group + " leaf", n);
            bci.print(group + " bytecode", n);
            source.print(group + " class and leaf", n);
            route.print(group + " paths", n);
            core.print(group + " first core frame", n);
            inclusive.print(group + " inclusive", n);
        }
    }

    static boolean isCore(String m) {
        return m.startsWith("net.minecraft.") || m.startsWith("net.minecraftforge.")
                || m.startsWith("thermos.") || m.startsWith("org.bukkit.") || m.startsWith("org.spigotmc.")
                || m.startsWith("io.github.crucible.") || m.startsWith("cpw.mods.fml.");
    }

    static String phase(List<String> stack) {
        // Match the SRG names used by the running 1.7.10 server, not just MCP.
        boolean probe = false, handler = false, gt = false, cable = false, power = false, worldHandler = false;
        boolean ae = false, tileLoop = false, hopper = false, world = false, tick = false, serverHandler = false;
        for (String m : stack) {
            if (m.equals(SERVER + "func_71267_a") || m.equals(SERVER + "saveAllWorlds")
                    || m.equals(FML + "handleWorldDataSave") || m.equals("net.minecraft.world.WorldServer.func_73044_a")
                    || m.startsWith("io.github.crucible.nut.EmptyWorldUnloads.")) return "save_or_unload";
            probe |= m.startsWith("nut.test.") || m.startsWith("io.github.crucible.nut.TickProfile.")
                    || m.startsWith("io.github.crucible.nut.ProfileWindow")
                    || m.startsWith("io.github.crucible.nut.ServerEvents.")
                    || m.startsWith("io.github.crucible.nut.TileQueries.");
            handler |= m.equals(BUS + "EventBus.post");
            serverHandler |= m.equals(FML + "onPreServerTick") || m.equals(FML + "onPostServerTick");
            worldHandler |= m.equals(FML + "onPreWorldTick") || m.equals(FML + "onPostWorldTick");
            gt |= m.startsWith("gregtech.");
            cable |= m.endsWith(".MTECable.transferElectricity");
            power |= m.endsWith(".IEnergyConnected$Util.emitEnergyToNetwork");
            ae |= m.startsWith("appeng.");
            hopper |= m.startsWith("net.minecraft.tileentity.TileEntityHopper.");
            tileLoop |= m.equals(WORLD + "func_72939_s") || m.equals(WORLD + "updateEntities");
            world |= m.equals("net.minecraft.world.WorldServer.func_72835_b");
            tick |= m.equals(SERVER + "func_71217_p") || m.equals(SERVER + "tick");
        }
        if (probe) return "probe";
        if (!tick) return "outside_tick_or_truncated";
        if (cable) return "cable";
        if (power) return "energy_emission_other";
        if (handler && worldHandler) return "world_event";
        if (handler && serverHandler) return ae ? "server_event_ae" : "server_event_other";
        if (handler) return "other_event";
        if (ae) return "ae_other";
        if (gt) return "gt_other";
        if (hopper) return "hopper_other";
        if (tileLoop) return "entity_loop_other";
        return world ? "world_tick_other" : "tick_other";
    }

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        long start = Long.parseLong(args[1]), end = Long.parseLong(args[2]);
        int n = Integer.parseInt(args[3]);
        String filter = args[4];
        String allocated = args.length > 7 ? args[7] : "";
        if (start >= end || n <= 0 || n > 200) throw new IllegalArgumentException("Invalid window or limit");
        Profile execution = new Profile(), allocations = new Profile(), nativeCalls = new Profile();
        Table cpuAll = new Table(), allocAll = new Table();
        long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
        long withoutStacks = 0;
        boolean matched = false;
        String expectedRoot = "-Dnut.lab.root=" + Path.of(args[5]).toRealPath() + " ";
        try (RecordingFile in = new RecordingFile(path)) {
            while (in.hasMoreEvents()) {
                RecordedEvent event = in.readEvent();
                if ("jdk.JVMInformation".equals(event.getEventType().getName())) {
                    if (!(event.getString("jvmArguments") + " ").contains(expectedRoot)
                            || !event.getString("javaArguments").startsWith(args[6] + " "))
                        throw new IllegalArgumentException("Recording does not match the lab");
                    matched = true;
                }
                if ("jdk.DataLoss".equals(event.getEventType().getName()))
                    throw new IllegalArgumentException("Recording contains lost data");
                long ms = event.getStartTime().toEpochMilli();
                if (ms < start || ms >= end) continue;
                String type = event.getEventType().getName();
                boolean java = type.equals("jdk.ExecutionSample");
                boolean allocation = type.equals("jdk.ObjectAllocationSample");
                if (!(allocation || java || type.equals("jdk.NativeMethodSample"))) continue;
                var thread = allocation ? event.getThread() : event.getThread("sampledThread");
                if (thread == null || !"Server thread".equals(thread.getJavaName())) continue;
                var trace = event.getStackTrace();
                if (trace == null || trace.getFrames().isEmpty()) {
                    ++withoutStacks;
                    continue;
                }
                List<String> names = new ArrayList<>();
                for (RecordedFrame frame : trace.getFrames()) {
                    var method = frame.getMethod();
                    names.add(method.getType().getName() + "." + method.getName());
                }
                first = Math.min(first, ms);
                last = Math.max(last, ms);
                String group = phase(names);
                long weight = allocation ? event.getLong("weight") : 1;
                if (allocation) allocAll.add(group, weight);
                if (java) cpuAll.add(group, weight);
                if (group.equals("save_or_unload") || group.equals("probe")
                        || group.equals("outside_tick_or_truncated")) continue;
                if (!filter.isEmpty() && names.stream().noneMatch(m -> m.contains(filter))) continue;
                Profile dest = allocation ? allocations : java ? execution : nativeCalls;
                String obj = allocation ? event.getClass("objectClass").getName() : null;
                if (!allocated.isEmpty() && !allocated.equals(obj)) continue;
                dest.record(names, group, trace.getFrames().get(0), obj, weight);
            }
        }
        if (!matched) throw new IllegalArgumentException("Recording lacks lab identity");
        if (first > last || cpuAll.total == 0) throw new IllegalArgumentException("No server execution samples");
        System.out.printf("Covered samples %s to %s, server events missing a stack %d%n",
                Instant.ofEpochMilli(first), Instant.ofEpochMilli(last), withoutStacks);
        cpuAll.print("all cpu", 32);
        allocAll.print("all allocation estimates in bytes", 32);
        if (!allocated.isEmpty()) System.out.println("Detailed allocation type " + allocated);
        execution.print("cpu", n);
        allocations.print("allocation", n);
        nativeCalls.print("native", n);
    }
}
