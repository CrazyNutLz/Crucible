import io.github.crucible.util.HashedArrayList;
import java.io.ObjectStreamClass;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;

/** Verify the secondary set against the real list, including JDK sublist fast paths. */
public final class HashedViewTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void check(HashedArrayList<Integer> actual, List<Integer> model) {
        require(actual.equals(model) && model.equals(actual) && actual.containsAll(model));
        for (int j = -1; j <= 9; ++j) {
            Integer key = j < 0 ? null : Integer.valueOf(j);
            require(actual.contains(key) == model.contains(key));
            require(actual.lastIndexOf(key) == model.lastIndexOf(key));
        }
    }

    @SuppressWarnings("unchecked")
    private static void operations() {
        Random random = new Random(234);
        HashedArrayList<Integer> list = new HashedArrayList<>();
        List<Integer> model = new ArrayList<>();
        for (int round = 0; round < 25000; round++) {
            if (list.size() > 36) {
                list.clear();
                model.clear();
            }
            Integer v = random.nextInt(10) == 0 ? null : Integer.valueOf(random.nextInt(8));
            int from = random.nextInt(model.size() + 1);
            int to = from + random.nextInt(model.size() + 1 - from);
            List<Integer> a = list.subList(0, list.size()).subList(from, to);
            List<Integer> b = model.subList(0, model.size()).subList(from, to);
            int n = b.size();
            int pos = n == 0 ? 0 : random.nextInt(n);
            List<Integer> values = Arrays.asList(v, random.nextInt(9));
            switch (random.nextInt(17)) {
                case 0:
                    if (n > 0) require(a.set(pos, v) == b.set(pos, v));
                    break;
                case 1:
                    if (n > 0) {
                        ListIterator<Integer> it = a.listIterator(pos);
                        require(it.next() == b.get(pos));
                        it.set(v);
                        b.set(pos, v);
                    }
                    break;
                case 2:
                    if (n > 0) require(a.remove(pos) == b.remove(pos));
                    break;
                case 3:
                    a.clear();
                    b.clear();
                    break;
                case 4:
                    require(a.removeIf(k -> k == v) == b.removeIf(k -> k == v));
                    break;
                case 5:
                    a.replaceAll(k -> k == null ? 0 : k ^ 1);
                    b.replaceAll(k -> k == null ? 0 : k ^ 1);
                    break;
                case 6:
                    a.sort(java.util.Comparator.nullsFirst(Integer::compare));
                    b.sort(java.util.Comparator.nullsFirst(Integer::compare));
                    break;
                case 7:
                    require(a.removeAll(values) == b.removeAll(values));
                    break;
                case 8:
                    require(a.retainAll(values) == b.retainAll(values));
                    break;
                case 9:
                    if (!model.contains(v)) b.add(pos, v);
                    a.add(pos, v);
                    break;
                case 10:
                    boolean mixed = !model.containsAll(values);
                    if (mixed) b.addAll(pos, values);
                    require(a.addAll(pos, values) == mixed);
                    break;
                case 11:
                    boolean append = !model.contains(v);
                    if (append) b.add(v);
                    require(a.add(v) == append);
                    break;
                case 12:
                    ListIterator<Integer> it = a.listIterator(pos);
                    if (!model.contains(v)) b.add(pos, v);
                    it.add(v);
                    require(it.nextIndex() == pos + (b.size() == n ? 0 : 1));
                    break;
                case 13:
                    HashedArrayList<Integer> copy = (HashedArrayList<Integer>) list.clone();
                    check(copy, model);
                    copy.clear();
                    copy.add(9);
                    break;
                case 14:
                    list.removeIf(k -> k == v);
                    model.removeIf(k -> k == v);
                    check(list, model);
                    continue;
                case 15:
                    list.sort(java.util.Comparator.nullsFirst(Integer::compare));
                    model.sort(java.util.Comparator.nullsFirst(Integer::compare));
                    check(list, model);
                    continue;
                default:
                    if (!model.containsAll(values)) model.addAll(values);
                    list.addAll(values);
                    check(list, model);
                    continue;
            }
            require(a.equals(b) && a.size() == b.size());
            check(list, model);
        }
    }

    private static void edgeCases() {
        HashedArrayList<String> original = new HashedArrayList<>();
        original.addAll(Arrays.asList("y", "x", "a"));
        original.sort(null);
        original.removeAll(Collections.singleton("x"));
        require(original.equals(Arrays.asList("a", "y")));
        try {
            original.replaceAll(k -> {
                if (k.equals("y")) throw new IllegalStateException();
                return "Aa";
            });
            throw new AssertionError("suppressed failure");
        } catch (IllegalStateException expected) {
            require(original.contains("Aa") && !original.contains("a") && original.contains("y"));
        }
        original.add("BB");
        List<String> sub = original.subList(1, 3);
        require(!sub.add("Aa") && !sub.addAll(Collections.singleton("BB")) && sub.size() == 2);
        String identity = new String("BB");
        sub.set(1, identity);
        original.removeAll(Collections.singleton("y"));
        require(original.get(1) == identity);
        try {
            sub.size();
            throw new AssertionError("old view valid after a structural edit");
        } catch (ConcurrentModificationException expected) { }
        require(ObjectStreamClass.lookup(HashedArrayList.class).getSerialVersionUID() == -3541294210029813525L);
    }

    public static void main(String[] args) {
        edgeCases();
        operations();
        System.out.println("PASS: hashed-list bulk edits, clone isolation, nested views and 25000 differential operations");
    }
}
