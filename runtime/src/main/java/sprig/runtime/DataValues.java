package sprig.runtime;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/** Support for structural fields. A read-only view can still alias a mutable collection. */
public final class DataValues {
    private DataValues() {}

    /** Only consulted on a failed test. Generated code knows the Sprig field
     * names and declaration order even when a Java name has been escaped. */
    public interface Structural {
        Difference $difference(Object other);
    }

    public record Difference(String field, Object actual, Object expected) {}

    /**
     * The caller supplies a finite prefix description of the read-only part
     * of the field: L followed by its element, M by key and value, . for a
     * leaf. An explicitly mutable slot is a leaf, even under erasure. Data
     * constructors and variant cases snapshot their own fields separately.
     */
    @SuppressWarnings("unchecked")
    public static <T> T snapshot(Object value, String shape) {
        return (T) copy(value, shape, 0);
    }

    /**
     * A map owns the collection parts of a key. Unlike a Data field, a
     * returned key may itself have a mutable type. Preserve the concrete
     * list/map classes and sharing within the copy, both on insertion and
     * when enumerating keys. Identity objects keep their identity. Data
     * classes and variants allowed as keys already own their fields.
     */
    @SuppressWarnings("unchecked")
    public static <K> K copyKey(K value) {
        if (!(value instanceof SprigList<?> || value instanceof SprigMap<?, ?>)) return value;
        return (K) copyKey(value, new IdentityHashMap<>());
    }

    private static Object copyKey(Object value, IdentityHashMap<Object, Object> copies) {
        if (!(value instanceof SprigList<?> || value instanceof SprigMap<?, ?>)) return value;
        Object previous = copies.get(value);
        if (previous != null) return previous;
        if (value instanceof SprigList<?> list) {
            var items = new ArrayList<>(list.items.size());
            var copy = list instanceof SprigMutableList<?> ? new SprigMutableList<>(items) : new SprigList<>(items);
            copies.put(value, copy);
            for (Object item : list.items) items.add(copyKey(item, copies));
            return copy;
        }
        var map = (SprigMap<?, ?>) value;
        var copy = map instanceof SprigMutableMap<?, ?> ? new SprigMutableMap<>() : new SprigMap<>();
        copies.put(value, copy);
        for (var entry : map.entries.entrySet()) {
            copy.entries.put(copyKey(entry.getKey(), copies), copyKey(entry.getValue(), copies));
        }
        return copy;
    }

    private static int end(String shape, int start) {
        int left = 1;
        while (left != 0) {
            switch (shape.charAt(start++)) {
                case 'M' -> left++;
                case '.' -> left--;
            }
        }
        return start;
    }

    private static Object copy(Object value, String shape, int pos) {
        if (value == null || shape.charAt(pos) == '.') return value;
        if (value instanceof SprigList<?> list) {
            if (shape.charAt(pos + 1) == '.') return list.toList();
            ArrayList<Object> changed = null;
            for (int i = 0; i < list.items.size(); i++) {
                Object old = list.items.get(i);
                Object item = copy(old, shape, pos + 1);
                if (item == old) continue;
                if (changed == null) changed = new ArrayList<>(list.items);
                changed.set(i, item);
            }
            return changed == null ? list.toList() : new SprigList<>(changed);
        }
        SprigMap<?, ?> map = (SprigMap<?, ?>) value;
        int valueAt = end(shape, pos + 1);
        if (shape.charAt(pos + 1) == '.' && shape.charAt(valueAt) == '.') return map.toMap();
        var next = new SprigMap<Object, Object>();
        boolean changed = false;
        for (var entry : map.entries.entrySet()) {
            Object key = copy(entry.getKey(), shape, pos + 1);
            Object item = copy(entry.getValue(), shape, valueAt);
            if (key != entry.getKey() || item != entry.getValue()) changed = true;
            next.entries.put(key, item);
        }
        return changed ? next : map.toMap();
    }

    // A recursive value can only form a cycle through mutable storage.
    // Track the active path, not every pair that happened to compare equal.
    private record Pairs(IdentityHashMap<Object, Object> left, IdentityHashMap<Object, Object> right) {}
    private static final ThreadLocal<Pairs> PAIRS = ThreadLocal.withInitial(
            () -> new Pairs(new IdentityHashMap<>(), new IdentityHashMap<>()));
    private static final ThreadLocal<IdentityHashMap<Object, Boolean>> HASHING =
            ThreadLocal.withInitial(IdentityHashMap::new);

    static boolean equal(Object a, Object b, BooleanSupplier fields) {
        Pairs pairs = PAIRS.get();
        if (pairs.left.containsKey(a)) return pairs.left.get(a) == b;
        if (pairs.right.containsKey(b)) return false;
        pairs.left.put(a, b);
        pairs.right.put(b, a);
        try {
            return fields.getAsBoolean();
        } finally {
            pairs.left.remove(a);
            pairs.right.remove(b);
            if (pairs.left.isEmpty()) PAIRS.remove();
        }
    }

    static int hash(Object value, IntSupplier fields) {
        var active = HASHING.get();
        if (active.put(value, true) != null) return 0;
        try {
            return fields.getAsInt();
        } finally {
            active.remove(value);
            if (active.isEmpty()) HASHING.remove();
        }
    }
}
