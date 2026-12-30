package sprig.runtime;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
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
        LinkedHashMap<Object, Object> next = new LinkedHashMap<>();
        boolean changed = false;
        for (var entry : map.entries.entrySet()) {
            Object key = copy(entry.getKey(), shape, pos + 1);
            Object item = copy(entry.getValue(), shape, valueAt);
            if (key != entry.getKey() || item != entry.getValue()) changed = true;
            next.put(key, item);
        }
        return changed ? new SprigMap<>(next) : map.toMap();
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
