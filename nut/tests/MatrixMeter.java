package nut.test;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import org.bukkit.World;

/** Main-thread lab counters. Reuses the server's per-world ring, with no callbacks into machines. */
final class MatrixMeter {
    private final ThreadMXBean cpu = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final OperatingSystemMXBean os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final Runtime runtime = Runtime.getRuntime();
    private final long thread = Thread.currentThread().getId();
    private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
    private final long[][] ring;
    private final long[] clock, worldNs;
    private final World[] worlds;
    private final int first, length;
    private long allocated, main, process, heap, peak, elapsed, count, pause, saveBytes, saveCpu;
    private int events, cursor;

    MatrixMeter(World[] levels, Map<Integer, long[]> times, int first, int ticks) {
        this.first = first;
        this.length = ticks;
        if (first % 400 != 1 || ticks < 400 || ticks % 400 != 0 || !cpu.isThreadAllocatedMemoryEnabled()
                || !cpu.isThreadCpuTimeEnabled() || os.getProcessCpuTime() < 0)
            throw new IllegalStateException("unsupported timing");
        worlds = levels;
        clock = new long[levels.length];
        ring = new long[levels.length][];
        worldNs = new long[levels.length];
        for (int i = 0; i < levels.length; ++i) {
            ring[i] = times.get(1100 + i);
            if (ring[i] == null || ring[i].length != 100) throw new IllegalStateException("world timer " + i);
        }
    }

    private long gc(boolean ms) {
        long n = 0;
        for (GarbageCollectorMXBean bean : collectors)
            n += ms ? bean.getCollectionTime() : bean.getCollectionCount();
        return n;
    }

    private long used() { return runtime.totalMemory() - runtime.freeMemory(); }

    void begin(int tick, int saved) {
        if (tick != first) throw new IllegalStateException("late start");
        events = saved;
        for (int i = 0; i < worlds.length; ++i) clock[i] = worlds[i].getFullTime();
        count = gc(false);
        pause = gc(true);
        heap = peak = used();
        process = os.getProcessCpuTime();
        main = cpu.getCurrentThreadCpuTime();
        elapsed = System.nanoTime();
        allocated = cpu.getThreadAllocatedBytes(thread);
    }

    void sample(int tick) {
        // This is the start of tick t. Read the completed entry at t - 1.
        if (tick != first + ++cursor || cursor > length) throw new IllegalStateException("meter interval");
        if (tick % 400 == 1) {
            saveBytes += cpu.getThreadAllocatedBytes(thread);
            saveCpu += cpu.getCurrentThreadCpuTime();
        }
        int slot = (tick - 1) % 100;
        for (int i = 0; i < ring.length; ++i) worldNs[i] += ring[i][slot];
        if (tick % 20 == 1) peak = Math.max(peak, used());
        if (tick % 400 == 0) {
            saveCpu -= cpu.getCurrentThreadCpuTime();
            saveBytes -= cpu.getThreadAllocatedBytes(thread);
        }
    }

    String finish(int tick, int saved) {
        long bytes = cpu.getThreadAllocatedBytes(thread) - allocated;
        long wall = System.nanoTime() - elapsed;
        long server = cpu.getCurrentThreadCpuTime() - main;
        long proc = os.getProcessCpuTime() - process;
        long heapEnd = used();
        long collections = gc(false) - count, gcMs = gc(true) - pause;
        if (tick != first + length || cursor != length || saveBytes < 0 || saveBytes > bytes
                || saveCpu < 0 || saveCpu > server || wall <= 0 || proc < 0)
            throw new IllegalStateException("invalid MXBean counters");
        long total = 0, max = 0, firstGroup = 0;
        for (int i = 0; i < worlds.length; ++i) {
            if (worlds[i].getFullTime() - clock[i] != length || worldNs[i] <= 0)
                throw new IllegalStateException("missed world ticks " + i + " dt="
                        + (worlds[i].getFullTime() - clock[i]) + " worldNs=" + worldNs[i]);
            total += worldNs[i];
            if (i < 32) firstGroup += worldNs[i];
            max = Math.max(max, worldNs[i]);
        }
        return " first=" + first + " ticks=" + length + " n=" + worlds.length + " bytes=" + bytes
                + " saveBytes=" + saveBytes + " cpuNs=" + server + " saveCpuNs=" + saveCpu
                + " processNs=" + proc + " wallNs=" + wall + " gcCount=" + collections + " gcMs=" + gcMs
                + " heapStart=" + heap + " heapEnd=" + heapEnd + " heapPeak=" + peak
                + " committed=" + runtime.totalMemory() + " worldNs=" + total + " first32Ns=" + firstGroup
                + " topNs=" + max + " saveEvents=" + (saved - events);
    }
}
