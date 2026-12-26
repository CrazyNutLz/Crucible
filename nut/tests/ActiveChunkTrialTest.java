package io.github.crucible.nut;

import gnu.trove.iterator.TLongShortIterator;
import gnu.trove.map.hash.TLongShortHashMap;
import java.util.Arrays;
import java.util.Random;

/** Compare the same table through both arms, including mutation between ticks. */
public final class ActiveChunkTrialTest {
    public static void main(String[] args) {
        Random rng = new Random(1410126);
        TLongShortHashMap ref = new TLongShortHashMap(3250, 0.7f, Long.MIN_VALUE, Short.MIN_VALUE);
        TLongShortHashMap trial = ActiveChunkMap.create(3250);
        if (!(trial instanceof ActiveChunkMap) || !TickTrial.testing("sparseChunks")) throw new AssertionError();
        ref.setAutoCompactionFactor(0);
        trial.setAutoCompactionFactor(0);
        int sparse = 0, transitions = 0;
        boolean last = false;
        for (int t = 0; t < 1600; t++) {
            boolean selected = TickTrial.enabled("sparseChunks", false);
            if (selected) sparse++;
            if (t > 0 && last != selected) transitions++;
            last = selected;
            if (t % 5 != 0) {
                ref.clear();
                trial.clear();
            }
            int count = t % 79 == 0 ? 4800 : rng.nextInt(55);
            for (int i = 0; i < count; i++) {
                long key = i == 0 ? Long.MIN_VALUE : rng.nextLong();
                short value = (short) rng.nextInt();
                if (ref.put(key, value) != trial.put(key, value)) throw new AssertionError("put");
            }
            TLongShortIterator a = ref.iterator(), b = trial.iterator();
            while (a.hasNext()) {
                if (!b.hasNext()) throw new AssertionError("short traversal");
                a.advance();
                b.advance();
                if (a.key() != b.key() || a.value() != b.value()) throw new AssertionError("order");
                if (rng.nextInt(7) == 0) {
                    a.remove();
                    b.remove();
                }
            }
            if (b.hasNext() || ref.size() != trial.size() || !Arrays.equals(ref._states, trial._states)
                    || !Arrays.equals(ref._set, trial._set)) throw new AssertionError("slot state " + t);
            TickTrial.record(1000L, false, t % 160 == 159);
        }
        if (sparse != 800 || transitions < 500) throw new AssertionError("unbalanced trial");
        System.out.println("PASS: 1600 active table ticks, 800 per arm, " + transitions + " switches");
    }
}
