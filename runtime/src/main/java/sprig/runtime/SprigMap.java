package sprig.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runtime representation of Sprig's read-only {@code Map[K, V]}.
 * Iteration order is insertion order (deterministic output for tests).
 */
public class SprigMap<K, V> {
    protected final Map<K, V> entries = new LinkedHashMap<>();

    // Internal builders fill this map with keys they already own.
    SprigMap() {}

    /** Import Java entries in iteration order, snapshotting collection keys. */
    public SprigMap(Map<K, V> source) {
        source.forEach((key, value) -> entries.put(DataValues.copyKey(key), value));
    }

    public long size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Returns {@code null} when the key is absent (Sprig type: {@code V?}). */
    public V get(K key) {
        return entries.get(key);
    }

    public boolean containsKey(K key) {
        return entries.containsKey(key);
    }

    /** Erased containment check used by generated code with wildcard key types. */
    public boolean containsKeyObject(Object key) {
        return entries.containsKey(key);
    }

    public SprigList<K> keys() {
        var keys = new ArrayList<K>(entries.size());
        for (K key : entries.keySet()) keys.add(DataValues.copyKey(key));
        return new SprigList<>(keys);
    }

    public SprigList<V> values() {
        return new SprigList<>(new ArrayList<>(entries.values()));
    }

    public SprigMap<K, V> toMap() {
        return this;
    }

    public SprigMutableMap<K, V> toMutableMap() {
        var copy = new SprigMutableMap<K, V>();
        copy.entries.putAll(entries);
        return copy;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SprigMap<?, ?> that)) {
            return false;
        }
        if (entries.size() != that.entries.size()) return false;
        if (this instanceof SprigMutableMap<?, ?> || that instanceof SprigMutableMap<?, ?>) {
            return DataValues.equal(this, that, () -> equalContents(that));
        }
        return equalContents(that);
    }

    private boolean equalContents(SprigMap<?, ?> that) {
        for (var entry : entries.entrySet()) {
            if (!that.entries.containsKey(entry.getKey())) return false;
            if (!SprigRuntime.equalsValue(entry.getValue(), that.entries.get(entry.getKey()))) return false;
        }
        return true;
    }

    @Override
    public int hashCode() {
        return this instanceof SprigMutableMap<?, ?> ? DataValues.hash(this, this::hashContents) : hashContents();
    }

    private int hashContents() {
        int hash = 0;
        for (var entry : entries.entrySet()) {
            hash += SprigRuntime.hashValue(entry.getKey()) ^ SprigRuntime.hashValue(entry.getValue());
        }
        return hash;
    }

    @Override
    public String toString() {
        return SprigRuntime.format(this);
    }

    public static <K, V> SprigMap<K, V> ofEntries(Object... kv) {
        var result = new SprigMap<K, V>();
        result.putPairs(kv);
        return result;
    }

    public static <K, V> SprigMap<K, V> empty() {
        return new SprigMap<>();
    }

    @SuppressWarnings("unchecked")
    final void putPairs(Object[] kv) {
        if (kv.length % 2 != 0) {
            throw new IllegalArgumentException("map literal requires key/value pairs");
        }
        for (int i = 0; i < kv.length; i += 2) {
            entries.put(DataValues.copyKey((K) kv[i]), (V) kv[i + 1]);
        }
    }
}
