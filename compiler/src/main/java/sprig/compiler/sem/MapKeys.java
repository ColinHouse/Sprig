package sprig.compiler.sem;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;
import sprig.compiler.types.FunctionType;
import sprig.compiler.types.ListType;
import sprig.compiler.types.MapType;
import sprig.compiler.types.NativeType;
import sprig.compiler.types.Type;
import sprig.compiler.types.TypeParameterType;
import sprig.compiler.types.VariantCaseType;
import sprig.compiler.types.VariantType;

/** Apply the same equality rules to written, inferred and instantiated keys. */
final class MapKeys {
    private MapKeys() {}

    /** The hint for a Float or Float32 map key that a map literal gives it. */
    private static final String FLOAT_MAP_KEY_HINT = "Use an explicit quantized Int key or Decimal key.";

    /** The hint for a function-valued Map key, written or inferred. */
    private static final String FUNCTION_MAP_KEY_HINT =
            "Use a String, Int, enum or variant key, or key the map by a value the function computes.";

    /** Why Float and Float32 are not Map keys; the same words wherever the rule is applied. */
    private static final String FLOAT_MAP_KEY =
            "Float and Float32 cannot be Map keys: NaN and signed zero have no stable key equality";

    /** Why function values are not Map keys; the same words wherever the rule is applied. */
    private static final String FUNCTION_MAP_KEY =
            "Function values cannot be Map keys: a Map key needs equality, and function values cannot be compared";

    static Diagnostic problem(Type type, Module module, Span span) {
        Type key = type.nonNull();
        if (key instanceof FunctionType) {
            return Diagnostic.error(Codes.TYPE_OPERAND, Phase.TYPE, FUNCTION_MAP_KEY,
                    module.uri, span).withHint(FUNCTION_MAP_KEY_HINT);
        }
        String path = floatingPart(key);
        if (path == null) return null;
        String message = key == NativeType.FLOAT || key == NativeType.FLOAT32
                ? FLOAT_MAP_KEY
                : key.display() + " cannot be a Map key: " + path + " has no stable key equality";
        return Diagnostic.error(Codes.NUM_CONVERSION, Phase.TYPE, message, module.uri, span)
                .withHint(FLOAT_MAP_KEY_HINT);
    }

    /** Which arguments carry a float, not their potentially unbounded concrete types. */
    private record State(Decl.VariantDecl variant, Set<String> floating) {}

    static String floatingPart(Type type) {
        return trace(type, Map.of(), new HashSet<>());
    }

    private static String trace(Type type, Map<String, String> parameters, Set<State> seen) {
        if (type == null) return null; // unresolved declaration
        Type base = type.nonNull();
        if (base == NativeType.FLOAT || base == NativeType.FLOAT32) return base.display();
        if (base instanceof TypeParameterType parameter) return parameters.get(parameter.name);
        if (base instanceof ListType list) return via("list element", trace(list.element, parameters, seen));
        if (base instanceof MapType map) {
            String key = trace(map.key, parameters, seen);
            if (key != null) return via("map key", key);
            return via("map value", trace(map.value, parameters, seen));
        }
        if (base instanceof VariantType variant) {
            return variant(variant.decl, variant.args, parameters, seen);
        }
        if (base instanceof VariantCaseType branch) {
            return variant(branch.variant, branch.variantArgs, parameters, seen);
        }
        // Sprig classes compare by identity, so their fields do not participate.
        return null;
    }

    private static String variant(Decl.VariantDecl decl, List<Type> args, Map<String, String> outer,
                                  Set<State> seen) {
        // An unused parameter does not affect equality. Carry its path only
        // into fields that use it. Recursion may reorder parameters or grow
        // them (Chain[B, List[A]]), but there are finitely many such sets.
        Map<String, String> fields = new HashMap<>();
        for (int i = 0; i < Math.min(decl.typeParams.size(), args.size()); i++) {
            String path = trace(args.get(i), outer, seen);
            if (path != null) fields.put(decl.typeParams.get(i), path);
        }
        State state = new State(decl, Set.copyOf(fields.keySet()));
        if (!seen.add(state)) return null;
        try {
            for (Decl.VariantCase branch : decl.cases) {
                for (Decl.Field field : branch.fields) {
                    String path = trace(field.type, fields, seen);
                    if (path != null) return via(decl.name + "." + branch.name + "." + field.name, path);
                }
            }
            return null;
        } finally {
            seen.remove(state);
        }
    }

    private static String via(String step, String path) {
        return path == null ? null : step + " -> " + path;
    }
}
