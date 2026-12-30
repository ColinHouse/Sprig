package sprig.runtime;

import java.util.IdentityHashMap;

/** Extra detail for failed @std/test comparisons, using the same equality and
 * deterministic traversal order as SprigList and SprigMap. */
public final class TestDifference {
    private TestDifference() {}

    @NonNull public static String detail(Object actual, Object expected) {
        StringBuilder path = new StringBuilder();
        String sizes = "";
        var visited = new IdentityHashMap<Object, Boolean>();
        while (true) {
            // Following the first unequal member of a recursive value can
            // lead back to its mutable storage. Stop before growing the path again.
            if ((actual instanceof SprigMutableList<?> || actual instanceof SprigMutableMap<?, ?>)
                    && visited.put(actual, true) != null) {
                return "\n  at " + path + ": cycle while comparing values";
            }
            if (actual instanceof DataValues.Structural value && expected != null
                    && actual.getClass() == expected.getClass()) {
                var part = value.$difference(expected);
                if (part == null) break;
                if (!path.isEmpty()) path.append('.');
                path.append(part.field());
                actual = part.actual();
                expected = part.expected();
            } else if (actual instanceof SprigBytes a && expected instanceof SprigBytes e) {
                long i = 0;
                while (i < a.length() && i < e.length() && a.byteAt(i) == e.byteAt(i)) i++;
                if (i == a.length() && i == e.length()) break;
                path.append('[').append(i).append(']');
                sizes = sizes(a.length(), e.length());
                actual = i < a.length() ? a.byteAt(i) : Missing.VALUE;
                expected = i < e.length() ? e.byteAt(i) : Missing.VALUE;
            } else if (actual instanceof SprigList<?> a && expected instanceof SprigList<?> e) {
                long i = 0;
                while (i < a.size() && i < e.size() && SprigRuntime.equalsValue(a.get(i), e.get(i))) i++;
                if (i == a.size() && i == e.size()) break;
                path.append('[').append(i).append(']');
                sizes = sizes(a.size(), e.size());
                actual = i < a.size() ? a.get(i) : Missing.VALUE;
                expected = i < e.size() ? e.get(i) : Missing.VALUE;
            } else if (actual instanceof SprigMap<?, ?> a && expected instanceof SprigMap<?, ?> e) {
                Object key = firstKey(a, e);
                if (key == Missing.VALUE) break;
                path.append('[').append(key instanceof String s ? quoted(s) : SprigRuntime.str(key)).append(']');
                sizes = sizes(a.size(), e.size());
                actual = a.entries.containsKey(key) ? a.entries.get(key) : Missing.VALUE;
                expected = e.entries.containsKey(key) ? e.entries.get(key) : Missing.VALUE;
            } else break;
        }
        String where = path.length() == 0 ? "" : "\n  at " + path + ": ";
        if (actual instanceof String a && expected instanceof String e)
            return (where.isEmpty() ? "\n  at " : where) + position(a, e);
        String found = display(actual);
        String wanted = display(expected);
        if (found.equals(wanted) && actual != Missing.VALUE && expected != Missing.VALUE) {
            String note = actual instanceof Double d && d.isNaN() || actual instanceof Float f && f.isNaN()
                    ? "NaN compares unequal to itself"
                    : inheritsIdentity(actual) ? "same display; class instances compare by identity"
                    : "same display, different values";
            return (where.isEmpty() ? "\n  " : where) + note;
        }
        return where.isEmpty() ? "" : where + "expected " + wanted + ", got " + found + sizes;
    }

    private static boolean inheritsIdentity(Object value) {
        try {
            return value != null && value.getClass().getMethod("equals", Object.class).getDeclaringClass() == Object.class;
        } catch (ReflectiveOperationException | SecurityException ignored) {
            return false;
        }
    }

    private enum Missing { VALUE }

    private static Object firstKey(SprigMap<?, ?> a, SprigMap<?, ?> e) {
        for (var entry : e.entries.entrySet()) {
            Object key = entry.getKey();
            if (!a.entries.containsKey(key) || !SprigRuntime.equalsValue(a.entries.get(key), entry.getValue()))
                return key;
        }
        for (Object key : a.entries.keySet()) if (!e.entries.containsKey(key)) return key;
        return Missing.VALUE;
    }

    private static String display(Object value) {
        return value == Missing.VALUE ? "<missing>" : SprigRuntime.str(value);
    }

    private static String sizes(long a, long e) {
        return a == e ? "" : " (sizes " + e + " and " + a + ")";
    }

    private static String quoted(String key) {
        return "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }

    private static String position(String a, String e) {
        int line = 1, column = 1;
        for (int i = 0; i < a.length() && i < e.length();) {
            int cp = a.codePointAt(i);
            if (cp != e.codePointAt(i)) break;
            if (cp == '\n') { line++; column = 1; }
            else column++;
            i += Character.charCount(cp);
        }
        return "line " + line + ", column " + column;
    }
}
