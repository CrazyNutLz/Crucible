import net.minecraft.world.storage.IThreadedFileIO;
import net.minecraft.world.storage.ThreadedFileIOBase;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Separate JVM. The Minecraft writer normally lives until process shutdown. */
public final class FileQueueTest {
    private static final ThreadedFileIOBase IO = ThreadedFileIOBase.threadedIOInstance;

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("latch timeout");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static void retirementRace() throws Exception {
        CountDownLatch observedEmpty = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        IThreadedFileIO task = () -> {
            if (calls.incrementAndGet() == 1) {
                observedEmpty.countDown();
                await(release);
            }
            return false;
        };
        IO.queueIO(task);
        await(observedEmpty);
        if (!IO.nutHasPendingWrites()) throw new AssertionError("active task not counted");
        // The writer is still in the call that decided it had no further work.
        // queueIO must not wait for the callback, retire the task, or lose this notification.
        IO.queueIO(task);
        release.countDown();
        IO.waitForFinish();
        if (calls.get() != 2) throw new AssertionError("resubmission lost");
        if (IO.nutHasPendingWrites()) throw new AssertionError("idle queue reported busy");
    }

    static void stress() throws Exception {
        AtomicInteger drained = new AtomicInteger();
        final class Task implements IThreadedFileIO {
            final AtomicInteger pending = new AtomicInteger();
            public boolean writeNextIO() {
                int n = pending.getAndSet(0);
                drained.addAndGet(n);
                Thread.yield();
                return n > 0;
            }
        }
        Task[] tasks = new Task[261];
        for (int i = 0; i < tasks.length; ++i) tasks[i] = new Task();
        Thread[] producers = new Thread[4];
        for (int i = 0; i < producers.length; ++i) {
            final int offset = i;
            producers[i] = new Thread(() -> {
                for (int k = 0; k < 15000; ++k) {
                    Task task = tasks[(k + offset) % tasks.length];
                    task.pending.incrementAndGet();
                    IO.queueIO(task);
                }
            });
            producers[i].start();
        }
        for (Thread producer : producers) producer.join();
        IO.waitForFinish();
        if (drained.get() != 60000) throw new AssertionError("lost data: " + drained);
        for (Task task : tasks) if (task.pending.get() != 0) throw new AssertionError("stranded");
    }

    static void failedWriter() throws Exception {
        RuntimeException fault = new RuntimeException("injected writer failure");
        CountDownLatch failed = new CountDownLatch(1);
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            if (error == fault) failed.countDown();
        });
        IO.queueIO(() -> { throw fault; });
        await(failed);
        try {
            IO.nutHasPendingWrites();
            throw new AssertionError("writer failure was masked by the busy check");
        } catch (IllegalStateException expected) {
            if (expected.getCause() != fault) throw expected;
        }
        try {
            IO.queueIO(() -> false);
            throw new AssertionError("accepted data after the writer failed");
        } catch (IllegalStateException expected) {
            if (expected.getCause() != fault) throw expected;
        }
        try {
            IO.waitForFinish();
            throw new AssertionError("flush incorrectly reported success");
        } catch (IllegalStateException expected) {
            if (expected.getCause() != fault) throw expected;
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            retirementRace();
            stress();
            failedWriter();
            System.out.println("PASS: resubmission, 60000 requests, failed writer, notify=" + System.getProperty("nut.notifyIO"));
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
