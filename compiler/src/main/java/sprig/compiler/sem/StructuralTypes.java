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
import sprig.compiler.types.ClassType;
import sprig.compiler.types.FunctionType;
import sprig.compiler.types.JavaType;
import sprig.compiler.types.ListType;
import sprig.compiler.types.MapType;
import sprig.compiler.types.NativeType;
import sprig.compiler.types.Type;
import sprig.compiler.types.TypeParameterType;
import sprig.compiler.types.VariantCaseType;
import sprig.compiler.types.VariantType;

/** Check a structural type, preserving a witness path even through recursive generic fields. */
final class StructuralTypes {
    private StructuralTypes() {}

    private enum Rule { FLOAT, NON_DATA }
    private record State(Decl decl, Set<String> affected) {}

    static String floatingPart(Type type) {
        return trace(type, Rule.FLOAT, Map.of(), new HashSet<>());
    }

    static String nonDataPart(Type type) {
        return trace(type, Rule.NON_DATA, Map.of(), new HashSet<>());
    }

    static String invalidKey(Type type) {
        Type base = type.nonNull();
        if (base instanceof ListType list) return via("list element", invalidKey(list.element));
        if (base instanceof MapType map) {
            String key = invalidKey(map.key);
            return key != null ? via("map key", key) : via("map value", invalidKey(map.value));
        }
        // A plain class is a stable identity key. Data and variant values
        // compare their payloads, so they need data throughout.
        if (base instanceof ClassType c && c.decl.data != null
                || base instanceof VariantType || base instanceof VariantCaseType) return nonDataPart(type);
        return null;
    }

    static Diagnostic problem(Type type, String path, Module module, Span span) {
        return Diagnostic.error(Codes.CONFORM_DATA, Phase.TYPE,
                type.display() + " needs immutable data here: " + path, module.uri, span)
                .withHint("Use immutable type arguments, such as List[Int] instead of MutableList[Int].");
    }

    private static String trace(Type type, Rule rule, Map<String, String> parameters, Set<State> seen) {
        if (type == null) return null; // a declaration has not been resolved yet
        Type base = type.nonNull();
        if (rule == Rule.FLOAT && (base == NativeType.FLOAT || base == NativeType.FLOAT32)) return base.display();
        if (base instanceof TypeParameterType parameter) return parameters.get(parameter.name);
        if (base instanceof ListType list) {
            if (rule == Rule.NON_DATA && list.mutable) return list.display();
            return via("list element", trace(list.element, rule, parameters, seen));
        }
        if (base instanceof MapType map) {
            if (rule == Rule.NON_DATA && map.mutable) return map.display();
            String key = trace(map.key, rule, parameters, seen);
            if (key != null) return via("map key", key);
            return via("map value", trace(map.value, rule, parameters, seen));
        }
        if (base instanceof VariantType variant) return aggregate(variant.decl, variant.args, rule, parameters, seen);
        if (base instanceof VariantCaseType branch) return aggregate(branch.variant, branch.variantArgs, rule, parameters, seen);
        if (base instanceof ClassType c && c.decl.data != null) return aggregate(c.decl, c.args, rule, parameters, seen);
        if (rule == Rule.NON_DATA && (base instanceof ClassType || base instanceof JavaType
                || base instanceof FunctionType)) return base.display();
        return null;
    }

    private static String aggregate(Decl decl, List<Type> args, Rule rule, Map<String, String> outer,
                                    Set<State> seen) {
        // Recursive references may permute parameters or grow their types
        // indefinitely. Whether each slot carries a witness is a finite state.
        Map<String, String> fields = new HashMap<>();
        for (int i = 0; i < Math.min(decl.typeParams.size(), args.size()); i++) {
            String path = trace(args.get(i), rule, outer, seen);
            if (path != null) {
                String name = decl.typeParams.get(i);
                if (rule == Rule.NON_DATA && decl instanceof Decl.ClassDecl) return via(decl.name + "[" + name + "]", path);
                fields.put(name, path);
            }
        }
        State state = new State(decl, Set.copyOf(fields.keySet()));
        if (!seen.add(state)) return null;
        try {
            if (decl instanceof Decl.ClassDecl c) return fields(c.name, c.fields, rule, fields, seen);
            for (Decl.VariantCase branch : ((Decl.VariantDecl) decl).cases) {
                String path = fields(decl.name + "." + branch.name, branch.fields, rule, fields, seen);
                if (path != null) return path;
            }
            return null;
        } finally {
            seen.remove(state);
        }
    }

    private static String fields(String name, List<Decl.Field> declarations, Rule rule,
                                 Map<String, String> parameters, Set<State> seen) {
        for (Decl.Field field : declarations) {
            String path = trace(field.type, rule, parameters, seen);
            if (path != null) return via(name + "." + field.name, path);
        }
        return null;
    }

    private static String via(String step, String path) {
        return path == null ? null : step + " -> " + path;
    }
}
