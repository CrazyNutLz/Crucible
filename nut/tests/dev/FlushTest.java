import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.chunk.storage.AnvilSaveHandler;
import net.minecraft.world.chunk.storage.RegionFileCache;
import net.minecraft.world.storage.ThreadedFileIOBase;

/** Separate JVM with a private temporary working directory. */
public final class FlushTest {
    public static void main(String[] args) {
        try {
            AnvilSaveHandler handler = new AnvilSaveHandler(new File("."), "isolated-world", false);
            RegionFileCache.createOrLoadRegionFile(handler.getWorldDirectory(), 0, 0);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch ended = new CountDownLatch(1);
            ThreadedFileIOBase.threadedIOInstance.queueIO(() -> {
                entered.countDown();
                FileQueueTest.await(release);
                return false;
            });
            FileQueueTest.await(entered);
            AtomicReference<Throwable> failed = new AtomicReference<>();
            Thread closer = new Thread(() -> {
                try {
                    Thread.currentThread().interrupt();
                    handler.flush();
                    if (!Thread.interrupted()) throw new AssertionError("lost interrupt");
                } catch (Throwable t) {
                    failed.set(t);
                } finally {
                    ended.countDown();
                }
            });
            closer.start();
            for (int i = 0; i < 4; i++) {
                if (ended.await(50, TimeUnit.MILLISECONDS) || RegionFileCache.REGIONS_BY_FILE.isEmpty())
                    throw new AssertionError("premature region close", failed.get());
                closer.interrupt();
            }
            release.countDown();
            FileQueueTest.await(ended);
            if (failed.get() != null || !RegionFileCache.REGIONS_BY_FILE.isEmpty())
                throw new AssertionError("flush did not close cleanly", failed.get());
            System.out.println("PASS: interrupted Anvil flush drains writer before closing, restores interrupt");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
