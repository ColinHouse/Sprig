package sprig.runtime.test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.StringJoiner;
import sprig.runtime.SprigList;

/** Small, deterministic domains. Every shrink strictly descends in its own domain. */
public abstract class Samples {
    abstract Object draw(int slot, SplittableRandom random);
    abstract List<Object> smaller(Object value);
    abstract String source(Object value);

    /** Number of fixed examples. Zero means the domain also draws random values. */
    int fixedCount() { return 0; }

    public static Samples integer(boolean narrow) {
        return new Samples() {
            final long[] edges = {0, 1, -1, 2, -2, narrow ? Integer.MAX_VALUE : Long.MAX_VALUE,
                    narrow ? Integer.MIN_VALUE : Long.MIN_VALUE, 127, 128, 255, -128};
            private Object box(long n) {
                if (narrow) return Integer.valueOf((int)n);
                return Long.valueOf(n);
            }
            Object draw(int slot, SplittableRandom random) {
                if (slot < edges.length) return box(edges[slot]);
                return box(slot % 2 == 0 ? random.nextInt(-256, 257) : random.nextLong());
            }
            List<Object> smaller(Object value) {
                long n = ((Number)value).longValue();
                List<Object> out = new ArrayList<>();
                // Try zero, then successively smaller steps towards zero. Using
                // division instead of abs also works for the most negative Int.
                if (n != 0) out.add(box(0));
                for (long step = n / 2; step != 0; step /= 2) out.add(box(n - step));
                return out;
            }
            String source(Object value) { return value.toString(); }
        };
    }

    public static Samples choices(Object[] values, String[] literals) {
        return new Samples() {
            int fixedCount() { return values.length; }
            Object draw(int slot, SplittableRandom random) { return values[slot % values.length]; }
            List<Object> smaller(Object value) {
                List<Object> out = new ArrayList<>();
                for (Object item : values) {
                    if (item.equals(value)) break;
                    out.add(item);
                }
                return out;
            }
            String source(Object value) {
                for (int i = 0; i < values.length; i++) if (values[i].equals(value)) return literals[i];
                throw new IllegalArgumentException("Value outside the generated domain");
            }
        };
    }

    public static Samples bool() {
        return choices(new Boolean[] {false, true}, new String[] {"false", "true"});
    }

    public static Samples text() {
        String[] strings = {"", "a", " ", "0", "A", "aa", "茶", "🌱", "\n", "\"", "\\", "001", " a "};
        return choices(strings, java.util.Arrays.stream(strings).map(Samples::literal).toArray(String[]::new));
    }

    static String literal(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\\', '"' -> out.append('\\').append(c);
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < text.length()
                            && Character.isLowSurrogate(text.charAt(i + 1))) out.append(c).append(text.charAt(++i));
                    else if (Character.isISOControl(c) || Character.isSurrogate(c))
                        out.append("\\u{").append(Integer.toHexString(c)).append('}');
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    public static Samples nullable(Samples base) {
        return new Samples() {
            int fixedCount() { return base.fixedCount() == 0 ? 0 : base.fixedCount() + 1; }
            Object draw(int slot, SplittableRandom random) {
                return slot == 0 ? null : base.draw(slot - 1, random);
            }
            List<Object> smaller(Object value) {
                List<Object> out = new ArrayList<>();
                if (value != null) {
                    out.add(null);
                    out.addAll(base.smaller(value));
                }
                return out;
            }
            String source(Object value) { return value == null ? "null" : base.source(value); }
        };
    }

    public static Samples lists(Samples element) {
        return new Samples() {
            Object draw(int slot, SplittableRandom random) {
                List<Object> values = new ArrayList<>();
                for (int i = 0; i < slot % 6; i++) {
                    int which = slot <= 2 ? 0 : random.nextInt(Math.max(16, element.fixedCount()));
                    values.add(element.draw(which, random));
                }
                return new SprigList<>(values);
            }
            List<Object> smaller(Object value) {
                List<Object> values = new ArrayList<>();
                for (Object item : (SprigList<?>)value) values.add(item);
                List<Object> out = new ArrayList<>();
                if (values.size() > 1) out.add(SprigList.empty());
                for (int i = 0; i < values.size(); i++) {
                    List<Object> shorter = new ArrayList<>(values);
                    shorter.remove(i);
                    out.add(new SprigList<>(shorter));
                }
                for (int i = 0; i < values.size(); i++) {
                    for (Object replacement : element.smaller(values.get(i))) {
                        List<Object> copy = new ArrayList<>(values);
                        copy.set(i, replacement);
                        out.add(new SprigList<>(copy));
                    }
                }
                return out;
            }
            String source(Object value) {
                StringJoiner items = new StringJoiner(", ", "[", "]");
                for (Object item : (SprigList<?>)value) items.add(element.source(item));
                return items.toString();
            }
        };
    }
}
