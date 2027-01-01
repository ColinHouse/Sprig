package sprig.runtime;

import java.util.ArrayList;
import java.util.List;

/** Formatted output and value helpers used by generated Java code. */
public final class SprigRuntime {
    private SprigRuntime() {
    }

    /** Single-line transport markers for an uncaught failure; consumed by the CLI. */
    public static final String FAILURE_PREFIX = "sprig-runtime-failure:";

    /**
     * Generated-Java location of a frame of generated code, one line per
     * location, innermost first. The CLI maps them back to Sprig source and
     * reports the innermost one in the program's own modules, so a failure
     * inside an {@code @std} function points at the line that called it.
     */
    public static final String FRAME_PREFIX = "sprig-runtime-frame:";

    /** The checks of @std/test.spr that failed in this program. */
    private static final java.util.concurrent.atomic.AtomicInteger FAILED_CHECKS =
            new java.util.concurrent.atomic.AtomicInteger();

    /** A check of @std/test.spr failed. */
    public static void checkFailed() {
        FAILED_CHECKS.incrementAndGet();
    }

    /**
     * Ends a program whose top-level statements have finished. A program with
     * a failed check ends with status 1 even when it never called
     * test.finish(): sprig test reads the status, and used to report such a
     * file as passed. test.finish() itself ends a failed program before this.
     */
    public static void endProgram() {
        int failed = FAILED_CHECKS.get();
        if (failed > 0) {
            System.out.flush();
            System.err.println(failed + (failed == 1 ? " check failed" : " checks failed")
                    + "; test.finish() was not called, so no tally was printed.");
            System.err.flush();
            System.exit(1);
        }
    }

    /**
     * Reports an uncaught program failure without exposing JVM frames by
     * default. {@code SPRIG_STACKTRACE=1} (set by {@code sprig run
     * --stacktrace}) restores the full JVM stack trace for debugging.
     */
    public static void reportRuntimeFailure(Throwable failure) {
        if (System.getenv("SPRIG_STACKTRACE") != null) {
            failure.printStackTrace();
            return;
        }
        StringBuilder out = new StringBuilder(FAILURE_PREFIX).append(' ')
                .append(failure.getClass().getName());
        String message = failure.getMessage();
        if (message != null && !message.isEmpty()) {
            // Keep continuation lines in the transport, out of program stderr.
            out.append(": ").append(message.replace("\r\n", "\n").replace('\r', ' ')
                    .replace("\n", "\n" + FAILURE_PREFIX + " |"));
        }
        System.err.println(out);
        // A location repeats in a recursion; its first, innermost, line is enough.
        java.util.Set<String> printed = new java.util.HashSet<>();
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (generatedCode(frame.getClassName())) {
                String location = frame.getFileName() + ":" + frame.getLineNumber();
                if (printed.add(location)) {
                    System.err.println(FRAME_PREFIX + " " + location);
                }
            }
        }
    }

    /**
     * Whether a class was generated from Sprig source: it is in
     * {@code sprig.user} or in a project's package below it, and its name
     * starts with the {@code $} every generated class name starts with. A
     * project's own copy of this runtime is below {@code sprig.user} as well;
     * its class names have no {@code $}.
     */
    private static boolean generatedCode(String className) {
        return className.startsWith("sprig.user.") && className.charAt(className.lastIndexOf('.') + 1) == '$';
    }

    /**
     * Initialization-order guard for a top-level binding that code may reach
     * before its initializer ran. It throws here, inside the runtime, so the
     * reported Sprig location is the use site rather than a generated helper.
     */
    public static void requireInitialized(boolean ready, String name) {
        if (!ready) {
            throw new SprigInitializationError("Top-level '" + name + "' was used before its initializer ran");
        }
    }

    public static long initialized(boolean ready, String name, long value) {
        requireInitialized(ready, name);
        return value;
    }

    public static int initialized(boolean ready, String name, int value) {
        requireInitialized(ready, name);
        return value;
    }

    public static double initialized(boolean ready, String name, double value) {
        requireInitialized(ready, name);
        return value;
    }

    public static float initialized(boolean ready, String name, float value) {
        requireInitialized(ready, name);
        return value;
    }

    public static boolean initialized(boolean ready, String name, boolean value) {
        requireInitialized(ready, name);
        return value;
    }

    public static <T> T initialized(boolean ready, String name, T value) {
        requireInitialized(ready, name);
        return value;
    }

    /** Sprig {@code print}: one line, Sprig value formatting. */
    /** Evaluates {@code value} once and hands it to {@code body}: the receiver of a method reference. */
    public static <T, R> R bind(T value, java.util.function.Function<T, R> body) {
        return body.apply(value);
    }

    public static void print(Object value) {
        System.out.println(format(value));
    }

    /** Canonical Sprig value formatting used by print, toString and string +. */
    public static String str(Object value) {
        return format(value);
    }

    /** Preserve nullability while adapting boxed JVM scalar values. */
    public static String fromJavaCharacter(Character value) {
        return value == null ? null : String.valueOf(value);
    }

    public static Integer fromJavaShort(Short value) {
        return value == null ? null : Integer.valueOf(value.intValue());
    }

    public static Integer fromJavaByte(Byte value) {
        return value == null ? null : Integer.valueOf(value.intValue());
    }

    public static String format(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof SprigList<?> list) {
            // The list is marked from its first element that can lead back to it.
            boolean marked = false;
            try {
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                for (Object item : list) {
                    if (!first) {
                        sb.append(", ");
                    }
                    first = false;
                    if (!marked && !plainText(item)) {
                        if (!beginText(list)) {
                            return "[...]";
                        }
                        marked = true;
                    }
                    sb.append(format(item));
                }
                return sb.append("]").toString();
            } finally {
                if (marked) {
                    endText(list);
                }
            }
        }
        if (value instanceof SprigMap<?, ?> map) {
            boolean marked = false;
            try {
                StringBuilder sb = new StringBuilder("{");
                boolean first = true;
                for (var entry : map.entries.entrySet()) {
                    if (!first) {
                        sb.append(", ");
                    }
                    first = false;
                    if (!marked && !(plainText(entry.getKey()) && plainText(entry.getValue()))) {
                        if (!beginText(map)) {
                            return "{...}";
                        }
                        marked = true;
                    }
                    sb.append(format(entry.getKey())).append(": ").append(format(entry.getValue()));
                }
                return sb.append("}").toString();
            } finally {
                if (marked) {
                    endText(map);
                }
            }
        }
        if (value instanceof SprigError error) {
            return String.valueOf(error.getMessage());
        }
        return String.valueOf(value);
    }

    /** The objects, lists and maps whose text is being built on this thread. */
    private static final ThreadLocal<java.util.IdentityHashMap<Object, Boolean>> TEXT_IN_PROGRESS =
            ThreadLocal.withInitial(java.util.IdentityHashMap::new);

    /**
     * Marks {@code value} as being turned into text on this thread, and
     * returns false when it already is. The caller then writes a short
     * stand-in ({@code Node(...)}, {@code [...]}, {@code {...}}) in place of
     * its contents: that is what ends the text of a structure that leads back
     * to itself. A true result is paired with {@link #endText}.
     */
    public static boolean beginText(Object value) {
        return TEXT_IN_PROGRESS.get().put(value, Boolean.TRUE) == null;
    }

    public static void endText(Object value) {
        TEXT_IN_PROGRESS.get().remove(value);
    }

    /** A value whose text has no parts, so it cannot lead back to the value that holds it. */
    private static boolean plainText(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof SprigDecimal || value instanceof SprigBigInt || value instanceof Enum<?>;
    }

    /** {@code String.split} helper returning a Sprig list. */
    public static SprigList<String> stringSplit(String text, String separator) {
        if (separator.isEmpty()) {
            // An empty separator enumerates Unicode code points, then the final
            // empty segment, matching the existing trailing-empty contract.
            List<String> out = new ArrayList<>();
            for (String element : StringOps.codePoints(text)) {
                out.add(element);
            }
            out.add("");
            return new SprigList<>(out);
        }
        return new SprigList<>(StringOps.split(text, separator));
    }

    /** {@code String.join} helper. */
    public static String stringJoin(SprigList<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String part : parts) {
            if (!first) {
                sb.append(separator);
            }
            first = false;
            sb.append(part);
        }
        return sb.toString();
    }

    public static SprigMutableList<Long> range(long end) {
        return range(0L, end, 1L);
    }

    public static SprigMutableList<Long> range(long start, long end) {
        return range(start, end, 1L);
    }

    public static SprigMutableList<Long> range(long start, long end, long step) {
        if (step == 0) {
            throw new SprigError("range step must not be zero");
        }
        SprigMutableList<Long> out = new SprigMutableList<>();
        if (step > 0) {
            for (long i = start; i < end; ) {
                out.append(i);
                if (i > Long.MAX_VALUE - step) break;
                i = NumericOps.add(i, step);
            }
        } else {
            for (long i = start; i > end; ) {
                out.append(i);
                if (i < Long.MIN_VALUE - step) break;
                i = NumericOps.add(i, step);
            }
        }
        return out;
    }

    /**
     * How many values range(start, end, step) holds, as an unsigned count, without
     * building the list: the bound a counted {@code for x in range(...)} loop runs to.
     * A zero step fails exactly as range does.
     */
    public static long rangeCount(long start, long end, long step) {
        if (step == 0) {
            throw new SprigError("range step must not be zero");
        }
        if (step > 0) {
            return start < end ? Long.divideUnsigned(end - start - 1, step) + 1 : 0L;
        }
        // -step is the magnitude as an unsigned value, Long.MIN_VALUE included.
        return start > end ? Long.divideUnsigned(start - end - 1, -step) + 1 : 0L;
    }

    /**
     * {@code text.toInt()}: integer text (see {@link NumberText}) with the
     * whitespace around it ignored. The failure is the built-in Error.
     */
    public static long parseInt(String text) {
        String digits = text.trim();
        if (!NumberText.isInteger(digits)) {
            throw new SprigError("not an integer: \"" + text + "\"");
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            throw new SprigError("integer out of range for Int: \"" + text + "\"");
        }
    }

    public static Long parseIntOrNull(String text) {
        String digits = text.trim();
        if (!NumberText.isInteger(digits)) {
            return null;
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * {@code text.toFloat()}: decimal text with the whitespace around it
     * ignored, rounded to the nearest Float. The result is finite: text whose
     * value overflows is an error, as a literal that overflows is.
     */
    public static double parseFloat(String text) {
        String number = text.trim();
        if (!NumberText.isDecimal(number)) {
            throw new SprigError("not a float: \"" + text + "\"");
        }
        double value = Double.parseDouble(number);
        if (Double.isInfinite(value)) {
            throw new SprigError("float out of range: \"" + text + "\"");
        }
        return value;
    }

    public static Double parseFloatOrNull(String text) {
        String number = text.trim();
        if (!NumberText.isDecimal(number)) {
            return null;
        }
        double value = Double.parseDouble(number);
        return Double.isInfinite(value) ? null : value;
    }

    /** Snapshot of a failed comparison. Values are rendered after the message argument. */
    public record AssertionFailure(String source, String left, Object first, String right, Object second) {}

    /** Keep unmatched UTF-16 halves visible when a failed comparison is printed
     * to UTF-8. An ordinary string, including supplementary characters, passes
     * through unchanged. Other errors and normal program output are untouched. */
    @NonNull public static String comparisonText(String text) {
        StringBuilder out = null;
        int start = 0;
        for (int i = 0; i < text.length();) {
            int point = text.codePointAt(i);
            if (point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE) {
                if (out == null) out = new StringBuilder(text.length());
                out.append(text, start, i).append("\\u").append(Integer.toHexString(point));
                start = i + 1;
            }
            i += Character.charCount(point);
        }
        return out == null ? text : out.append(text, start, text.length()).toString();
    }

    public static void checkAssertion(AssertionFailure failure, String message) {
        if (failure == null) return;
        StringBuilder text = new StringBuilder("assertion failed");
        if (message != null) text.append(": ").append(message);
        if (failure.source != null) text.append(message == null ? ": " : "\n  condition: ").append(failure.source);
        if (failure.left != null) text.append("\n  ").append(failure.left).append(" = ").append(str(failure.first));
        if (failure.right != null) text.append("\n  ").append(failure.right).append(" = ").append(str(failure.second));
        throw new SprigError(comparisonText(text.toString()));
    }

    public static void assertTrue(boolean condition) {
        if (!condition) {
            throw new SprigError("assertion failed");
        }
    }

    public static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new SprigError("assertion failed: " + message);
        }
    }

    /**
     * {@code in} helpers. Arguments are evaluated left-to-right, so the element
     * expression runs before the container expression exactly as written. A
     * list is searched with {@code ==}, as {@link SprigList#indexOf} searches.
     */
    public static boolean listContains(Object element, SprigList<?> list) {
        return list.contains(element);
    }

    public static boolean mapContainsKey(Object key, SprigMap<?, ?> map) {
        return map.containsKeyObject(key);
    }

    public static boolean stringContains(String needle, String haystack) {
        return StringOps.contains(haystack, needle);
    }

    /**
     * Deep structural equality used by Sprig {@code ==} on reference values:
     * IEEE equality for two Floats or two Float32s (NaN equals nothing, -0.0
     * equals 0.0), identity and then equals for everything else.
     */
    public static boolean equalsValue(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() == y.doubleValue();
        if (a instanceof Float x && b instanceof Float y) return x.floatValue() == y.floatValue();
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equals(b);
    }

    // Ordering on a Comparable type parameter, with the same meaning as the
    // operator on the concrete type: IEEE comparison for Float/Float32 (false
    // with NaN, -0.0 equal to 0.0), natural order for Int, Int32, Decimal,
    // BigInt and String. The checker admits no other argument types.

    public static boolean lessThan(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() < y.doubleValue();
        if (a instanceof Float x && b instanceof Float y) return x.floatValue() < y.floatValue();
        return compareOrdered(a, b) < 0;
    }

    public static boolean lessOrEqual(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() <= y.doubleValue();
        if (a instanceof Float x && b instanceof Float y) return x.floatValue() <= y.floatValue();
        return compareOrdered(a, b) <= 0;
    }

    public static boolean greaterThan(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() > y.doubleValue();
        if (a instanceof Float x && b instanceof Float y) return x.floatValue() > y.floatValue();
        return compareOrdered(a, b) > 0;
    }

    public static boolean greaterOrEqual(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() >= y.doubleValue();
        if (a instanceof Float x && b instanceof Float y) return x.floatValue() >= y.floatValue();
        return compareOrdered(a, b) >= 0;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareOrdered(Object a, Object b) {
        return ((Comparable) a).compareTo(b);
    }

    /** Hash consistent with Sprig's numeric equality, including signed zero. */
    public static int hashValue(Object value) {
        if (value instanceof Double d && d == 0.0d) return Double.hashCode(0.0d);
        if (value instanceof Float f && f == 0.0f) return Float.hashCode(0.0f);
        return value == null ? 0 : value.hashCode();
    }
}
