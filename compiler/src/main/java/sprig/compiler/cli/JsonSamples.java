package sprig.compiler.cli;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import sprig.compiler.cli.CodecSource.Field;
import sprig.compiler.cli.CodecSource.Value;
import sprig.compiler.parser.SprigLexer;

/** Infer only what the examples establish. Retain ambiguous values as exact JSON. */
final class JsonSamples {
    private static final Set<String> RESERVED = reserved();
    private final Set<String> names = new HashSet<>();
    private final CodecSource output = new CodecSource(null);
    private final List<String> unresolved = new ArrayList<>();

    private static Set<String> reserved() {
        Set<String> names = new HashSet<>(List.of("Int", "Int32", "Float", "Float32", "String", "Decimal", "BigInt", "Bytes",
                "List", "Map", "MutableList", "MutableMap", "Error", "Data", "Bool", "Unit", "Bytes", "json",
                "codec", "priv", "with", "range", "print", "assert", "toString", "hashCode", "equals"));
        for (int i = 1; i <= SprigLexer.VOCABULARY.getMaxTokenType(); i++) {
            String literal = SprigLexer.VOCABULARY.getLiteralName(i);
            if (literal != null) names.add(literal.substring(1, literal.length() - 1));
        }
        return Set.copyOf(names);
    }

    List<String> unresolved() { return List.copyOf(unresolved); }

    String generate(String root, List<Object> samples) {
        if (root == null || !root.matches("[A-Za-z][A-Za-z0-9_]*") || RESERVED.contains(root)) {
            throw new IllegalArgumentException("Give --name a Sprig class name, e.g. --name Repo");
        }
        if (samples.isEmpty() || samples.stream().anyMatch(v -> !(v instanceof Map<?, ?>))) {
            throw new IllegalArgumentException("Each sample must be a JSON object");
        }
        names.add(CodecSource.snake(root));
        model(root, samples, "$");
        return output.render();
    }

    private static String fresh(String name, Set<String> used) {
        if (RESERVED.contains(name)) name += "_";
        String candidate = name;
        int suffix = 2;
        while (!used.add(candidate)) candidate = name + "_" + suffix++;
        return candidate;
    }

    private String className(String field) {
        StringBuilder name = new StringBuilder();
        for (String part : field.split("_")) {
            if (!part.isEmpty()) name.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (name.isEmpty() || !Character.isLetter(name.charAt(0))) name.insert(0, "Item");
        String first = name.toString();
        String next = first;
        int n = 2;
        while (RESERVED.contains(next) || !names.add(CodecSource.snake(next))) next = first + n++;
        return next;
    }

    private void model(String name, List<Object> objects, String path) {
        Set<String> keys = new LinkedHashSet<>();
        for (Object item : objects) {
            for (Object key : ((Map<?, ?>) item).keySet()) keys.add((String) key);
        }
        Set<String> used = new HashSet<>();
        List<Field> fields = new ArrayList<>();
        for (String key : keys) {
            String safe = CodecSource.snake(key);
            if (safe.isEmpty()) safe = "field";
            if (Character.isDigit(safe.charAt(0))) safe = "field_" + safe;
            String field = fresh(safe, used);
            List<Object> values = new ArrayList<>();
            boolean missing = false;
            for (Object item : objects) {
                Map<?, ?> sample = (Map<?, ?>) item;
                if (!sample.containsKey(key)) missing = true;
                values.add(sample.get(key));
            }
            Value value = infer(field, values, path + "." + key);
            // T? alone cannot round-trip both omission and explicit JSON null.
            String present = missing ? fresh(field + "_present", used) : null;
            fields.add(new Field(key, field, value, present));
        }
        output.add(name, fields);
    }

    private Value infer(String field, List<Object> values, String path) {
        List<Object> present = values.stream().filter(java.util.Objects::nonNull).toList();
        boolean nullable = present.size() != values.size();
        if (!present.isEmpty()) {
            if (present.stream().allMatch(String.class::isInstance)) return new Value("String", null, nullable);
            if (present.stream().allMatch(Boolean.class::isInstance)) return new Value("Bool", null, nullable);
            if (present.stream().allMatch(Long.class::isInstance)) return new Value("Int", null, nullable);
            if (present.stream().allMatch(Number.class::isInstance)) return new Value("Float", null, nullable);
            if (present.stream().allMatch(Map.class::isInstance)) {
                String type = className(field);
                model(type, present, path);
                return new Value(type, null, nullable);
            }
            if (present.stream().allMatch(List.class::isInstance)) {
                List<Object> items = new ArrayList<>();
                for (Object v : present) items.addAll((List<?>) v);
                return new Value("List", infer(field, items, path + "[]"), nullable);
            }
        }
        unresolved.add(path);
        return new Value("json.Value", null, nullable);
    }
}
