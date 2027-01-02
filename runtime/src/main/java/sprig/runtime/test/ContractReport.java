package sprig.runtime.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Properties;
import sprig.runtime.ContractViolation;
import sprig.runtime.SprigList;

/** Linked only by test programs. Ordinary launchers never pass argument values here. */
public final class ContractReport {
    private ContractReport() {}

    public static ContractViolation describe(ContractViolation error, String[] names, Object[] inputs,
                                             boolean hasResult, Object result) {
        Map<String, String> data = error.details;
        data.put("function", error.function);
        data.put("clause", error.clause);
        data.put("expression", error.expression);
        data.put("location", error.location);
        for (int i = 0; i < Math.min(16, inputs.length); i++) data.put("input." + names[i], show(inputs[i]));
        if (inputs.length > 16) data.put("omitted", Integer.toString(inputs.length - 16));
        if (hasResult) data.put("result", show(result));
        return error;
    }

    // Do not call toString on user or host objects, or traverse an arbitrary graph.
    private static String show(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) {
            int end = text.offsetByCodePoints(0, Math.min(80, text.codePointCount(0, Math.min(text.length(), 160))));
            return Samples.literal(text.substring(0, end)) + (end < text.length() ? "…" : "");
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Double
                || value instanceof Float || value instanceof Boolean) return value.toString();
        if (value instanceof Enum<?> choice) return choice.name();
        if (value != null && value.getClass() == SprigList.class) return "<List size=" + ((SprigList<?>)value).size() + ">";
        return "<object>";
    }

    /** A private file per JVM avoids mixing structured data with user stdout and stderr. */
    public static void write(Map<String, String> data) {
        Properties fields = new Properties();
        fields.putAll(data);
        Path file = Path.of(HostTest.tempDir()).getParent().resolve("contract.properties");
        try (var out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
            fields.store(out, null);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write contract report", e);
        }
    }
}
