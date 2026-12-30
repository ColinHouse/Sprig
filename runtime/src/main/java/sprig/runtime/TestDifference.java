package sprig.runtime;

/** Extra detail for failed @std/test comparisons, using the same equality and
 * deterministic traversal order as SprigList and SprigMap. */
public final class TestDifference {
    private TestDifference() {}

    @NonNull public static String detail(Object actual, Object expected) {
        StringBuilder path = new StringBuilder();
        String sizes = "";
        while (true) {
            if (actual instanceof SprigList<?> a && expected instanceof SprigList<?> e) {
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
                    ? "NaN compares unequal to itself" : "same display; class instances compare by identity";
            return (where.isEmpty() ? "\n  " : where) + note;
        }
        return where.isEmpty() ? "" : where + "expected " + wanted + ", got " + found + sizes;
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
