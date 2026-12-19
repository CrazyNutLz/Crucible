import io.github.crucible.util.HashedArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.ListIterator;

public final class HashedIteratorTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        HashedArrayList<String> list = new HashedArrayList<>();
        list.add("Aa");
        list.add("BB"); // equal Java hash code
        list.add(null);
        ListIterator<String> it = list.listIterator();
        check(it.next().equals("Aa"));
        it.set("updated");
        check(list.contains("updated") && !list.contains("Aa") && list.contains("BB"));
        it.add("Aa");
        check(it.next().equals("BB"));
        check(it.next() == null);
        it.remove();
        check(!list.contains(null) && list.add(null));
        check(list.equals(Arrays.asList("updated", "Aa", "BB", null)));
        it = list.listIterator(2);
        check(it.previous().equals("Aa"));
        it.remove();
        check(!list.contains("Aa") && list.add("Aa"));
        try {
            it.next();
            throw new AssertionError("not fail-fast");
        } catch (ConcurrentModificationException expected) { }
        // Inserting an existing value is a no-op, including for the cursor.
        it = list.listIterator(1);
        it.add("updated");
        check(it.nextIndex() == 1 && it.next().equals("BB"));
        it.add("middle");
        it.previous();
        String replacement = new String("middle");
        it.set(replacement);
        list.removeAll(Arrays.asList("BB", "Aa"));
        check(list.equals(Arrays.asList("updated", "middle", null)) && list.get(1) == replacement);
        list.addAll(Arrays.asList("updated", "new"));
        check(list.size() == 5); // preserve existing mixed-addAll semantics
        check(list.remove("updated") && list.contains("updated"));
        java.util.Iterator<String> ordinary = list.iterator();
        while (ordinary.hasNext()) {
            if ("updated".equals(ordinary.next())) ordinary.remove();
        }
        check(!list.contains("updated") && list.contains("new"));
        try {
            list.add(-1, "invalid");
            throw new AssertionError("invalid index accepted");
        } catch (IndexOutOfBoundsException expected) { }
        check(!list.contains("invalid"));
        System.out.println("PASS: hashed-list cursors, replacement identity, duplicates, null removal, order and fail-fast");
    }
}
