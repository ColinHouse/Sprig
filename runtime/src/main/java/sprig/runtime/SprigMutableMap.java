package sprig.runtime;

import java.util.LinkedHashMap;

/** Runtime representation of Sprig's {@code MutableMap[K, V]}. */
public class SprigMutableMap<K, V> extends SprigMap<K, V> {
    public SprigMutableMap(LinkedHashMap<K, V> entries) {
        super(entries);
    }

    public SprigMutableMap() {}

    public void set(K key, V value) {
        entries.put(DataValues.copyKey(key), value);
    }

    /** Removes the key and returns its previous value, or {@code null}. */
    public V remove(K key) {
        return entries.remove(key);
    }

    public void clear() {
        entries.clear();
    }

    @Override
    public SprigMap<K, V> toMap() {
        var copy = new SprigMap<K, V>();
        copy.entries.putAll(entries);
        return copy;
    }

    @Override
    public SprigMutableMap<K, V> toMutableMap() {
        return this;
    }

    public static <K, V> SprigMutableMap<K, V> ofEntries(Object... kv) {
        var result = new SprigMutableMap<K, V>();
        result.putPairs(kv);
        return result;
    }

    public static <K, V> SprigMutableMap<K, V> empty() {
        return new SprigMutableMap<>();
    }
}
