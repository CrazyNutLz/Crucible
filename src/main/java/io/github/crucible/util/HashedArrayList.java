package io.github.crucible.util;

import java.util.*;

public class HashedArrayList<TileEntity> extends ArrayList<TileEntity> {

    // Keep the serialized form of the 1.1.1 class for plugin-owned lists.
    private static final long serialVersionUID = -3541294210029813525L;
    private Set<TileEntity> hashed = Collections.synchronizedSet(new LinkedHashSet<TileEntity>());

    @Override
    @SuppressWarnings("unchecked")
    public Object clone() {
        HashedArrayList<TileEntity> copy = (HashedArrayList<TileEntity>) super.clone();
        copy.hashed = Collections.synchronizedSet(new LinkedHashSet<TileEntity>(copy));
        return copy;
    }

    public HashedArrayList() {
        super();
    }

    @Override
    public boolean add(TileEntity arg0) {
        boolean flag = hashed.add(arg0);

        if (flag)
            super.add(arg0);

        return flag;
    }

    @Override
    public void add(int arg0, TileEntity arg1) {
        if (arg0 < 0 || arg0 > size()) throw new IndexOutOfBoundsException("Index: " + arg0);
        if (hashed.add(arg1)) {
            super.add(arg0, arg1);
            if (arg0 != size() - 1) rebuildIndex();
        }
    }

    @Override
    public boolean addAll(Collection arg0) {
        boolean flag = hashed.addAll(arg0);

        if (flag)
            super.addAll(arg0);

        return flag;
    }

    @Override
    public boolean addAll(int arg0, Collection arg1) {
        if (arg0 < 0 || arg0 > size()) throw new IndexOutOfBoundsException("Index: " + arg0);
        boolean append = arg0 == size();
        if (!hashed.addAll(arg1)) return false;
        super.addAll(arg0, arg1);
        if (!append) rebuildIndex();
        return true;
    }

    @Override
    public void clear() {
        this.hashed.clear();
        super.clear();
    }

    @Override
    public boolean contains(Object arg0) {
        return hashed.contains(arg0);
    }

    @Override
    public boolean containsAll(Collection arg0) {
        return hashed.containsAll(arg0);
    }

    @Override
    public TileEntity get(int arg0) {
        return super.get(arg0);
    }

    @Override
    public int indexOf(Object arg0) {
        return super.indexOf(arg0);
    }

    @Override
    public boolean isEmpty() {
        return super.isEmpty();
    }

    @Override
    public int lastIndexOf(Object arg0) {
        if (this.hashed.contains(arg0)) {
            return super.lastIndexOf(arg0);
        } else {
            return -1;
        }
    }

    @Override
    public ListIterator<TileEntity> listIterator() {
        return listIterator(0);
    }

    @Override
    public ListIterator<TileEntity> listIterator(int arg0) {
        return new DistinctIterator(super.listIterator(arg0));
    }

    @Override
    public boolean remove(Object arg0) {
        if (!hashed.contains(arg0)) return false;
        int index = super.indexOf(arg0);
        if (index < 0) return false;
        remove(index);
        return true;
    }

    @Override
    public TileEntity remove(int arg0) {
        TileEntity te = super.remove(arg0);

        // Mixed addAll calls can contain equal entries. Keep the remaining
        // representative (including null) until its last occurrence is removed.
        if (hashed.size() > size() || !super.contains(te)) hashed.remove(te);
        else rebuildIndex();

        return te;
    }

    @Override
    public boolean removeAll(Collection arg0) {
        boolean flag = this.hashed.removeAll(arg0);

        if (flag) {
            super.clear();
            super.addAll(this.hashed);
        }

        return flag;
    }

    @Override
    public boolean retainAll(Collection arg0) {
        boolean flag = this.hashed.retainAll(arg0);

        if (flag)
            super.retainAll(arg0);

        return flag;
    }

    @Override
    public TileEntity set(int arg0, TileEntity arg1) {
        TileEntity te = super.set(arg0, arg1);

        if (te != arg1) rebuildIndex();
        return te;
    }

    // removeAll reconstructs the list in LinkedHashSet order. Indexed edits
    // must keep both order and object identity in sync, even for equal keys.
    private void rebuildIndex() {
        hashed.clear();
        hashed.addAll(this);
    }

    @Override
    public int size() {
        return super.size();
    }

    // These JDK operations can modify ArrayList's storage without calling
    // this list's indexed set/remove. An operator or comparator can throw
    // after changing a prefix, in which case that prefix must remain indexed.
    @Override
    public boolean removeIf(java.util.function.Predicate<? super TileEntity> filter) {
        boolean changed = super.removeIf(filter);
        if (changed) rebuildIndex();
        return changed;
    }

    @Override
    public void replaceAll(java.util.function.UnaryOperator<TileEntity> operator) {
        try { super.replaceAll(operator); }
        finally { rebuildIndex(); }
    }

    @Override
    public void sort(Comparator<? super TileEntity> order) {
        try { super.sort(order); }
        finally { rebuildIndex(); }
    }

    @Override
    protected void removeRange(int from, int to) {
        super.removeRange(from, to);
        if (from != to) rebuildIndex();
    }

    @Override
    public List<TileEntity> subList(int arg0, int arg1) {
        return new IndexedView(super.subList(arg0, arg1));
    }

    // Keep the JDK's range, parent links, bounds and modification checks.
    // In particular, never tell SubList that a duplicate was inserted.
    private final class IndexedView extends AbstractList<TileEntity> implements RandomAccess {
        private final List<TileEntity> view;

        IndexedView(List<TileEntity> view) { this.view = view; }

        public int size() { return view.size(); }
        public TileEntity get(int i) { return view.get(i); }
        public TileEntity remove(int i) { return view.remove(i); }
        public List<TileEntity> subList(int from, int to) { return new IndexedView(view.subList(from, to)); }
        public Iterator<TileEntity> iterator() { return listIterator(); }
        public ListIterator<TileEntity> listIterator(int i) { return new DistinctIterator(view.listIterator(i)); }
        public Spliterator<TileEntity> spliterator() { return view.spliterator(); }

        public TileEntity set(int i, TileEntity value) {
            TileEntity old = view.set(i, value);
            if (old != value) rebuildIndex();
            return old;
        }

        public boolean add(TileEntity value) {
            int before = view.size();
            add(before, value);
            return view.size() != before;
        }

        public void add(int i, TileEntity value) {
            if (i < 0 || i > view.size()) throw new IndexOutOfBoundsException("Index: " + i);
            if (!hashed.contains(value)) view.add(i, value);
        }

        public boolean addAll(Collection<? extends TileEntity> values) {
            return addAll(view.size(), values);
        }

        public boolean addAll(int i, Collection<? extends TileEntity> values) {
            if (i < 0 || i > view.size()) throw new IndexOutOfBoundsException("Index: " + i);
            return !hashed.containsAll(values) && view.addAll(i, values);
        }

        protected void removeRange(int from, int to) {
            view.subList(from, to).clear();
        }

        public boolean removeIf(java.util.function.Predicate<? super TileEntity> filter) {
            try { return view.removeIf(filter); }
            finally { rebuildIndex(); }
        }

        public void replaceAll(java.util.function.UnaryOperator<TileEntity> operator) {
            try { view.replaceAll(operator); }
            finally { rebuildIndex(); }
        }

        public void sort(Comparator<? super TileEntity> order) {
            try { view.sort(order); }
            finally { rebuildIndex(); }
        }
    }

    @Override
    public Object[] toArray() {
        return super.toArray();
    }

    @Override
    public Object[] toArray(Object[] arg0) {
        return super.toArray(arg0);
    }

    // ArrayList's iterators call the enclosing list's indexed add, set and remove
    // on JDK 8 and 21. Do not remove twice. A duplicate add here must not move
    // the cursor past the next element when our indexed add would ignore it.
    private final class DistinctIterator implements ListIterator<TileEntity> {
        private final ListIterator<TileEntity> delegate;

        DistinctIterator(ListIterator<TileEntity> delegate) {
            this.delegate = delegate;
        }

        public boolean hasNext() { return delegate.hasNext(); }
        public boolean hasPrevious() { return delegate.hasPrevious(); }
        public TileEntity next() { return delegate.next(); }
        public TileEntity previous() { return delegate.previous(); }
        public int nextIndex() { return delegate.nextIndex(); }
        public int previousIndex() { return delegate.previousIndex(); }
        public void remove() { delegate.remove(); }
        public void set(TileEntity value) { delegate.set(value); }

        public void add(TileEntity value) {
            if (!hashed.contains(value)) delegate.add(value);
        }
    }
}
