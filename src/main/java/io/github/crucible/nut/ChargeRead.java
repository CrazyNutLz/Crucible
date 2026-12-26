package io.github.crucible.nut;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.nbt.NBTTagCompound;
import org.apache.logging.log4j.LogManager;

/**
 * EnderZoo 1.3.6 stores an integer chargeID but tests for "charge" before
 * reading it. Its default constructor leaves the integer watcher uninitialized.
 * Never choose a fallback type or mutate the compound supplied by the caller.
 */
public final class ChargeRead {
    public static final boolean ENABLED = Boolean.getBoolean("nut.enderZooChargeRead");
    private static final String PACKAGE = "crazypants.enderzoo.charge.";
    private static final String TYPE = PACKAGE + "EntityPrimedCharge";
    private static final String SHA256 = "d651943b266a2ea97e78488cb7e0e0d9f2a5ca7174b32d4b7dfd284ecbb0b2ff";
    private static final AtomicBoolean REJECTED = new AtomicBoolean();
    private static final AtomicBoolean APPLIED = new AtomicBoolean();

    private ChargeRead() {}

    // Pin the original reader/writer. A new mod version must be reviewed
    // before the shim can apply. Do not retain any charge, world or registry.
    private static final ClassValue<Boolean> KNOWN = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try (InputStream in = type.getResourceAsStream("EntityPrimedCharge.class")) {
                if (in == null) return false;
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] data = new byte[8192];
                for (int n; (n = in.read(data)) != -1;) digest.update(data, 0, n);
                return SHA256.equals(new BigInteger(1, digest.digest()).toString(16));
            } catch (IOException | NoSuchAlgorithmException | SecurityException error) {
                return false;
            }
        }
    };

    private static boolean registered(Class<?> type, int id) {
        try {
            Class<?> registry = Class.forName(PACKAGE + "ChargeRegister", false, type.getClassLoader());
            Object instance = registry.getField("instance").get(null);
            if (instance == null) return false;
            Method lookup = registry.getMethod("getCharge", int.class);
            Object charge = lookup.invoke(instance, id);
            if (charge == null) return false;
            String name = charge.getClass().getName();
            if (!(name.equals(PACKAGE + "BlockConcussionCharge") || name.equals(PACKAGE + "BlockConfusingCharge")
                    || name.equals(PACKAGE + "BlockEnderCharge"))) return false;
            // Resolving methods on a block implementation can load client-only
            // particle or renderer classes. Use the same interface as the entity.
            Class<?> api = lookup.getReturnType();
            return api.getName().equals(PACKAGE + "ICharge")
                    && Integer.valueOf(id).equals(api.getMethod("getID").invoke(charge));
        } catch (ReflectiveOperationException | SecurityException | LinkageError error) {
            return false;
        }
    }

    static boolean eligible(NBTTagCompound data) {
        return data != null && data.getClass() == NBTTagCompound.class && !data.hasKey("charge")
                && data.hasKey("chargeID", 3) && data.getInteger("chargeID") >= 0
                && data.hasKey("Fuse", 1) && data.getByte("Fuse") > 0 && data.getByte("Fuse") <= 80;
    }

    public static NBTTagCompound input(Class<?> type, NBTTagCompound data) {
        if (!ENABLED || !TYPE.equals(type.getName()) || !eligible(data)) return data;
        int id = data.getInteger("chargeID");
        boolean known = KNOWN.get(type);
        if (!known || !registered(type, id)) {
            if (REJECTED.compareAndSet(false, true))
                LogManager.getLogger("NutCharge").warn("[NutCharge] Unverified "
                        + (known ? "charge registration" : "reader class") + ", using original input");
            return data;
        }
        NBTTagCompound copy = (NBTTagCompound) data.copy();
        copy.setInteger("charge", id);
        if (APPLIED.compareAndSet(false, true))
            LogManager.getLogger("NutCharge").info("[NutCharge] Restored registered EnderZoo charge metadata on read");
        return copy;
    }
}
