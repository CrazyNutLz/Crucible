package io.github.crucible.nut;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** One silent save pass. Only compare an empty, freshly built Forge ticket list. */
public final class EmptyTicketFiles {
    private int checks, hits, occupied;

    public boolean unchanged(File file, NBTTagCompound data, NBTTagList list) {
        if (list.tagCount() != 0) {
            ++occupied;
            return false;
        }
        if (data.getClass() != NBTTagCompound.class || list.getClass() != NBTTagList.class
                || data.getTag("TicketList") != list || data.func_150296_c().size() != 1
                || !"forcedchunks.dat".equals(file.getName())) return false;
        ++checks;
        // Never trust a timestamp, a previous result, file length or hash alone.
        // Leave the original Forge writer in charge of all changes and errors.
        try {
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            ByteArrayOutputStream buf = new ByteArrayOutputStream(32);
            try (DataOutputStream out = new DataOutputStream(buf)) {
                CompressedStreamTools.write(data, out);
            }
            byte[] expected = buf.toByteArray();
            byte[] actual = new byte[expected.length + 1];
            try (FileInputStream in = new FileInputStream(file)) {
                if (in.read(actual) != expected.length || in.read() != -1) return false;
                for (int i = 0; i < expected.length; ++i) if (expected[i] != actual[i]) return false;
            }
        } catch (IOException | SecurityException cannotVerify) {
            return false;
        }
        ++hits;
        return true;
    }

    public String stats() {
        return " emptyTicketChecks=" + checks + " emptyTicketHits=" + hits + " occupiedTicketWrites=" + occupied;
    }
}
