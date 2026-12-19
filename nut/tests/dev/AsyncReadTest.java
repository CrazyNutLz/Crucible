import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraftforge.common.util.AsynchronousExecutor;

/** Drive the actual Forge executor, including the finished-but-not-published window. */
public final class AsyncReadTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        Object first = new Object(), second = new Object(), dropped = new Object();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch next = new CountDownLatch(1);
        CountDownLatch releaseNext = new CountDownLatch(1);
        AtomicInteger publications = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        Thread owner = Thread.currentThread();
        AsynchronousExecutor<Object, Object, Runnable, RuntimeException> executor = new AsynchronousExecutor<>(
                new AsynchronousExecutor.CallBackProvider<Object, Object, Runnable, RuntimeException>() {
                    public Thread newThread(Runnable task) {
                        Thread worker = new Thread(task, "Nut-Test-Read");
                        worker.setDaemon(true);
                        return worker;
                    }
                    public Object callStage1(Object key) {
                        require(Thread.currentThread() != owner);
                        if (key == first) {
                            started.countDown();
                            FileQueueTest.await(release);
                        } else {
                            require(key == second);
                            next.countDown();
                            FileQueueTest.await(releaseNext);
                        }
                        return key;
                    }
                    public void callStage2(Object key, Object value) {
                        require(Thread.currentThread() == owner && key == first && key == value);
                        publications.incrementAndGet();
                    }
                    public void callStage3(Object key, Object value, Runnable callback) {
                        require(Thread.currentThread() == owner && key == value);
                        callback.run();
                    }
                }, 1);
        Runnable task = callbacks::incrementAndGet;
        executor.add(first, task);
        FileQueueTest.await(started);
        require(executor.nutHasTask(p -> p == first) && !executor.nutHasTask(p -> p == second));
        executor.add(dropped, task);
        require(executor.drop(dropped, task) && !executor.nutHasTask(p -> p == dropped));
        executor.add(second, task);
        release.countDown();
        FileQueueTest.await(next);
        require(executor.nutHasTask(p -> p == first) && publications.get() == 0);
        executor.finishActive();
        require(!executor.nutHasTask(p -> p == first) && publications.get() == 1 && callbacks.get() == 1);
        require(!executor.drop(second, task) && executor.nutHasTask(p -> p == second));
        releaseNext.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (executor.nutHasTask(p -> p == second)) {
            require(System.nanoTime() < deadline);
            executor.finishActive();
            Thread.sleep(1L);
        }
        require(publications.get() == 1 && callbacks.get() == 1);
        System.out.println("PASS: Forge queued, reading, awaiting main callback, dropped and finished reads");
    }
}
