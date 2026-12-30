package sprig.compiler.lsp;

import java.util.List;
import java.util.Map;

/** Typed accessors for JSON-RPC messages. */
final class Json {
    private Json() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    static Map<String, Object> object(Map<String, Object> parent, String key) {
        return parent == null ? null : object(parent.get(key));
    }

    @SuppressWarnings("unchecked")
    static List<Object> array(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : null;
    }

    static String string(Map<String, Object> parent, String key) {
        return parent != null && parent.get(key) instanceof String text ? text : null;
    }

    /** The number as an int; one too large for an int is the largest int, not what its low 32 bits spell. */
    static int integer(Map<String, Object> parent, String key, int fallback) {
        if (parent == null || !(parent.get(key) instanceof Number number)) {
            return fallback;
        }
        if (number instanceof Long whole) {
            return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, whole));
        }
        return number.intValue();
    }

    static boolean bool(Map<String, Object> parent, String key) {
        return parent != null && Boolean.TRUE.equals(parent.get(key));
    }
}
