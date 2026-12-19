package io.github.crucible.nut;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class CoalescedGzipTest {
    private static File file() throws IOException {
        return Files.createTempFile(Paths.get("."), "nut-gather-", ".gz").toFile();
    }

    private static long value(String name) {
        return Long.parseLong(ParallelGzip.stats().split(name + "=")[1].split(" ")[0]);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError(ParallelGzip.stats());
    }

    private static void roundTrip(byte[] bytes) throws Exception {
        File output = file();
        ParallelGzip.writeFile(new FileOutputStream(output), stream -> stream.write(bytes));
        byte[] packed = Files.readAllBytes(output.toPath());
        GzipTest.verify(bytes, packed);
        check(Arrays.equals(packed, GzipTest.encode(bytes, false)));
    }

    private static void shared(byte[] bytes) throws Exception {
        ByteArrayOutputStream source = new ByteArrayOutputStream();
        source.write(bytes);
        ParallelGzip.Payload payload = new ParallelGzip.Payload(source);
        ParallelGzip.Encoder encoder = stream -> {
            stream.write(7);
            check(payload.writeTo(stream));
            stream.write(8);
        };
        // Mimic a custom wrapper that retains and mutates arrays handed to it.
        ParallelGzip.writeFile(new OutputStream() {
            @Override public void write(int i) { throw new AssertionError(); }
            @Override public void write(byte[] b, int off, int len) { Arrays.fill(b, (byte) 0); }
        }, encoder);
        long old = value("gzipGatherFilesTotal");
        File out = file();
        ParallelGzip.writeFile(new FileOutputStream(out), encoder);
        byte[] raw = new byte[bytes.length + 2];
        raw[0] = 7;
        System.arraycopy(bytes, 0, raw, 1, bytes.length);
        raw[raw.length - 1] = 8;
        GzipTest.verify(raw, Files.readAllBytes(out.toPath()));
        check(value("gzipGatherFilesTotal") == old + 1);
    }

    private static void failures(byte[] bytes) throws Exception {
        long count = value("gzipGatherFilesTotal");
        FileOutputStream closed = new FileOutputStream(file());
        closed.close();
        try {
            ParallelGzip.writeFile(closed, stream -> stream.write(bytes));
            throw new AssertionError("hidden write failure");
        } catch (IOException expected) {
            check(value("gzipGatherFilesTotal") == count);
        }
        File partial = file();
        IOException abort = new IOException("synthetic encoder failure");
        try {
            ParallelGzip.writeFile(new FileOutputStream(partial), stream -> {
                stream.write(bytes, 0, ParallelGzip.BLOCK + 10);
                stream.flush();
                throw abort;
            });
            throw new AssertionError("hidden encoder failure");
        } catch (IOException expected) {
            check(abort == expected && partial.length() == 0 && value("gzipGatherFilesTotal") == count);
        }
        roundTrip(bytes);
        check(value("gzipGatherFilesTotal") == count + 1);
    }

    private static void collision(byte[] bytes) throws Exception {
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        long old = value("gzipGatherFilesTotal");
        long busy = value("gzipGatherBusyTotal");
        File first = file();
        Thread thread = new Thread(() -> {
            try {
                ParallelGzip.writeFile(new FileOutputStream(first), out -> {
                    out.write(bytes);
                    out.flush();
                    acquired.countDown();
                    try {
                        check(release.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new IOException(e);
                    }
                });
            } catch (Throwable t) {
                error.set(t);
            }
        });
        thread.start();
        try {
            check(acquired.await(10, TimeUnit.SECONDS));
            roundTrip(bytes);
            check(value("gzipGatherFilesTotal") == old && value("gzipGatherBusyTotal") == busy + 1);
        } finally {
            release.countDown();
            thread.join(12000);
        }
        check(!thread.isAlive() && value("gzipGatherFilesTotal") == old + 1);
        if (error.get() != null) throw new AssertionError(error.get());
        GzipTest.verify(bytes, Files.readAllBytes(first.toPath()));
    }

    public static void main(String[] args) throws Exception {
        Random random = new Random(19841);
        for (int n : new int[]{0, 100, 131072, 131073, 226341, 262143, 262144, 262145, 900000}) {
            byte[] data = new byte[n];
            roundTrip(data);
            random.nextBytes(data);
            roundTrip(data);
        }
        byte[] bytes = new byte[220000];
        random.nextBytes(bytes);
        failures(bytes);
        collision(bytes);
        shared(bytes);
        shared(Arrays.copyOf(bytes, 480000));
        byte[] large = new byte[520000];
        random.nextBytes(large);
        shared(large);
        check(value("gzipAvoidedWritesTotal") > 0);
        System.out.println("PASS: file gather, raw stream equivalence, spill, shared bytes, concurrent lease and failures");
    }
}
