import java.lang.reflect.Proxy;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntityChest;
import org.bukkit.craftbukkit.v1_7_R4.block.HopperOwners;
import org.bukkit.inventory.InventoryHolder;

/** Non-vanilla holders and inventories must not be dereferenced by the guard. */
public final class HopperOwnersTest {
    private static final class ModChest extends TileEntityChest {
        @Override public InventoryHolder getOwner() {
            throw new AssertionError("owner lookup repeated inside guard");
        }
    }

    private static void fallback(IInventory inventory, InventoryHolder owner) {
        if (HopperOwners.useFirst(inventory, owner)) throw new AssertionError("accepted a custom inventory");
    }

    public static void main(String[] args) {
        InventoryHolder owner = () -> { throw new AssertionError("unexpected inventory accessor"); };
        IInventory proxy = (IInventory) Proxy.newProxyInstance(HopperOwnersTest.class.getClassLoader(),
                new Class<?>[]{IInventory.class}, (p, method, values) -> { throw new AssertionError(method.getName()); });
        fallback(proxy, owner);
        fallback(new ModChest(), owner);
        fallback(new TileEntityChest(), owner);
        if (!"chestOwners=0".equals(HopperOwners.stats())) throw new AssertionError("false positive");
        System.out.println("PASS: unknown holders, inventory proxy and chest subclasses use normal lookup");
    }
}
