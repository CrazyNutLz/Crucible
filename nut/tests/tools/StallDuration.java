package io.github.crucible.nut;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/** Exercise wall-clock thresholds on an isolated JVM. No game or connection is started. */
public final class StallDuration {
    private static final class Callback {}
    private static final class Message {}

    private static void blockedCallback() throws InterruptedException {
        Thread.sleep(26_000);
    }

    public static void main(String[] args) throws Exception {
        Path history = Paths.get("logs", "CrucibleNut");
        if (!Files.isRegularFile(Paths.get(".nut-duration-lab")) || Files.exists(history)
                || Files.exists(Paths.get("server.properties")) || !StallWatch.ENABLED
                || Integer.getInteger("nut.hotSampleSeconds", 0) != 10)
            throw new IllegalStateException("fresh synthetic observer lab only");

        // Mirror the server logger. History refuses a missing or redirected parent.
        Files.createDirectory(history.getParent());
        Path periodic = history.resolve("samples-0.csv");
        long start = System.nanoTime();
        int tick = 0;
        StallWatch watch;
        try {
            do {
                if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(35))
                    throw new AssertionError("periodic observation missing");
                watch = StallWatch.begin(++tick);
                try {
                    StallWatch.mark(StallWatch.SERVER_END);
                    Thread.sleep(75);
                } finally {
                    watch.finish();
                }
            } while (!Files.exists(periodic) || Files.size(periodic) <= HotSamples.HEADER.length());
            watch = StallWatch.begin(5000);
            try {
                StallWatch.mark(StallWatch.ENTRY);
                StallWatch.mark(StallWatch.CHANNEL);
                StallWatch.mark(StallWatch.PACKET, new Callback(), new Message());
                blockedCallback();
                StallWatch.mark(StallWatch.QUEUE);
            } finally {
                watch.finish();
            }
        } finally {
            StallWatch.stop();
        }
        Field field = StallWatch.class.getDeclaredField("worker");
        field.setAccessible(true);
        Thread observer = (Thread) field.get(watch);
        observer.join(5000);
        if (observer.isAlive() || watch.poll() != null || watch.dropped() != 0)
            throw new AssertionError("observer did not drain cleanly");
        System.out.println("PASS duration ordinaryTicks=" + tick);
    }
}
