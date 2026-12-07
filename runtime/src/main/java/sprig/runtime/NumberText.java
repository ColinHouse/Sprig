package sprig.runtime;

/**
 * The text of a number: one rule for every conversion from text
 * ({@code toInt}, {@code toFloat}, {@code Decimal.parse}, {@code BigInt.parse}
 * and their {@code OrNull} twins).
 *
 * <p>Integer text is an optional sign and ASCII digits. Decimal text may hold
 * one {@code .} among its digits and an exponent after them. Java's own
 * parsers accept more than that: digits of every script, a type suffix
 * ({@code 1.5f}), a hexadecimal form ({@code 0x1p3}), {@code NaN} and
 * {@code Infinity}. Text that a user typed or a file held is data, not Java
 * source, so none of those is a number here.
 */
final class NumberText {
    private NumberText() {
    }

    /** An optional {@code +} or {@code -}, then one or more ASCII digits. */
    static boolean isInteger(String text) {
        int start = afterSign(text);
        return start < text.length() && afterDigits(text, start) == text.length();
    }

    /**
     * An optional sign, then ASCII digits with at most one {@code .} among
     * them, then optionally an exponent: {@code e} or {@code E}, an optional
     * sign, digits. The digits may all stand on one side of the point
     * ({@code 5.} and {@code .5}, as spreadsheets and other programs write
     * them), but there is at least one.
     */
    static boolean isDecimal(String text) {
        int start = afterSign(text);
        int at = afterDigits(text, start);
        int digits = at - start;
        if (at < text.length() && text.charAt(at) == '.') {
            int fraction = afterDigits(text, at + 1);
            digits += fraction - (at + 1);
            at = fraction;
        }
        if (digits == 0) {
            return false;
        }
        if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
            int exponent = afterSign(text, at + 1);
            int end = afterDigits(text, exponent);
            if (end == exponent) {
                return false;
            }
            at = end;
        }
        return at == text.length();
    }

    private static int afterSign(String text) {
        return afterSign(text, 0);
    }

    private static int afterSign(String text, int from) {
        return from < text.length() && (text.charAt(from) == '+' || text.charAt(from) == '-') ? from + 1 : from;
    }

    private static int afterDigits(String text, int from) {
        int at = from;
        while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
            at++;
        }
        return at;
    }
}
