package sprig.compiler.tooling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON for CLI input and the language server. Retain object order and reject ambiguous input. */
public final class JsonReader {
    private JsonReader() {}

    /** Valid token outside the SDK numeric range. Inference leaves it as json.Value. */
    public record LargeNumber() {}

    public static final class ParseException extends IllegalArgumentException {
        ParseException(String message) {
            super(message);
        }
    }

    public static Object parse(String text) {
        Reader reader = new Reader(text);
        reader.skipSpace();
        Object value = reader.value();
        reader.skipSpace();
        if (reader.pos != text.length()) {
            throw new ParseException("Unexpected text after JSON value at " + reader.pos);
        }
        return value;
    }

    private static final class Reader {
        private final String text;
        private int pos;
        private int depth;

        Reader(String text) {
            this.text = text;
        }

        void skipSpace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        Object value() {
            if (++depth > 129) throw new ParseException("JSON exceeds 128 nested containers");
            try {
                return readValue();
            } finally {
                depth--;
            }
        }

        private Object readValue() {
            if (pos >= text.length()) {
                throw new ParseException("Unexpected end of JSON");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private Object literal(String word, Object value) {
            if (!text.startsWith(word, pos)) {
                throw new ParseException("Invalid JSON literal at " + pos);
            }
            pos += word.length();
            return value;
        }

        private Map<String, Object> object() {
            Map<String, Object> out = new LinkedHashMap<>();
            pos++;
            skipSpace();
            if (peek() == '}') {
                pos++;
                return out;
            }
            while (true) {
                skipSpace();
                if (peek() != '"') {
                    throw new ParseException("Expected an object key at " + pos);
                }
                String key = string();
                skipSpace();
                expect(':');
                skipSpace();
                if (out.containsKey(key)) throw new ParseException("Duplicate JSON member at " + pos);
                out.put(key, value());
                skipSpace();
                char next = next();
                if (next == '}') {
                    return out;
                }
                if (next != ',') {
                    throw new ParseException("Expected ',' or '}' at " + (pos - 1));
                }
            }
        }

        private List<Object> array() {
            List<Object> out = new ArrayList<>();
            pos++;
            skipSpace();
            if (peek() == ']') {
                pos++;
                return out;
            }
            while (true) {
                skipSpace();
                out.add(value());
                skipSpace();
                char next = next();
                if (next == ']') {
                    return out;
                }
                if (next != ',') {
                    throw new ParseException("Expected ',' or ']' at " + (pos - 1));
                }
            }
        }

        private String string() {
            pos++;
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    String value = out.toString();
                    if (value.codePoints().anyMatch(cp -> cp >= 0xd800 && cp <= 0xdfff)) {
                        throw new ParseException("Unpaired surrogate at " + pos);
                    }
                    return value;
                }
                if (c < 0x20) throw new ParseException("Control character in JSON string at " + pos);
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char escape = next();
                switch (escape) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > text.length()) {
                            throw new ParseException("Truncated \\u escape at " + pos);
                        }
                        for (int i = pos; i < pos + 4; i++) {
                            char digit = text.charAt(i);
                            if (digit > 127 || Character.digit(digit, 16) < 0) {
                                throw new ParseException("Invalid Unicode escape at " + pos);
                            }
                        }
                        try {
                            out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        } catch (NumberFormatException e) {
                            throw new ParseException("Invalid \\u escape at " + pos);
                        }
                        pos += 4;
                    }
                    default -> throw new ParseException("Invalid escape at " + (pos - 1));
                }
            }
        }

        private void digits() {
            int start = pos;
            while (peek() >= '0' && peek() <= '9') pos++;
            if (pos == start) throw new ParseException("Expected a decimal digit at " + pos);
        }

        private Object number() {
            int start = pos;
            if (peek() == '-') pos++;
            if (peek() == '0') pos++;
            else digits();
            boolean integral = true;
            if (peek() == '.') {
                pos++;
                digits();
                integral = false;
            }
            if (peek() == 'e' || peek() == 'E') {
                pos++;
                if (peek() == '+' || peek() == '-') pos++;
                digits();
                integral = false;
            }
            String token = text.substring(start, pos);
            if (integral) {
                try {
                    return Long.parseLong(token);
                } catch (NumberFormatException outsideInt) {
                    return new LargeNumber();
                }
            }
            double number = Double.parseDouble(token);
            return Double.isFinite(number) ? number : new LargeNumber();
        }

        private char peek() {
            return pos < text.length() ? text.charAt(pos) : '\0';
        }

        private char next() {
            if (pos >= text.length()) {
                throw new ParseException("Unexpected end of JSON");
            }
            return text.charAt(pos++);
        }

        private void expect(char c) {
            if (next() != c) {
                throw new ParseException("Expected '" + c + "' at " + (pos - 1));
            }
        }
    }
}
