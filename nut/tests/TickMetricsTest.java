package io.github.crucible.nut;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class TickMetricsTest {
    private static void need(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static String text(Path p) throws IOException {
        return new String(Files.readAllBytes(p), StandardCharsets.US_ASCII);
    }

    private static void rolling(Path folder) throws Exception {
        int limit = TickMetrics.HEADER.length() + 10;
        TickMetrics.History history = new TickMetrics.History(folder, limit, 3);
        for (int i = 1; i <= 20; i++) history.append(String.format(Locale.ROOT, "%04d\n", i));
        Path a = folder.resolve("ticks-0.csv"), b = folder.resolve("ticks-1.csv"), c = folder.resolve("ticks-2.csv");
        need(text(a).equals(TickMetrics.HEADER + "0019\n0020\n")
                && text(b).endsWith("0015\n0016\n") && text(c).endsWith("0017\n0018\n"), "wrap");
        Files.setLastModifiedTime(b, FileTime.fromMillis(1000));
        Files.setLastModifiedTime(c, FileTime.fromMillis(2000));
        history = new TickMetrics.History(folder, limit, 3);
        try (FileChannel held = FileChannel.open(b, StandardOpenOption.WRITE); FileLock lock = held.lock()) {
            history.append("0021\n");
            need(text(c).endsWith("0021\n") && text(a).endsWith("0020\n"), "locked rotation");
        }
        Files.write(c, new byte[]{'X'}, StandardOpenOption.APPEND);
        history.append("0022\n"); // never join a torn row
        need(text(a).equals(TickMetrics.HEADER + "0022\n"), "partial record recovery");
        Files.write(b, "unrelated".getBytes(StandardCharsets.US_ASCII));
        for (int i = 23; i < 88; ++i) history.append(String.format(Locale.ROOT, "%04d\n", i));
        for (Path file : Arrays.asList(a, b, c)) need(Files.size(file) <= limit, "limit");
        need(text(b).equals("unrelated") && (text(a) + text(c)).contains("0087\n"), "foreign file");
        try {
            history.append("00000000000\n");
            throw new AssertionError("oversized record");
        } catch (IOException expected) { }
        System.out.println("PASS: fixed volume limit, multiple wraps, restart, locked slot, torn tail and foreign file");
    }

    private static void sample(TickMetrics metrics, int window) {
        for (int i = 0; i < 100; ++i) {
            long end = (window * 100L + i) * 50000000L;
            metrics.sample(i, end, (i + 1) * 1000000L, i == 99);
        }
        metrics.publish(1, 100000000);
    }

    private static void values(Path folder) throws Exception {
        TickMetrics metrics = new TickMetrics(100, new TickMetrics.History(folder, 4096, 3));
        sample(metrics, 0);
        sample(metrics, 1);
        metrics.close();
        need(metrics.await(10000) && metrics.dropped() == 0, "drain");
        List<String> rows = Files.readAllLines(folder.resolve("ticks-0.csv"), StandardCharsets.US_ASCII);
        need(rows.size() == 3 && (rows.get(0) + "\n").equals(TickMetrics.HEADER), "schema");
        for (int n = 1; n <= 2; n++) {
            String[] row = rows.get(n).split(",");
            need(row.length == 24 && row[2].equals(String.valueOf(n)) && row[3].equals("100")
                    && row[4].equals(n == 1 ? "99" : "100") && row[6].equals("20.0000")
                    && row[7].equals("50.5000") && row[8].equals("95.0000") && row[9].equals("99.0000")
                    && row[10].equals("100.0000") && row[11].equals("50.0000")
                    && row[12].equals("50") && row[13].equals("0") && row[14].equals("0")
                    && row[15].equals("1") && row[16].equals("100.0000") && row[17].equals("100.0000")
                    && Long.parseLong(row[18]) > 0 && Long.parseLong(row[20]) >= Long.parseLong(row[19])
                    && Long.parseLong(row[21]) >= -1 && Long.parseLong(row[22]) >= -1
                    && row[23].equals("0"), rows.get(n));
        }
        String row = TickMetrics.row(1, 2, 2, 3000000000L, 2500000000L,
                new long[]{1000000001L, 50000000L}, 0, 0, 0, 2);
        need(row.contains(",0.6667,") && row.contains(",2500.0000,1,1,1,0,0.0000,0.0000,"), row);
        System.out.println("PASS: TPS intervals, combined quantiles, strict slow counts, heap, GC and graceful drain");
    }

    private static void blocked(Path dir) throws Exception {
        CountDownLatch started = new CountDownLatch(1), go = new CountDownLatch(1);
        ArrayList<String> records = new ArrayList<>();
        TickMetrics metrics = new TickMetrics(100, new TickMetrics.History(dir, 4096, 3) {
            @Override void append(String row) throws IOException {
                if (started.getCount() != 0) {
                    started.countDown();
                    try {
                        if (!go.await(10, TimeUnit.SECONDS)) throw new AssertionError("blocked publisher");
                    } catch (InterruptedException ex) { throw new IOException(ex); }
                    throw new IOException("test writer failure");
                }
                records.add(row);
            }
        });
        try {
            sample(metrics, 0);
            need(started.await(5, TimeUnit.SECONDS), "worker");
            for (int i = 1; i <= 11; i++) sample(metrics, i);
            need(metrics.dropped() == 7, "queue must be bounded");
        } finally {
            go.countDown();
            metrics.close();
        }
        need(metrics.await(10000) && records.size() == 4 && metrics.dropped() == 8
                && records.get(3).endsWith(",8\n"), "worker failure or repeat drop");
        System.out.println("PASS: stalled disk never executes on publisher, bounded backlog and failure recovery");
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.GERMANY);
        Path dir = Files.createTempDirectory("metrics").toRealPath();
        try {
            rolling(dir.resolve("rolling"));
            values(dir.resolve("values"));
            blocked(dir);
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new))
                    Files.delete(file);
            }
        }
    }
}
