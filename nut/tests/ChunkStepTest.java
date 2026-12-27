import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;
import io.github.crucible.nut.ActiveChunkMap;

import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.NoSuchElementException;
import java.util.Random;

public final class ChunkStepTest {
    private static void require(boolean yes) {
        if (!yes) throw new AssertionError("chunk iterator mismatch");
    }

    private static void fails(Class<? extends RuntimeException> expected, Runnable call) {
        try {
            call.run();
            throw new AssertionError("missing " + expected);
        } catch (RuntimeException ex) {
            if (ex.getClass() != expected) throw ex;
        }
    }

    private static final class Other implements TLongShortIterator {
        String trace = "";
        boolean throwing;

        public boolean hasNext() { trace += "h"; return trace.length() == 1; }
        public void advance() { trace += "a"; if (throwing) throw new IllegalArgumentException(); }
        public long key() { throw new AssertionError(); }
        public short value() { throw new AssertionError(); }
        public short setValue(short v) { throw new AssertionError(); }
        public void remove() { throw new AssertionError(); }
    }

    private static void external() {
        Other ok = new Other();
        require(ActiveChunkMap.advanceIfPresent(ok));
        require(!ActiveChunkMap.advanceIfPresent(ok));
        require("hah".equals(ok.trace));
        Other fail = new Other();
        fail.throwing = true;
        fails(IllegalArgumentException.class, () -> ActiveChunkMap.advanceIfPresent(fail));
        require("ha".equals(fail.trace));
    }

    private static void reentry() {
        ActiveChunkMap m = new ActiveChunkMap(3250);
        m.setAutoCompactionFactor(0);
        m.put(1, (short) 1);
        TLongShortIterator it = m.iterator();
        require(it.hasNext());
        m.remove(1);
        m.put(44, (short) 8);
        require(ActiveChunkMap.advanceIfPresent(it) && it.key() == 44 && it.value() == 8);
        it.remove();
        require(!ActiveChunkMap.advanceIfPresent(it));
        fails(IllegalStateException.class, it::remove);
        fails(NoSuchElementException.class, it::advance);
        m.put(22, (short) 3);
        fails(ConcurrentModificationException.class, () -> ActiveChunkMap.advanceIfPresent(it));
        TLongShortIterator first = m.iterator();
        TLongShortIterator second = m.iterator();
        require(ActiveChunkMap.advanceIfPresent(first) && ActiveChunkMap.advanceIfPresent(second));
        require(first.key() == second.key());
        first.setValue((short) -2);
        require(second.value() == -2);
        second.remove();
        fails(ConcurrentModificationException.class, () -> ActiveChunkMap.advanceIfPresent(first));
    }

    public static void main(String[] args) {
        require(Boolean.getBoolean("nut.singleChunkStep") == Boolean.parseBoolean(args[0]));
        external();
        reentry();
        Random r = new Random(74624123L);
        TLongShortHashMap a = new TLongShortHashMap(3250, 0.7f, Long.MIN_VALUE, Short.MIN_VALUE);
        ActiveChunkMap b = new ActiveChunkMap(3250);
        a.setAutoCompactionFactor(0);
        b.setAutoCompactionFactor(0);
        int sparse = 0, bulk = 0;
        for (int i = 0; i < 512; i++) {
            a.clear();
            b.clear();
            int n = i % 16 < 7 ? r.nextInt(160) : 310 + r.nextInt(700);
            for (int j = 0; j < n; j++) {
                long k = j == 0 ? Long.MIN_VALUE : r.nextLong();
                short v = (short) r.nextInt();
                require(a.put(k, v) == b.put(k, v));
                if ((j & 7) == 4) require(a.remove(k) == b.remove(k));
            }
            TLongShortIterator x = a.iterator(), y = b.iterator();
            if (x.getClass() == y.getClass()) bulk++;
            else sparse++;
            while (x.hasNext()) {
                x.advance();
                require(ActiveChunkMap.advanceIfPresent(y));
                require(x.key() == y.key() && x.value() == y.value());
                int operation = r.nextInt(8);
                if (operation == 0) {
                    x.remove();
                    y.remove();
                } else if (operation == 1) {
                    short v = (short) r.nextInt();
                    require(x.setValue(v) == y.setValue(v));
                }
            }
            require(!ActiveChunkMap.advanceIfPresent(y));
            require(a.size() == b.size() && Arrays.equals(a._states, b._states)
                    && Arrays.equals(a._set, b._set));
        }
        require(sparse > 0 && bulk > 0);
        System.out.println("PASS singleChunkStep=" + args[0] + " sparse=" + sparse + " bulk=" + bulk);
    }
}
