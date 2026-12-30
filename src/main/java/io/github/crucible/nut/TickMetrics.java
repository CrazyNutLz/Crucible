package io.github.crucible.nut;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.LogManager;

/** Optional local history. Only numeric samples cross the thread boundary. */
final class TickMetrics {
    static final String HEADER = "epochMs,uptimeMs,window,ticks,intervals,spanMs,tps,meanMs,p95Ms,p99Ms,maxMs,"
            + "maxGapMs,over50,over100,over1000,saveTicks,saveMeanMs,saveMaxMs,heapUsedBytes,"
            + "heapCommittedBytes,heapMaxBytes,gcCount,gcMs,droppedWindows\n";
    private final AtomicLong dropped = new AtomicLong();
    private final ThreadPoolExecutor writer;
    private final History history;
    private long[] samples;
    private long previousEnd, maxGap, span, saveMax, sequence;
    private int intervals;
    private boolean started;

    static TickMetrics create(int ticks) {
        return Boolean.getBoolean("nut.tickHistory")
                ? new TickMetrics(ticks, new History(Paths.get("logs", "CrucibleNut"), 2 * 1024 * 1024, 8)) : null;
    }

    TickMetrics(int ticks, History history) {
        this.history = history;
        samples = new long[ticks];
        writer = new ThreadPoolExecutor(0, 1, 120, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(4), r -> {
            Thread thread = new Thread(r, "Nut-TickHistory");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
    }

    // Use successive tick ends. The first window has one fewer interval.
    void sample(int index, long end, long nanos, boolean save) {
        samples[index] = nanos;
        if (save && nanos > saveMax) saveMax = nanos;
        if (started) {
            long gap = end - previousEnd;
            maxGap = Math.max(maxGap, gap);
            span += gap;
            intervals++;
        }
        started = true;
        previousEnd = end;
    }

    void publish(int saves, long saveTotal) {
        long[] sealed = samples;
        samples = new long[sealed.length];
        long time = System.currentTimeMillis(), window = ++sequence;
        long duration = span, gap = maxGap, peakSave = saveMax;
        int n = intervals;
        span = maxGap = saveMax = intervals = 0;
        try {
            writer.execute(() -> {
                try {
                    String row = row(time, window, n, duration, gap, sealed, saves, saveTotal, peakSave, dropped.get());
                    history.append(row);
                } catch (IOException | RuntimeException e) {
                    long count = dropped.incrementAndGet();
                    if (count == 1 || count % 60 == 0)
                        LogManager.getLogger("NutMetrics").warn("[NutMetrics] droppedWindows=" + count
                                + " reason=" + e.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException unavailable) {
            dropped.incrementAndGet(); // Never run the writer or wait for disk on the server thread.
        }
    }

    void close() { writer.shutdown(); }
    boolean await(long ms) throws InterruptedException { return writer.awaitTermination(ms, TimeUnit.MILLISECONDS); }
    long dropped() { return dropped.get(); }

    static String row(long time, long window, int intervals, long span, long gap, long[] samples,
                      int saves, long saveTotal, long peakSave, long dropped) {
        Arrays.sort(samples);
        long total = 0, gc = 0, gcTime = 0;
        int over = 0, hundred = 0, second = 0, n = samples.length;
        for (long value : samples) {
            total += value;
            if (value > 50000000L) over++;
            if (value > 100000000L) hundred++;
            if (value > 1000000000L) second++;
        }
        // Heap and collector totals are sampled at reporting time, not inside the measured tick.
        Runtime runtime = Runtime.getRuntime();
        long free = runtime.freeMemory(), committed = runtime.totalMemory(), used = Math.max(0, committed - free);
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long count = bean.getCollectionCount(), millis = bean.getCollectionTime();
            gc = gc < 0 || count < 0 ? -1 : gc + count;
            gcTime = gcTime < 0 || millis < 0 ? -1 : gcTime + millis;
        }
        double tps = span <= 0 ? 0 : intervals * 1e9 / span;
        double mean = total / 1e6 / n, p95 = samples[(n * 95 - 1) / 100] / 1e6;
        double p99 = samples[(n * 99 - 1) / 100] / 1e6, max = samples[n - 1] / 1e6;
        // Reuse the sorted, sealed window on the existing history writer.
        NutDiagnostics.window(time, window, n, tps, mean, p95, p99, max, hundred, saves, dropped);
        return String.format(Locale.ROOT,
                "%d,%d,%d,%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%d,%d,%d,%d,%.4f,%.4f,%d,%d,%d,%d,%d,%d\n",
                time, ManagementFactory.getRuntimeMXBean().getUptime(), window, n, intervals, span / 1e6,
                tps, mean, p95, p99, max, gap / 1e6, over, hundred, second,
                saves, saves == 0 ? 0 : saveTotal / 1e6 / saves, peakSave / 1e6, used, committed, runtime.maxMemory(),
                gc, gcTime, dropped);
    }

    /** Fixed slots avoid rename dependencies on Windows. The newest slot is never truncated. */
    static class History {
        private final byte[] prefix;
        private final String stem;
        private final Path folder;
        private final int limit, volumes;
        private int current = -1;

        History(Path folder, int limit, int volumes) {
            this(folder, limit, volumes, "ticks-", HEADER);
        }

        History(Path folder, int limit, int volumes, String stem, String header) {
            this.stem = stem;
            prefix = header.getBytes(StandardCharsets.US_ASCII);
            this.folder = folder;
            this.limit = limit;
            this.volumes = volumes;
        }

        private Path path(int slot) { return folder.resolve(stem + slot + ".csv"); }

        private int newest() throws IOException {
            long latest = Long.MIN_VALUE;
            int result = -1;
            for (int i = 0; i < volumes; ++i) {
                Path file = path(i);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                long stamp = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis();
                if (stamp > latest) {
                    result = i;
                    latest = stamp;
                }
            }
            return result;
        }

        void append(String row) throws IOException {
            byte[] data = row.getBytes(StandardCharsets.US_ASCII);
            if (prefix.length + data.length > limit) throw new IOException("Oversized history record");
            Path parent = folder.toAbsolutePath().getParent();
            // The server creates logs. Never follow a redirected history directory.
            if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("No local logs directory");
            if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(folder);
                } catch (java.nio.file.FileAlreadyExistsException race) {
                    // Another writer won. Validate it with the same no-follow checks below.
                }
            }
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
                    || !folder.toAbsolutePath().normalize().equals(folder.toRealPath()))
                throw new IOException("Invalid metrics directory");
            if (current < 0) current = newest();
            IOException problem = null;
            for (int n = 0; n < volumes; ++n) {
                int slot = ((current < 0 ? 0 : current) + n) % volumes;
                try {
                    if (attempt(slot, data)) {
                        current = slot;
                        return;
                    }
                } catch (java.nio.channels.OverlappingFileLockException busy) {
                    // An in-process reader may have locked an old volume.
                } catch (IOException ex) {
                    problem = ex;
                }
            }
            throw new IOException("No writable metrics slot", problem);
        }

        private boolean attempt(int slot, byte[] data) throws IOException {
            Path file = path(slot);
            if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
            try (FileChannel out = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 FileLock lock = out.tryLock()) {
                if (lock == null) return false;
                long size = out.size();
                if (size > 0) {
                    if (size < prefix.length || size > limit) return false;
                    ByteBuffer head = ByteBuffer.allocate(prefix.length);
                    while (head.hasRemaining()) if (out.read(head) <= 0) return false;
                    if (!Arrays.equals(prefix, head.array())) return false;
                    ByteBuffer last = ByteBuffer.allocate(1);
                    if (out.read(last, size - 1) != 1) return false;
                    if (size + data.length > limit || last.get(0) != '\n') {
                        if (slot == current) return false;
                        out.truncate(0);
                        size = 0;
                    }
                }
                out.position(size);
                if (size == 0) write(out, prefix);
                write(out, data);
                return true;
            }
        }

        private static void write(FileChannel channel, byte[] data) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) if (channel.write(buffer) <= 0)
                throw new IOException("No progress writing history");
        }
    }
}
