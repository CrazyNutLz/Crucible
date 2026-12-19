package io.github.crucible.util;

import java.util.*;

public class HashedArrayList<TileEntity> extends ArrayList<TileEntity> {

    private final Set<TileEntity> hashed = Collections.synchronizedSet(new LinkedHashSet<TileEntity>());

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

    @Override
    public List<TileEntity> subList(int arg0, int arg1) {
        return super.subList(arg0, arg1);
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
