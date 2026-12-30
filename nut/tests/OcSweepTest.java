package li.cil.oc.common;

import net.minecraftforge.cauldron.configuration.WorldSaveBatch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A blocked OC queue makes the identity, order and ownership checks deterministic. */
public final class OcSweepTest {
    private static final boolean ON = Boolean.getBoolean("gtnut.ocSweep");
    private static final Object SERVER = new Object();

    private static Future<?> sweep(ScheduledExecutorService queue, Runnable action) {
        return WorldSaveBatch.submitOcSweep(queue, new SaveHandler$$anonfun$onWorldSave$1$$anon$2(action));
    }

    private static void check(boolean ok, Object message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void await(CountDownLatch gate) {
        try {
            check(gate.await(10, TimeUnit.SECONDS), "test timed out");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void finish(ScheduledExecutorService queue) throws Exception {
        queue.shutdown();
        check(queue.awaitTermination(10, TimeUnit.SECONDS), "worker leak");
    }

    private static void order(boolean complete) throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        ScheduledThreadPoolExecutor q = new ScheduledThreadPoolExecutor(1);
        List<Integer> ran = new ArrayList<>();
        List<Future<?>> futures = new ArrayList<>();
        try {
            q.submit(() -> await(gate));
            try (WorldSaveBatch pass = new WorldSaveBatch(true, SERVER)) {
                for (int i = 1; i <= 15; i++) {
                    final int id = i;
                    pass.expectTickets(new Object());
                    futures.add(q.submit(() -> ran.add(id)));
                    futures.add(sweep(q, () -> ran.add(-id)));
                    pass.expectTickets(null);
                }
                if (complete) pass.complete();
            }
            String snapshot = io.github.crucible.nut.NutDiagnostics.nutSnapshotV1();
            check(snapshot.contains("\"ocSweepRequests\":15") == ON, snapshot);
            check(snapshot.contains("\"ocSweepFolded\":13") == ON, snapshot);
            gate.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
                check(f.isDone() && !f.isCancelled(), "future cancelled");
            }
            List<Integer> expected = new ArrayList<>();
            for (int i = 1; i <= 15; i++) {
                expected.add(i);
                if (!ON || i == 1 || i == 15) expected.add(-i);
            }
            check(ran.equals(expected), ran);
        } finally {
            gate.countDown();
            finish(q);
        }
    }

    private static void boundaries() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        ScheduledThreadPoolExecutor a = new ScheduledThreadPoolExecutor(1);
        ScheduledThreadPoolExecutor b = new ScheduledThreadPoolExecutor(1);
        ScheduledThreadPoolExecutor multi = new ScheduledThreadPoolExecutor(2);
        ScheduledThreadPoolExecutor custom = new ScheduledThreadPoolExecutor(1) {};
        ScheduledThreadPoolExecutor policy = new ScheduledThreadPoolExecutor(1, new ThreadPoolExecutor.CallerRunsPolicy());
        List<ScheduledThreadPoolExecutor> queues = Arrays.asList(a, b, multi, custom, policy);
        try {
            for (ScheduledThreadPoolExecutor q : queues)
                for (int i = 0; i < q.getCorePoolSize(); ++i) q.submit(() -> await(gate));
            for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
            try (WorldSaveBatch noOwner = new WorldSaveBatch(true)) {
                noOwner.expectTickets(new Object());
                for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
            }
            try (WorldSaveBatch verbose = new WorldSaveBatch(false, SERVER)) {
                verbose.expectTickets(new Object());
                for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
            }
            try (WorldSaveBatch outer = new WorldSaveBatch(true, SERVER)) {
                for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
                outer.expectTickets(new Object());
                try (WorldSaveBatch nested = new WorldSaveBatch(true, SERVER)) {
                    nested.expectTickets(new Object());
                    for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
                }
                for (int i = 0; i < 6; i++) {
                    sweep(multi, count::incrementAndGet);
                    sweep(custom, count::incrementAndGet);
                    sweep(policy, count::incrementAndGet);
                    WorldSaveBatch.submitOcSweep(a, count::incrementAndGet);
                    sweep(a, count::incrementAndGet);
                    sweep(a, count::incrementAndGet);
                    sweep(b, count::incrementAndGet);
                    sweep(b, count::incrementAndGet);
                }
                CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
                }).get(10, TimeUnit.SECONDS);
                outer.complete();
                for (int i = 0; i < 6; i++) sweep(a, count::incrementAndGet);
            }
        } finally {
            gate.countDown();
            for (ScheduledThreadPoolExecutor q : queues) finish(q);
        }
        check(count.get() == 6 * 15, count.get());
    }

    private static void failures() throws Exception {
        ScheduledThreadPoolExecutor q = new ScheduledThreadPoolExecutor(1);
        List<Integer> ran = new ArrayList<>();
        CountDownLatch entered = new CountDownLatch(1), gate = new CountDownLatch(1);
        try (WorldSaveBatch pass = new WorldSaveBatch(true, SERVER)) {
            pass.expectTickets(new Object());
            sweep(q, () -> ran.add(1));
            Future<?> active = sweep(q, () -> {
                entered.countDown();
                await(gate);
                ran.add(2);
                throw new IllegalStateException("worker");
            });
            await(entered);
            Future<?> pending = sweep(q, () -> ran.add(3));
            q.shutdown();
            try {
                sweep(q, () -> ran.add(4));
                throw new AssertionError("rejection swallowed");
            } catch (RejectedExecutionException expected) {}
            gate.countDown();
            try {
                active.get(10, TimeUnit.SECONDS);
                throw new AssertionError("worker exception swallowed");
            } catch (ExecutionException expected) {
                check(expected.getCause() instanceof IllegalStateException, expected);
            }
            pending.get(10, TimeUnit.SECONDS);
            check(ran.equals(Arrays.asList(1, 2, 3)), ran);
        } finally {
            gate.countDown();
            finish(q);
        }
    }

    public static void main(String[] args) throws Exception {
        order(true);
        order(false);
        boundaries();
        failures();
        System.out.println("PASS OC sweep ordering, fallback, rejected and active tasks enabled=" + ON);
    }
}

final class SaveHandler$$anonfun$onWorldSave$1$$anon$2 implements Runnable {
    private final Runnable action;
    SaveHandler$$anonfun$onWorldSave$1$$anon$2(Runnable action) { this.action = action; }
    @Override public void run() { action.run(); }
}
