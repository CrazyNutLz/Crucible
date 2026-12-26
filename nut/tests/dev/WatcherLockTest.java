import gnu.trove.map.TIntObjectMap;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.entity.DataWatcher;
import net.minecraft.util.ReportedException;

/** Exercise the merged watcher with a failure at each collection boundary. No server is running. */
public final class WatcherLockTest {
    private static final RuntimeException FAULT = new IllegalArgumentException("synthetic watcher failure");

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static Field access(String name) throws Exception {
        Field f = DataWatcher.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void expect(DataWatcher w, String site, String method, boolean write,
                               boolean before, Runnable action) throws Exception {
        Field values = access("dataValues");
        Object original = values.get(w);
        ReentrantReadWriteLock latch = (ReentrantReadWriteLock) access("lock").get(w);
        boolean[] invoked = new boolean[1];
        Object fault = Proxy.newProxyInstance(WatcherLockTest.class.getClassLoader(), new Class[]{TIntObjectMap.class},
                (proxy, call, args) -> {
                    if (method.equals(call.getName())) {
                        check((write ? latch.getWriteHoldCount() : latch.getReadHoldCount()) == 1,
                                "collection operation outside expected lock " + site);
                        invoked[0] = true;
                        if ("get".equals(method)) {
                            // Do not initialize a fake Minecraft client or an FML loader here.
                            // Even a secondary error inside the crash reporter must leave the lock usable.
                            throw new ReportedException(null) {
                                @Override public net.minecraft.crash.CrashReport getCrashReport() {
                                    check(latch.getReadHoldCount() == (before ? 1 : 0), "crash report lock");
                                    throw FAULT;
                                }
                            };
                        }
                        throw FAULT;
                    }
                    try {
                        return call.invoke(original, args);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
        values.set(w, fault);
        try {
            action.run();
            throw new AssertionError("fault hidden " + site);
        } catch (RuntimeException error) {
            check(error == FAULT, "unexpected exception " + site);
        } finally {
            values.set(w, original);
        }
        check(invoked[0], "missing call " + site);
        if (before) {
            check((write ? latch.getWriteHoldCount() : latch.getReadHoldCount()) == 1, "baseline changed " + site);
            if (write) latch.writeLock().unlock(); else latch.readLock().unlock();
        }
        check(latch.getReadLockCount() == 0 && !latch.isWriteLocked(), "leaked watcher lock " + site);
        boolean[] progress = new boolean[1];
        Thread writer = new Thread(() -> {
            try {
                if (latch.writeLock().tryLock(1, TimeUnit.SECONDS)) {
                    try { progress[0] = true; } finally { latch.writeLock().unlock(); }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, "watcher-check");
        writer.setDaemon(true);
        writer.start();
        writer.join(2000);
        check(!writer.isAlive() && progress[0], "writer stalled " + site);
    }

    public static void main(String[] args) throws Exception {
        boolean before = args.length == 1 && args[0].equals("before");
        DataWatcher w = new DataWatcher(null);
        expect(w, "typed", "put", true, before, () -> w.addObject(2, 333));
        expect(w, "reserved", "put", true, before, () -> w.addObjectByDataType(3, 5));
        check(w.getIsBlank() && w.getAllWatched().isEmpty(), "failed insertion changed watcher");
        w.addObject(2, 333);
        w.addObjectByDataType(3, 5);
        w.setObjectWatched(2);
        expect(w, "read", "get", false, before, () -> w.getWatchableObjectInt(2));
        expect(w, "copy", "valueCollection", false, before, w::getAllWatched);
        expect(w, "dirty", "valueCollection", false, before, w::getChanged);
        check(w.hasChanges() && w.getWatchableObjectInt(2) == 333, "dirty flag or value changed");
        List all = w.getAllWatched();
        List changed = w.getChanged();
        check(all.size() == 2 && all.equals(changed) && !w.hasChanges() && w.getChanged() == null,
                "change order or flag changed");
        ReentrantReadWriteLock latch = (ReentrantReadWriteLock) access("lock").get(w);
        latch.readLock().lock();
        try {
            check(w.getWatchableObjectInt(2) == 333 && w.getAllWatched().equals(all), "nested lookup");
            check(latch.getReadHoldCount() == 1, "released caller lock");
        } finally {
            latch.readLock().unlock();
        }
        System.out.println("PASS: five watcher faults, original errors, writer progress, flags and nested locks " +
                (before ? "baseline leaked five" : "balanced"));
    }
}
