import io.github.crucible.nut.TileRuleTable;
import java.util.*;
import java.io.*;
import java.util.function.Consumer;

public final class TileRuleTableTest {
    private static final Class<?> A = Integer.class, B = Double.class;
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static TileRuleTable<Class<?>,Integer> fresh() {
        TileRuleTable<Class<?>,Integer> m = new TileRuleTable<>();
        m.put(A, 1);
        m.put(B, 2);
        return m;
    }

    private static void change(Consumer<Map<Class<?>,Integer>> edit) {
        TileRuleTable<Class<?>,Integer> m = fresh();
        TileRuleTable.Link<Integer> old = m.link(A, null);
        edit.accept(m);
        check(m.link(A, old) == null);
        Map<Class<?>,Integer> expected = new HashMap<>();
        expected.put(A, 1);
        expected.put(B, 2);
        edit.accept(expected);
        check(expected.equals(m) && m.equals(expected));
    }

    public static void main(String[] args) throws Exception {
        TileRuleTable<Class<?>,Integer> m = fresh();
        TileRuleTable.Link<Integer> a = m.link(A, null);
        check(a.rule == 1 && m.link(B, a).rule == 2 && m.link(String.class, a) == null);
        m.put(Float.class, 3);
        check(m.link(A, a) == a && fresh().link(A, a) != a);
        List<Integer> v = new ArrayList<>();
        TileRuleTable.visitValues(m, v::add);
        check(v.size() == 3 && m.link(A, a) == a);
        TileRuleTable<Class<?>,int[]> live = new TileRuleTable<>();
        live.put(A, new int[]{1});
        TileRuleTable.Link<int[]> rule = live.link(A, null);
        TileRuleTable.visitValues(live, x -> x[0] = 4);
        check(rule == live.link(A, rule) && rule.rule[0] == 4);
        Map<Class<?>,Integer> foreign = new LinkedHashMap<>();
        foreign.put(B, 2); foreign.put(A, 1);
        v.clear();
        TileRuleTable.visitValues(foreign, v::add);
        check(v.equals(Arrays.asList(2, 1)));

        change(x -> x.put(A, 9));
        change(x -> x.putIfAbsent(A, 2));
        change(x -> x.put(A, null));
        change(x -> x.put(null, 1));
        change(x -> x.remove(A));
        change(x -> x.remove(A, 1));
        change(x -> x.replace(A, 7));
        change(x -> x.replace(A, 1, 7));
        change(x -> x.replaceAll((k,b) -> b + 1));
        change(x -> x.clear());
        change(x -> x.putAll(Collections.singletonMap(A, 3)));
        change(x -> x.merge(A, 6, Integer::sum));
        change(x -> x.computeIfPresent(A, (k,b) -> b + 3));
        change(x -> x.computeIfAbsent(A, k -> 3));
        change(x -> x.compute(A, (k,b) -> null));
        change(x -> x.values().removeIf(b -> b == 1));
        change(x -> x.entrySet().forEach(e -> e.setValue(7)));
        change(x -> x.keySet().remove(A));
        change(x -> { Iterator<?> it = x.values().iterator(); it.next(); it.remove(); });
        change(x -> ((HashMap<?,?>) x).clone());

        TileRuleTable<Class<?>,Integer> escaped = new TileRuleTable<>();
        Set<Class<?>> keys = escaped.keySet();
        escaped.put(A, 5);
        check(keys.remove(A) && escaped.link(A, a) == null);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        new ObjectOutputStream(buffer).writeObject(m);
        TileRuleTable<?,?> restored = (TileRuleTable<?,?>)
                new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray())).readObject();
        check(restored.get(A).equals(1) && restored.link(A, null) == null);
        TileRuleTable<Class<?>,Integer> growing = fresh();
        check(growing.link(null, null) == null);
        java.util.concurrent.FutureTask<Boolean> read = new java.util.concurrent.FutureTask<>(() -> {
            for (int i = 0; i < 100000; i++) {
                TileRuleTable.Link<Integer> first = growing.link(A, null);
                if (first == null || first.rule != 1 || growing.link(B, first).rule != 2) return false;
            }
            return true;
        });
        new Thread(read, "rule index reader").start();
        Class<?> type = Long.class;
        for (int i = 0; i < 64; i++) {
            growing.put(type, i);
            check(growing.link(type, null).rule == i);
            type = java.lang.reflect.Array.newInstance(type, 0).getClass();
        }
        check(read.get());
        System.out.println("PASS: tile rule linking, publication, reload, replacement, escaped views and serialization");
    }
}
