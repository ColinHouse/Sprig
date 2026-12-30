package sprig.compiler.sem;

import sprig.compiler.ast.Module;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;
import sprig.compiler.types.FunctionType;
import sprig.compiler.types.NativeType;
import sprig.compiler.types.Type;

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
        String invalid = StructuralTypes.invalidKey(key);
        if (invalid != null) return StructuralTypes.problem(key, invalid, module, span);
        String path = StructuralTypes.floatingPart(key);
        if (path == null) return null;
        String message = key == NativeType.FLOAT || key == NativeType.FLOAT32
                ? FLOAT_MAP_KEY
                : key.display() + " cannot be a Map key: " + path + " has no stable key equality";
        return Diagnostic.error(Codes.NUM_CONVERSION, Phase.TYPE, message, module.uri, span)
                .withHint(FLOAT_MAP_KEY_HINT);
    }
}
