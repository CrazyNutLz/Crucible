import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.entity.DataWatcher;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.PacketBuffer;
import org.bukkit.Material;
import org.bukkit.craftbukkit.v1_7_R4.inventory.CraftInventory;

/** Executes real dev classes. No server, player, socket or world. */
public final class WatcherInventoryTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static ReentrantReadWriteLock lockOf(DataWatcher watcher) throws Exception {
        Field field = DataWatcher.class.getDeclaredField("lock");
        field.setAccessible(true);
        return (ReentrantReadWriteLock) field.get(watcher);
    }

    private static void unlocked(DataWatcher watcher) throws Exception {
        ReentrantReadWriteLock lock = lockOf(watcher);
        check(lock.getReadLockCount() == 0, "read lock leaked");
        check(lock.writeLock().tryLock(500, TimeUnit.MILLISECONDS), "writer blocked");
        lock.writeLock().unlock();
    }

    private static byte[] encode(DataWatcher watcher) throws Exception {
        ByteBuf buf = Unpooled.buffer();
        try {
            watcher.func_151509_a(new PacketBuffer(buf));
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally {
            buf.release();
        }
    }

    private static void packets(boolean baseline) throws Exception {
        DataWatcher valid = new DataWatcher(null);
        valid.addObject(11, Integer.valueOf(0x12345678));
        byte[] golden = {75, 18, 52, 86, 120, 127};
        check(Arrays.equals(encode(valid), golden), "integer encoding");
        unlocked(valid);
        DataWatcher nullable = new DataWatcher(null);
        nullable.addObjectByDataType(8, 5);
        check(Arrays.equals(encode(nullable), new byte[]{(byte) 168, -1, -1, 127}), "null stack is legal");
        unlocked(nullable);

        DataWatcher invalid = new DataWatcher(null);
        invalid.addObjectByDataType(17, 2);
        try {
            encode(invalid);
            throw new AssertionError("missing integer was silently accepted");
        } catch (NullPointerException expected) {
            if (baseline) {
                check(lockOf(invalid).getReadHoldCount() == 1, "baseline no longer leaks");
                lockOf(invalid).readLock().unlock(); // synthetic negative control only
            }
        }
        unlocked(invalid);
        invalid.addObject(18, Byte.valueOf((byte) 1));
        check(invalid.getWatchableObjectByte(18) == 1, "writer cannot make progress");

        if (!baseline) {
            ByteBuf full = Unpooled.buffer(1, 1);
            try {
                valid.func_151509_a(new PacketBuffer(full));
                throw new AssertionError("write should overflow");
            } catch (IndexOutOfBoundsException expected) {
                unlocked(valid);
            } finally {
                full.release();
            }
            check(Arrays.equals(encode(valid), golden), "recovery after buffer error");
        }
    }

    private static void inventory(boolean baseline) {
        InventoryBasic basic = new InventoryBasic("synthetic", false, 9);
        CraftInventory inventory = new CraftInventory(basic);
        if (baseline) {
            try {
                inventory.contains(Material.STONE);
                throw new AssertionError("baseline no longer fails");
            } catch (NullPointerException expected) {
                check(basic.getContents() == null, "different null");
            }
            return;
        }
        check(!inventory.contains(Material.STONE), "unexpected item");
        check(inventory.getContents().length == 9, "wrong slot count");
        ItemStack[] live = basic.getContents();
        ItemStack stack = new ItemStack((Item) null, 3, 0);
        basic.setInventorySlotContents(8, stack);
        check(live == basic.getContents() && live[8] == stack, "detached array");
        check(inventory.getContents()[8].getAmount() == 3, "missing stack");
        check(basic.getStackInSlotOnClosing(8) == stack && live[8] == null, "wrong close behavior");
        check(!inventory.contains(Material.STONE), "unexpected item after closing");
        check(new CraftInventory(new InventoryBasic("zero", false, 0)).getContents().length == 0, "empty slots");
    }

    public static void main(String[] args) throws Exception {
        boolean baseline = args.length == 1 && args[0].equals("negative-control");
        packets(baseline);
        inventory(baseline);
        System.out.println(baseline ? "PASS: baseline reproduced null contents and leaked read lock"
                : "PASS: Bukkit contains, live slots, exact packets, propagated failures and subsequent writer");
    }
}
