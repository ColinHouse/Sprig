package sprig.runtime;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Ordinary Sprig String position semantics operate on Unicode code points, not
 * JVM UTF-16 code units and not grapheme clusters. A textual element is a
 * one-code-point {@link String}; Sprig has no Char type.
 *
 * <p>A JVM string is indexed by UTF-16 unit, so finding code point {@code i}
 * means counting from the start whenever the text may hold a surrogate pair.
 * When the code-point count equals the UTF-16 length, the text has no
 * surrogate pair: every code point is in the Basic Multilingual Plane (Latin,
 * CJK and most scripts) and is one {@code char}, so code-point index {@code i}
 * is char offset {@code i}. Counting is itself linear for text outside
 * Latin-1. Reuse recent counts by string identity. For text with pairs,
 * each cached offset spans 64 code points, so later accesses scan at
 * most 63 code points while the index is live.
 */
public final class StringOps {
    private StringOps() {}

    /**
     * Strings shorter than this many chars are counted directly and never
     * cached: counting them is cheap, and leaving them out keeps a long text's
     * entry in place while a loop also asks for a short separator's or
     * element's length.
     */
    private static final int CACHED_LENGTH = 32;

    /** The one-character strings of U+0000 to U+007F, shared instead of allocated per element. */
    private static final String[] ASCII = new String[128];

    static {
        for (char c = 0; c < ASCII.length; c++) {
            ASCII[c] = String.valueOf(c).intern();
        }
    }

    // Fast path for ordinary single-unit text. As before, at most one
    // long text is kept alive by the runtime.
    private static volatile String lastSimple;

    // Each thread can alternate between texts with pairs. This cache holds
    // no string or offset array strongly between calls, even on pooled
    // threads. A miss (including after GC) just recounts the string.
    private static final int CAPACITY = 4;
    private static final int STRIDE = 64;
    private static final ThreadLocal<ArrayList<WeakReference<Counted>>> RECENT =
            ThreadLocal.withInitial(() -> new ArrayList<>(CAPACITY));

    private static Counted find(String text) {
        var entries = RECENT.get();
        for (int i = 0; i < entries.size(); i++) {
            Counted entry = entries.get(i).get();
            if (entry != null && entry.text == text) return entry;
        }
        return null;
    }

    private static final class Counted {
        final String text;
        final int codePoints;
        private int[] offsets;
        private boolean sought;

        Counted(String text, int count) {
            this.text = text;
            this.codePoints = count;
        }

        int offset(int index) {
            // A length query, a short prefix or a single seek needs no array.
            if (!sought) {
                sought = true;
                return text.offsetByCodePoints(0, index);
            }
            if (offsets == null) {
                offsets = new int[codePoints / STRIDE + 1];
                for (int i = 1; i < offsets.length; i++) {
                    offsets[i] = text.offsetByCodePoints(offsets[i - 1], STRIDE);
                }
            }
            return text.offsetByCodePoints(offsets[index / STRIDE], index % STRIDE);
        }
    }

    private static int count(String value) {
        int length = value.length();
        if (length < CACHED_LENGTH) return value.codePointCount(0, length);
        if (lastSimple == value) return length;
        Counted hit = find(value);
        if (hit != null) return hit.codePoints;
        int count = value.codePointCount(0, length);
        if (count == length) {
            lastSimple = value;
        } else {
            var entries = RECENT.get();
            if (entries.size() == CAPACITY) entries.removeFirst();
            entries.add(new WeakReference<>(new Counted(value, count)));
        }
        return count;
    }

    public static long length(String value) {
        return count(value);
    }

    public static String elementAt(String value, int index) {
        int count = count(value);
        checkIndex(index, count);
        if (count == value.length()) {
            return element(value.charAt(index));
        }
        return element(value.codePointAt(offset(value, count, index)));
    }

    public static long codePointAt(String value, int index) {
        int count = count(value);
        checkIndex(index, count);
        if (count == value.length()) {
            return value.charAt(index);
        }
        return value.codePointAt(offset(value, count, index));
    }

    public static String substring(String value, int start) {
        int count = count(value);
        if (start < 0 || start > count) {
            throw new StringIndexOutOfBoundsException(
                    "index " + start + ", code point length " + count);
        }
        return value.substring(offset(value, count, start));
    }

    public static String substring(String value, int start, int end) {
        int count = count(value);
        if (start < 0 || end > count || start > end) {
            throw new StringIndexOutOfBoundsException(
                    "begin " + start + ", end " + end + ", code point length " + count);
        }
        return value.substring(offset(value, count, start), offset(value, count, end));
    }

    public static long indexOf(String value, String needle) {
        int offset = find(value, needle, 0);
        return offset < 0 ? -1L : codePointIndex(value, offset);
    }

    /** Code-point index of the last occurrence of {@code needle}, or -1. */
    public static long lastIndexOf(String value, String needle) {
        int offset = value.lastIndexOf(needle);
        if (offset >= 0 && canTear(needle)) {
            while (offset >= 0 && tears(value, offset, needle.length())) {
                offset = offset == 0 ? -1 : value.lastIndexOf(needle, offset - 1);
            }
        }
        return offset < 0 ? -1L : codePointIndex(value, offset);
    }

    public static boolean contains(String value, String needle) {
        return find(value, needle, 0) >= 0;
    }

    public static boolean startsWith(String value, String prefix) {
        return value.startsWith(prefix) && !insidePair(value, prefix.length());
    }

    public static boolean endsWith(String value, String suffix) {
        return value.endsWith(suffix) && !insidePair(value, value.length() - suffix.length());
    }

    /** Every occurrence of the target replaced, left to right; an empty target stands between code points and at both ends. */
    public static String replace(String value, String target, String replacement) {
        if (target.isEmpty()) {
            if (value.codePointCount(0, value.length()) == value.length()) {
                return value.replace(target, replacement);
            }
            StringBuilder out = new StringBuilder(value.length() + replacement.length() * (value.length() + 1));
            out.append(replacement);
            for (int offset = 0; offset < value.length();) {
                int codePoint = value.codePointAt(offset);
                out.appendCodePoint(codePoint).append(replacement);
                offset += Character.charCount(codePoint);
            }
            return out.toString();
        }
        if (!canTear(target)) {
            return value.replace(target, replacement);
        }
        int at = find(value, target, 0);
        if (at < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        int copied = 0;
        while (at >= 0) {
            out.append(value, copied, at).append(replacement);
            copied = at + target.length();
            at = find(value, target, copied);
        }
        return out.append(value, copied, value.length()).toString();
    }

    /** The pieces between occurrences of a separator that is not empty; empty pieces are kept. */
    static List<String> split(String value, String separator) {
        List<String> pieces = new ArrayList<>();
        int start = 0;
        for (int at = find(value, separator, 0); at >= 0; at = find(value, separator, start)) {
            pieces.add(value.substring(start, at));
            start = at + separator.length();
        }
        pieces.add(value.substring(start));
        return pieces;
    }

    /*
     * Searching. Text is a sequence of code points, so an occurrence begins
     * and ends between code points of the text it is found in. Java's own
     * search compares UTF-16 code units and would also find half of a
     * surrogate pair: a lone low surrogate inside U+1F600, at an offset that
     * is no code point index. That can only happen to a needle that itself
     * begins with a low surrogate or ends with a high one, so every other
     * needle takes Java's answer as it is.
     */

    /** UTF-16 offset of the first occurrence at or after {@code from}, or -1. */
    private static int find(String value, String needle, int from) {
        int offset = value.indexOf(needle, from);
        if (offset >= 0 && canTear(needle)) {
            while (offset >= 0 && tears(value, offset, needle.length())) {
                offset = value.indexOf(needle, offset + 1);
            }
        }
        return offset;
    }

    private static boolean canTear(String needle) {
        return !needle.isEmpty() && (Character.isLowSurrogate(needle.charAt(0))
                || Character.isHighSurrogate(needle.charAt(needle.length() - 1)));
    }

    /** Whether an occurrence of that length at the offset begins or ends inside a surrogate pair of the value. */
    private static boolean tears(String value, int offset, int length) {
        return insidePair(value, offset) || insidePair(value, offset + length);
    }

    /** Whether the code units on both sides of the offset are the two halves of one code point. */
    private static boolean insidePair(String value, int offset) {
        return offset > 0 && offset < value.length()
                && Character.isHighSurrogate(value.charAt(offset - 1))
                && Character.isLowSurrogate(value.charAt(offset));
    }

    /** One {@link String} per Unicode code point, in order. */
    public static Iterable<String> codePoints(String value) {
        return () -> new CodePointIterator(value);
    }

    /** A one-code-point string; ASCII ones come from the shared table. */
    private static String element(int codePoint) {
        return codePoint < ASCII.length ? ASCII[codePoint] : Character.toString(codePoint);
    }

    private static void checkIndex(int index, int count) {
        if (index < 0 || index >= count) {
            throw new StringIndexOutOfBoundsException(
                    "index " + index + ", code point length " + count);
        }
    }

    /** The char offset of code point {@code index}, already checked against {@code count}. */
    private static int offset(String value, int count, int index) {
        if (count == value.length()) return index;
        if (index == count) return value.length();
        if (index >= STRIDE) {
            Counted entry = find(value);
            if (entry != null) return entry.offset(index);
        }
        return value.offsetByCodePoints(0, index);
    }

    /**
     * The code-point index of a char offset found by a search. A search
     * records nothing: counting the whole string would cost more than counting
     * up to the match, so only an entry already there is used.
     */
    private static long codePointIndex(String value, int offset) {
        if (lastSimple == value) return offset;
        return value.codePointCount(0, offset);
    }

    /** Walks the string once: one code point per step, no stream and no int[] per element. */
    private static final class CodePointIterator implements Iterator<String> {
        private final String text;
        private int offset;

        CodePointIterator(String text) {
            this.text = text;
        }

        @Override
        public boolean hasNext() {
            return offset < text.length();
        }

        @Override
        public String next() {
            int at = offset;
            if (at >= text.length()) {
                throw new NoSuchElementException();
            }
            int codePoint = text.codePointAt(at);
            offset = at + Character.charCount(codePoint);
            return element(codePoint);
        }
    }
}
