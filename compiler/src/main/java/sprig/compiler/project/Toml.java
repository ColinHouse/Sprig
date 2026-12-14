package sprig.compiler.project;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.IdentityHashMap;

/**
 * Minimal, deliberately strict TOML subset used by {@code sprig.toml}:
 * {@code [table]}, {@code [[array-of-table]]}, {@code key = "string"} and
 * {@code key = ["a", "b"]}. Comments start with {@code #}. A string holds the
 * escapes {@code \"}, {@code \\}, {@code \n}, {@code \r} and {@code \t}, and
 * its value is the text they stand for. Anything else is a manifest error;
 * Sprig does not guess at unsupported TOML.
 */
public final class Toml {
    /** Thrown with a 1-based line number for user-facing diagnostics. */
    public static final class TomlException extends RuntimeException {
        public final int line;

        public TomlException(String message, int line) {
            super(message);
            this.line = line;
        }
    }

    private final Map<String, String> scalars = new LinkedHashMap<>();
    private final Set<String> bareRootScalars = new LinkedHashSet<>();
    private final Map<String, List<String>> arrays = new LinkedHashMap<>();
    private final Map<String, List<String>> scopedArrays = new LinkedHashMap<>();
    private final Map<String, List<Map<String, String>>> tables = new LinkedHashMap<>();
    private final Map<String, List<Map<String, String>>> tableArrays = new LinkedHashMap<>();
    private final Map<Map<String, String>, Map<String, Integer>> fieldLines = new IdentityHashMap<>();
    private final Map<Map<String, String>, Integer> headerLines = new IdentityHashMap<>();
    private String currentTable = "";
    private Map<String, String> currentEntry;
    private boolean allowBareValues;

    private Toml() {
    }

    public static Toml parse(List<String> lines) {
        return parse(lines, false);
    }

    /** Generated files such as sprig.lock may use bare numbers/booleans. */
    public static Toml parse(List<String> lines, boolean allowBareValues) {
        Toml toml = new Toml();
        toml.allowBareValues = allowBareValues;
        for (int i = 0; i < lines.size(); i++) {
            toml.line(lines.get(i), i + 1);
        }
        return toml;
    }

    private void line(String raw, int lineNumber) {
        String line = stripComment(raw).trim();
        if (line.isEmpty()) {
            return;
        }
        if (line.startsWith("[[") && line.endsWith("]]")) {
            String name = line.substring(2, line.length() - 2).trim();
            requireName(name, lineNumber);
            if (!allowBareValues && !Set.of("bin", "dependency", "jvm", "registry", "release").contains(name)) {
                throw new TomlException("Unknown array table '" + name + "'", lineNumber);
            }
            currentTable = name;
            currentEntry = new LinkedHashMap<>();
            tableArrays.computeIfAbsent(name, key -> new ArrayList<>()).add(currentEntry);
            headerLines.put(currentEntry, lineNumber);
            return;
        }
        if (line.startsWith("[") && line.endsWith("]")) {
            String name = line.substring(1, line.length() - 1).trim();
            requireName(name, lineNumber);
            if (!allowBareValues) {
                // project: a manifest; package and registry: a registry index file.
                if (!Set.of("project", "package", "registry").contains(name)) {
                    throw new TomlException("Unknown table '" + name + "'", lineNumber);
                }
                if (tables.containsKey(name)) {
                    throw new TomlException("Duplicate table '" + name + "'", lineNumber);
                }
            }
            currentTable = name;
            currentEntry = null;
            Map<String, String> table = new LinkedHashMap<>();
            tables.computeIfAbsent(name, key -> new ArrayList<>()).add(table);
            headerLines.put(table, lineNumber);
            return;
        }
        int equals = line.indexOf('=');
        if (equals < 0) {
            throw new TomlException("Expected 'key = value'", lineNumber);
        }
        String key = line.substring(0, equals).trim();
        String value = line.substring(equals + 1).trim();
        if (key.isEmpty()) {
            throw new TomlException("Missing key before '='", lineNumber);
        }
        if (!allowBareValues) {
            Set<String> allowed = switch (currentTable) {
                case "" -> currentEntry == null ? Set.of("exports") : Set.of();
                case "project" -> Set.of("name", "version", "language", "source", "entry", "exports", "license");
                case "bin" -> Set.of("name", "entry");
                case "dependency" -> Set.of("name", "path", "git", "branch", "tag", "rev", "subdir");
                case "jvm" -> Set.of("group", "artifact", "version");
                // [[registry]] in a manifest; [registry] names a registry index file.
                case "registry" -> currentEntry != null ? Set.of("name", "path", "url", "branch", "subdir")
                        : Set.of("name", "description", "strict", "moved_to", "moved_to_subdir");
                // A registry index entry: packages/NAME.toml.
                case "package" -> Set.of("name", "description", "git", "subdir", "license", "owners");
                case "release" -> Set.of("version", "tag", "branch", "rev", "yanked", "reason");
                default -> Set.of();
            };
            if (!allowed.contains(key)) {
                throw new TomlException("Unknown key '" + key + "' in '"
                        + currentTable + "'", lineNumber);
            }
        }
        boolean topLevel = currentEntry == null && currentTable.isEmpty();
        if (value.startsWith("[")) {
            List<String> parsedArray = parseArray(value, lineNumber);
            if (currentEntry == null) {
                if (topLevel) {
                    if (!allowBareValues && (arrays.containsKey(key) || scalars.containsKey(key))) {
                        throw new TomlException("Duplicate key '" + key + "'", lineNumber);
                    }
                    arrays.put(key, parsedArray);
                } else {
                    scopedArrays.put(currentTable + "." + key, parsedArray);
                }
            }
            record(key, null, lineNumber);
            return;
        }
        String parsedValue = parseString(value, lineNumber);
        if (topLevel) {
            if (!allowBareValues && (scalars.containsKey(key) || arrays.containsKey(key))) {
                throw new TomlException("Duplicate key '" + key + "'", lineNumber);
            }
            scalars.put(key, parsedValue);
            if (allowBareValues && !value.startsWith("\"")) bareRootScalars.add(key);
        }
        record(key, parsedValue, lineNumber);
    }

    private void record(String key, String value, int lineNumber) {
        if (currentEntry != null) {
            if (currentEntry.containsKey(key)) {
                throw new TomlException("Duplicate key '" + key + "'", lineNumber);
            }
            currentEntry.put(key, value == null ? "" : value);
            fieldLines.computeIfAbsent(currentEntry, ignored -> new LinkedHashMap<>()).put(key, lineNumber);
        } else if (!currentTable.isEmpty()) {
            Map<String, String> table = last(tables.get(currentTable));
            if (table.containsKey(key)) {
                throw new TomlException("Duplicate key '" + key + "'", lineNumber);
            }
            table.put(key, value == null ? "" : value);
            fieldLines.computeIfAbsent(table, ignored -> new LinkedHashMap<>()).put(key, lineNumber);
        }
    }

    private static void requireName(String name, int lineNumber) {
        if (name.isEmpty() || !name.matches("[A-Za-z0-9_.-]+")) {
            throw new TomlException("Invalid table name '" + name + "'", lineNumber);
        }
    }

    private static List<String> parseArray(String value, int lineNumber) {
        if (!value.endsWith("]")) {
            throw new TomlException("Unterminated array", lineNumber);
        }
        String body = value.substring(1, value.length() - 1).trim();
        List<String> items = new ArrayList<>();
        if (body.isEmpty()) {
            return items;
        }
        int index = 0;
        while (index < body.length()) {
            while (index < body.length() && body.charAt(index) == ' ') {
                index++;
            }
            if (index >= body.length()) {
                break;
            }
            if (body.charAt(index) != '"') {
                throw new TomlException("Array items must be quoted strings", lineNumber);
            }
            StringBuilder item = new StringBuilder();
            index = readString(body, index, item, "Unterminated string in array", lineNumber);
            items.add(item.toString());
            while (index < body.length() && body.charAt(index) == ' ') {
                index++;
            }
            if (index < body.length()) {
                if (body.charAt(index) != ',') {
                    throw new TomlException("Expected ',' between array items", lineNumber);
                }
                index++;
                int probe = index;
                while (probe < body.length() && body.charAt(probe) == ' ') {
                    probe++;
                }
                if (probe >= body.length()) {
                    break;
                }
                if (body.charAt(probe) == ',') {
                    throw new TomlException("Empty array item", lineNumber);
                }
                index = probe;
            }
        }
        return items;
    }

    private String parseString(String value, int lineNumber) {
        if (value.startsWith("\"")) {
            StringBuilder text = new StringBuilder();
            int end = readString(value, 0, text, "Unterminated string", lineNumber);
            if (end != value.length()) {
                throw new TomlException("Unexpected text after the closing quote of a string value", lineNumber);
            }
            return text.toString();
        }
        if (allowBareValues && value.matches("[A-Za-z0-9_.+-]+")) {
            return value;
        }
        throw new TomlException("Values must be quoted strings in sprig.toml", lineNumber);
    }

    /**
     * Reads the quoted string whose opening quote is at {@code start} into
     * {@code out}, escapes replaced by the characters they stand for, and
     * returns the index after its closing quote. The writers (the lock, a
     * registry entry, {@code sprig init} and {@code sprig add}) write the same
     * escapes, so a value read is the value that was written.
     */
    private static int readString(String text, int start, StringBuilder out, String unterminated, int lineNumber) {
        int index = start + 1;
        while (index < text.length()) {
            char c = text.charAt(index);
            if (c == '"') {
                return index + 1;
            }
            if (c != '\\') {
                out.append(c);
                index++;
                continue;
            }
            if (index + 1 >= text.length()) {
                break;
            }
            char escaped = text.charAt(index + 1);
            switch (escaped) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                default -> throw new TomlException("Unsupported escape '\\" + escaped
                        + "' in a string value; write \\\\ for a backslash (a path may use / instead)", lineNumber);
            }
            index += 2;
        }
        throw new TomlException(unterminated, lineNumber);
    }

    /** The line without its comment. A '#' inside a string is text, and an escaped quote does not end the string. */
    private static String stripComment(String line) {
        boolean inString = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inString && c == '\\') {
                i++;
            } else if (c == '"') {
                inString = !inString;
            } else if (c == '#' && !inString) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static Map<String, String> last(List<Map<String, String>> list) {
        return list.get(list.size() - 1);
    }

    // ---- typed accessors -------------------------------------------------

    /** Keys at the document root, useful for strict small TOML contracts. */
    public Set<String> rootKeys() {
        Set<String> keys = new LinkedHashSet<>(scalars.keySet());
        keys.addAll(arrays.keySet());
        return Set.copyOf(keys);
    }

    public boolean hasTables() {
        return !tables.isEmpty() || !tableArrays.isEmpty();
    }

    /** Names of the singleton tables declared in the document, in order. */
    public Set<String> tableNames() {
        return Set.copyOf(tables.keySet());
    }

    public boolean rootScalarIsBare(String key) {
        return bareRootScalars.contains(key);
    }

    public String scalar(String table, String key) {
        if (table.isEmpty()) {
            return scalars.get(key);
        }
        List<Map<String, String>> list = tables.get(table);
        if (list == null || list.isEmpty()) {
            return null;
        }
        return last(list).get(key);
    }

    public List<String> array(String key) {
        List<String> value = arrays.get(key);
        return value == null ? List.of() : value;
    }

    /** Array value declared inside {@code [table]}. */
    public List<String> array(String table, String key) {
        List<String> value = scopedArrays.get(table + "." + key);
        return value == null ? List.of() : value;
    }

    public List<Map<String, String>> entries(String table) {
        List<Map<String, String>> value = tableArrays.get(table);
        return value == null ? List.of() : value;
    }

    public Map<String, String> table(String table) {
        List<Map<String, String>> list = tables.get(table);
        return list == null || list.isEmpty() ? Map.of() : last(list);
    }

    public Map<String, List<Map<String, String>>> tableArrays() {
        return tableArrays;
    }

    /** 1-based source line for a field in an array-table entry, or its header if absent. */
    public int entryLine(String table, int entryIndex, String key) {
        List<Map<String, String>> entries = tableArrays.get(table);
        if (entries == null || entryIndex < 0 || entryIndex >= entries.size()) return 1;
        Map<String, String> entry = entries.get(entryIndex);
        return fieldLines.getOrDefault(entry, Map.of()).getOrDefault(key,
                headerLines.getOrDefault(entry, 1));
    }

    /** 1-based line of the last declared field among the supplied names. */
    public int lastEntryLine(String table, int entryIndex, Set<String> keys) {
        List<Map<String, String>> entries = tableArrays.get(table);
        if (entries == null || entryIndex < 0 || entryIndex >= entries.size()) return 1;
        Map<String, String> entry = entries.get(entryIndex);
        int line = headerLines.getOrDefault(entry, 1);
        for (Map.Entry<String, Integer> field : fieldLines.getOrDefault(entry, Map.of()).entrySet()) {
            if (keys.contains(field.getKey())) line = field.getValue();
        }
        return line;
    }

    /** 1-based source line for a field in a singleton table, or its header if absent. */
    public int tableLine(String table, String key) {
        List<Map<String, String>> entries = tables.get(table);
        if (entries == null || entries.isEmpty()) return 1;
        Map<String, String> entry = last(entries);
        return fieldLines.getOrDefault(entry, Map.of()).getOrDefault(key,
                headerLines.getOrDefault(entry, 1));
    }
}
