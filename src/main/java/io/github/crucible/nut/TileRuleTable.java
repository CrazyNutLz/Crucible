package io.github.crucible.nut;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Link a tile to the existing mutable rule for its class. Never cache a tick
 * decision. Only fresh class insertions are accelerated. Retire permanently
 * before any potentially escaping view, replacement or arbitrary callback.
 * The public table keeps HashMap's lookup, views and iteration order.
 */
public final class TileRuleTable<K,V> extends HashMap<K,V> {
    private static final long serialVersionUID = 1L;

    public static final class Link<V> {
        private final Object token;
        private final Class<?> type;
        public final V rule;

        private Link(Object token, Class<?> type, V rule) {
            this.token = token;
            this.type = type;
            this.rule = rule;
        }
    }

    // Class keys compare by identity. Publish new associations independently
    // of the public HashMap, so even a racing read cannot walk an index being
    // resized. This does not make external map edits or tile ticks thread-safe.
    // Only the registration path writes the index. An old tile never retains
    // a table or any other tile's world when the public field is replaced.
    private final transient Object token = new Object();
    private transient volatile ConcurrentHashMap<Class<?>,Link<V>> index = new ConcurrentHashMap<>();

    public Link<V> link(Class<?> type, Link<V> previous) {
        ConcurrentHashMap<Class<?>,Link<V>> current = index;
        if (current == null || type == null) return null;
        if (previous != null && previous.token == token && previous.type == type) return previous;
        return current.get(type);
    }

    @Override public V put(K key, V value) {
        ConcurrentHashMap<Class<?>,Link<V>> current = index;
        if (current == null || !(key instanceof Class) || value == null || super.containsKey(key)) {
            index = null;
            return super.put(key, value);
        }
        V old = super.put(key, value);
        Class<?> type = (Class<?>) key;
        current.put(type, new Link<>(token, type, value));
        return old;
    }

    // Config reload changes fields of live rules. Iterate without exposing
    // the mutable view to callers. A third-party map gets the original loop.
    public static <V> void visitValues(Map<?,V> map, Consumer<V> action) {
        if (map instanceof TileRuleTable) {
            ((TileRuleTable<?,V>) map).visit(action);
        } else {
            for (V v : map.values()) action.accept(v);
        }
    }

    private void visit(Consumer<V> action) {
        for (V v : super.values()) action.accept(v);
    }

    @Override public Set<K> keySet() { index = null; return super.keySet(); }
    @Override public Set<Map.Entry<K,V>> entrySet() { index = null; return super.entrySet(); }
    @Override public Collection<V> values() { index = null; return super.values(); }
    @Override public Object clone() { index = null; return super.clone(); }
    @Override public void clear() { index = null; super.clear(); }
    @Override public void putAll(Map<? extends K, ? extends V> m) { index = null; super.putAll(m); }
    @Override public V putIfAbsent(K k, V v) { index = null; return super.putIfAbsent(k, v); }
    @Override public V remove(Object k) { index = null; return super.remove(k); }
    @Override public boolean remove(Object k, Object v) { index = null; return super.remove(k, v); }
    @Override public V replace(K k, V v) { index = null; return super.replace(k, v); }
    @Override public boolean replace(K k, V a, V b) { index = null; return super.replace(k, a, b); }
    @Override public void replaceAll(BiFunction<? super K, ? super V, ? extends V> f) {
        index = null;
        super.replaceAll(f);
    }
    @Override public V compute(K k, BiFunction<? super K, ? super V, ? extends V> f) {
        index = null;
        return super.compute(k, f);
    }
    @Override public V computeIfAbsent(K k, Function<? super K, ? extends V> f) {
        index = null;
        return super.computeIfAbsent(k, f);
    }
    @Override public V computeIfPresent(K k, BiFunction<? super K, ? super V, ? extends V> f) {
        index = null;
        return super.computeIfPresent(k, f);
    }
    @Override public V merge(K k, V v, BiFunction<? super V, ? super V, ? extends V> f) {
        index = null;
        return super.merge(k, v, f);
    }
}
