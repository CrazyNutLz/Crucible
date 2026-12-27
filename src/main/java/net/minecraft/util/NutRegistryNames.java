package net.minecraft.util;

import com.google.common.collect.HashBiMap;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;

/**
 * An optional read-only shortcut for the exact Guava 17 implementation in this pack.
 * No access to JDK internals, to the world or to any registry mutator.
 *
 * BiEntry keys and values are final. A table resize replaces the array. Otherwise
 * insertions are at the head, and an update is a deletion plus a new entry.
 * At equal size, losing any original row implies at least one surviving new
 * row, which implies a new bucket head. Compare ALL head references, including
 * empty buckets. Check modCount separately (it is never the sole witness).
 * A change falls back to the original serializer's check. A different class
 * file or unavailable access at capture uses public entry iteration instead.
 * This deliberately does not implement a generic
 * change detector for arbitrary maps.
 */
final class NutRegistryNames {
    private static final class Fields {
        final Field table, version;
        Fields() throws ReflectiveOperationException {
            table = HashBiMap.class.getDeclaredField("hashTableVToK");
            version = HashBiMap.class.getDeclaredField("modCount");
            table.setAccessible(true);
            version.setAccessible(true);
        }
    }

    private static boolean known(String name, String expected) throws IOException, GeneralSecurityException {
        try (InputStream in = HashBiMap.class.getResourceAsStream(name + ".class")) {
            if (in == null) return false;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[4096];
            for (int n; (n = in.read(block)) != -1;) digest.update(block, 0, n);
            byte[] hash = digest.digest();
            if (hash.length * 2 != expected.length()) return false;
            for (int i = 0; i < hash.length; ++i) {
                if ((hash[i] & 255) != Integer.parseInt(expected.substring(i * 2, i * 2 + 2), 16)) return false;
            }
            return true;
        }
    }

    private static Fields discover() {
        try {
            // In particular seekByValue uses equal(query, stored), never
            // stored.equals(query). This matters for mixed registries.
            // The 1.7.10 server library also embeds Objects. Only these
            // two class files have been checked for the same equal() code.
            String equal = "/com/google/common/base/Objects";
            if ((!known(equal, "0f02e911c3b88610e32eb22bcf7dbe7318a45f9475cef66ae8bcb928c3e0b6ff")
                    && !known(equal, "e620957ee3715a6091f51aee5ed8655f1747048ddce158e18de221337b81625c"))
                    || !known("Hashing", "2fd4da1311d06c5f85f2bcd9fa228a09906f7460b71d8dfa24619a060d4124f0")
                    || !known("HashBiMap", "bbd9d681b211becc59d95d77cb15b89fcc8a46b32fb02e4a7878b1c2f3c8429f")
                    || !known("HashBiMap$BiEntry", "a7ba2b637eda6fb24db232bc4a85bfb56b2891d038bd1ee58132ec99c3806267")
                    || !known("ImmutableEntry", "8463d2e2a0fba3ae7c8c58c2baf1b2e08ae56fb39a6993531fb1cec651fafe97")
                    || !known("HashBiMap$Inverse", "435ffb9b25eb115c3404d313eea79736d0ca6970ba804a5cf296ff794ea28318"))
                return null;
            return new Fields();
        } catch (GeneralSecurityException | IOException | ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    private static final Fields FIELDS = discover();
    private final Object[] table;
    private final Object[] heads;
    private final int version;
    private final int size;

    private NutRegistryNames(HashBiMap<?, ?> map, Object[] table) throws IllegalAccessException {
        this.table = table;
        heads = table.clone();
        version = FIELDS.version.getInt(map);
        size = map.size();
    }

    static NutRegistryNames capture(HashBiMap<?, ?> map) {
        if (FIELDS == null || map.getClass() != HashBiMap.class) return null;
        try {
            Object[] table = (Object[]) FIELDS.table.get(map);
            return table == null || table.length > 131072 ? null : new NutRegistryNames(map, table);
        } catch (IllegalAccessException | RuntimeException unavailable) {
            return null;
        }
    }

    boolean unchanged(HashBiMap<?, ?> map) {
        try {
            if (map.size() != size || table != FIELDS.table.get(map) || version != FIELDS.version.getInt(map))
                return false;
            for (int i = 0; i < heads.length; ++i) if (heads[i] != table[i]) return false;
            return FIELDS.version.getInt(map) == version;
        } catch (IllegalAccessException | RuntimeException unavailable) {
            return false;
        }
    }
}
