package sprig.compiler.tooling;

import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.SequencedMap;
import sprig.compiler.diag.JsonWriter;

/** Small JSON encoder for the read-only CLI metadata structures. */
public final class ToolJson {
    private ToolJson() {}

    public static String encode(Object value) {
        if (value == null) return "null";
        if (value instanceof String string) return "\"" + JsonWriter.escape(string) + "\"";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder("{");
            for (Map.Entry<?, ?> entry : entries(map)) {
                if (out.length() > 1) out.append(',');
                out.append(encode(entry.getKey().toString())).append(':').append(encode(entry.getValue()));
            }
            return out.append('}').toString();
        }
        if (value instanceof Iterable<?> items) {
            StringBuilder out = new StringBuilder("[");
            for (Object item : items) {
                if (out.length() > 1) out.append(',');
                out.append(encode(item));
            }
            return out.append(']').toString();
        }
        throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass());
    }

    /**
     * The entries in the order they are written. A map with an order of its
     * own keeps it. One without (Map.of, HashMap) is iterated in an order
     * that each JVM run chooses anew, so its keys are sorted: the same data is
     * then the same text every time, which a tool that stores the output and
     * compares the next run's with it relies on.
     */
    public static <K, V> Collection<Map.Entry<K, V>> entries(Map<K, V> map) {
        if (map instanceof SequencedMap) {
            return map.entrySet();
        }
        return map.entrySet().stream().sorted(Comparator.comparing(entry -> entry.getKey().toString())).toList();
    }
}
