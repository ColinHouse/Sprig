package sprig.compiler.front;

/**
 * The escapes of a string literal: {@code \"}, {@code \\}, {@code \n},
 * {@code \r}, {@code \t} and {@code \}{@code u{...}}, which names one Unicode
 * scalar value with one to six hexadecimal digits.
 */
final class StringEscapes {
    private StringEscapes() {
    }

    /**
     * An escape the language does not have: where it starts and ends in the
     * literal's text, and what to say about it.
     */
    record Problem(int start, int end, String message, String hint) {
    }

    private static final String SCALARS =
            "\\u{...} names one Unicode scalar value: 0 to D7FF, or E000 to 10FFFF.";
    private static final String ESCAPES =
            "A string has the escapes \\\" \\\\ \\n \\r \\t and \\u{...} (a code point in hexadecimal).";

    /** The first escape of a quoted literal that the language does not have, or null. */
    static Problem firstProblem(String quoted) {
        int close = quoted.length() - 1;
        for (int i = 1; i < close; i++) {
            if (quoted.charAt(i) != '\\') {
                continue;
            }
            int next = quoted.codePointAt(i + 1);
            if (next == '"' || next == '\\' || next == 'n' || next == 'r' || next == 't') {
                i++;
                continue;
            }
            if (next == 'u' && quoted.charAt(i + 2) == '{') {
                int brace = quoted.indexOf('}', i + 3);
                if (brace < 0) {
                    return new Problem(i, i + 3, "Unicode escape without a closing '}' in a string literal",
                            "Write \\u{...} with one to six hexadecimal digits between the braces, for example '\\u{1F600}'.");
                }
                String escape = quoted.substring(i, brace + 1);
                String digits = quoted.substring(i + 3, brace);
                if (!isHex(digits) || digits.length() > 6) {
                    return new Problem(i, brace + 1, "Malformed Unicode escape '" + escape + "' in a string literal",
                            "Between the braces go one to six hexadecimal digits, for example '\\u{1F600}'.");
                }
                int value = Integer.parseInt(digits, 16);
                if (value > Character.MAX_CODE_POINT) {
                    return new Problem(i, brace + 1,
                            "'" + escape + "' is past the last Unicode code point, 10FFFF", SCALARS);
                }
                if (value >= Character.MIN_SURROGATE && value <= Character.MAX_SURROGATE) {
                    return new Problem(i, brace + 1,
                            "'" + escape + "' names a surrogate, which is half of a character", SCALARS);
                }
                i = brace;
                continue;
            }
            return unknown(quoted, i, next, close);
        }
        return null;
    }

    /**
     * The Unicode scalar value that the digits of a {@code u{...}} escape name.
     * A literal with an escape that names none has been reported and its text
     * is never used, so those digits give the replacement character.
     */
    static int scalar(String digits) {
        if (!isHex(digits) || digits.length() > 6) {
            return 0xFFFD;
        }
        int value = Integer.parseInt(digits, 16);
        boolean surrogate = value >= Character.MIN_SURROGATE && value <= Character.MAX_SURROGATE;
        return value > Character.MAX_CODE_POINT || surrogate ? 0xFFFD : value;
    }

    private static Problem unknown(String quoted, int start, int next, int close) {
        int end = start + 1 + Character.charCount(next);
        String hint;
        if (next == 'u' || next == 'x' || next == 'U') {
            // A and \x41 as Java, C or Python write them, and Python's \U0001F600.
            int wanted = next == 'u' ? 4 : next == 'x' ? 2 : 8;
            int digitsEnd = end;
            while (digitsEnd < close && digitsEnd - end < wanted && Character.digit(quoted.charAt(digitsEnd), 16) >= 0) {
                digitsEnd++;
            }
            if (digitsEnd - end == wanted) {
                String digits = quoted.substring(end, digitsEnd);
                if (next == 'U') {
                    digits = digits.replaceFirst("^0+(?=.)", "");
                }
                end = digitsEnd;
                hint = "Write '\\u{" + digits + "}': a Unicode escape puts the code point between braces, "
                        + "one to six hexadecimal digits.";
            } else {
                hint = "For a character by its code point, write \\u{...} with one to six hexadecimal digits, "
                        + "for example '\\u{1F600}'; for a backslash itself, write '\\\\'.";
            }
        } else if (controlEscape(next) != null) {
            hint = "Write '" + controlEscape(next) + "': a character without an escape of its own "
                    + "is written by its code point.";
        } else if (!Character.isLetterOrDigit(next)) {
            hint = (next == '\'' ? "A single quote" : "'" + Character.toString(next) + "'")
                    + " needs no backslash in a string: write it alone. " + ESCAPES;
        } else {
            hint = ESCAPES + " For a backslash itself, write '\\\\'.";
        }
        return new Problem(start, end,
                "Unknown escape '" + quoted.substring(start, end) + "' in a string literal", hint);
    }

    /** What C writes as one letter after the backslash, as a code point escape. */
    private static String controlEscape(int next) {
        return switch (next) {
            case '0' -> "\\u{0}";
            case 'a' -> "\\u{7}";
            case 'b' -> "\\u{8}";
            case 'v' -> "\\u{B}";
            case 'f' -> "\\u{C}";
            case 'e' -> "\\u{1B}";
            default -> null;
        };
    }

    private static boolean isHex(String digits) {
        if (digits.isEmpty()) {
            return false;
        }
        for (int i = 0; i < digits.length(); i++) {
            if (digits.charAt(i) > 127 || Character.digit(digits.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }
}
