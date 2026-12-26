package io.github.crucible.nut;

import net.minecraft.nbt.NBTTagCompound;

/** Reject incomplete, ambiguous and differently typed metadata, even when explicitly enabled. */
public final class ChargeReadTest {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static NBTTagCompound valid() {
        NBTTagCompound v = new NBTTagCompound();
        v.setByte("Fuse", (byte) 80);
        v.setInteger("chargeID", 0);
        return v;
    }

    public static void main(String[] args) {
        check(!ChargeRead.eligible(null) && !ChargeRead.eligible(new NBTTagCompound()));
        NBTTagCompound v = valid();
        check(ChargeRead.eligible(v));
        check(ChargeRead.input(ChargeReadTest.class, v) == v && !v.hasKey("charge"));
        v.setString("charge", "already set");
        check(!ChargeRead.eligible(v));
        v = valid();
        v.removeTag("chargeID");
        check(!ChargeRead.eligible(v));
        v.setByte("chargeID", (byte) 1);
        check(!ChargeRead.eligible(v));
        v.setInteger("chargeID", -1);
        check(!ChargeRead.eligible(v));
        v = valid();
        v.setInteger("Fuse", 1);
        check(!ChargeRead.eligible(v));
        for (int tick = -128; tick <= 127; tick++) {
            v.setByte("Fuse", (byte) tick);
            check(ChargeRead.eligible(v) == (tick > 0 && tick <= 80));
        }
        NBTTagCompound custom = new NBTTagCompound() {};
        custom.setInteger("chargeID", 1);
        custom.setByte("Fuse", (byte) 10);
        check(!ChargeRead.eligible(custom));
        System.out.println("PASS: charge input guards, foreign class, missing keys, numeric types and fuse bounds");
    }
}
