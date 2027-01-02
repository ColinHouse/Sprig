package sprig.compiler.proof;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import sprig.compiler.ast.Decl;
import sprig.compiler.types.ClassType;
import sprig.compiler.types.EnumType;
import sprig.compiler.types.NativeType;
import sprig.compiler.types.Type;

import static java.math.BigInteger.ONE;
import static java.math.BigInteger.ZERO;

/** Flatten only constructible products of local scalar values. The same
 * column order drives the domain, certificate and executable witness. */
final class Inputs {
    static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
    static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private final Map<String, Type> types = new LinkedHashMap<>();
    private final Map<String, Linear> variables = new LinkedHashMap<>();
    private final Decl.Func function;

    Inputs(Decl.Func function) {
        this.function = function;
        scalar(function.returnType);
        for (var param : function.params) {
            if (param.defaultExpr != null) throw unsupported("default arguments");
            if (param.type instanceof ClassType c) {
                var d = c.decl;
                if (d.isGeneric() || d.contract || d.superclass != null || d.modulePrivate
                        || d.symbol.module != function.symbol.module || d.privateConstructor())
                    throw unsupported(c.display());
                for (var field : d.fields) {
                    if (field.mutable) throw unsupported("mutable field " + field.name);
                    add(param.name + "." + field.name, field.type);
                }
            } else add(param.name, param.type);
        }
        int i = 0;
        for (String name : types.keySet()) variables.put(name, Linear.unit(size() + 1, i++));
    }

    private void add(String name, Type type) {
        scalar(type);
        types.put(name, type);
        if (types.size() > 16) throw new Budget.Limit("unknown", "More than 16 input columns");
    }

    void scalar(Type type) {
        if (type == NativeType.INT || type == NativeType.BOOL) return;
        if (type instanceof EnumType e && !e.decl.modulePrivate && !e.decl.cases.isEmpty()
                && e.decl.symbol.module.path.equals(function.symbol.module.path)) return;
        throw unsupported(type == null ? "untyped expression" : type.display());
    }

    static Budget.Limit unsupported(String operation) {
        return new Budget.Limit("unsupported", "Outside the proof subset: " + operation);
    }

    int size() { return types.size(); }
    List<String> columns() { return List.copyOf(types.keySet()); }
    Linear variable(String name) {
        Linear result = variables.get(name);
        if (result == null) throw unsupported(name);
        return result;
    }

    List<Linear> bounds() {
        var rows = new ArrayList<Linear>();
        types.forEach((name, type) -> {
            Linear v = variable(name);
            BigInteger min = type == NativeType.INT ? MIN : ZERO;
            BigInteger max = type instanceof EnumType e ? BigInteger.valueOf(e.decl.cases.size() - 1L)
                    : type == NativeType.INT ? MAX : ONE;
            rows.add(Linear.constant(size(), min).subtract(v));
            rows.add(v.subtract(Linear.constant(size(), max)));
        });
        return rows;
    }

    Map<String, String> render(List<BigInteger> witness) {
        Map<String, String> values = new LinkedHashMap<>();
        int i = 0;
        for (var entry : types.entrySet()) {
            Type type = entry.getValue();
            BigInteger n = witness.get(i++);
            values.put(entry.getKey(), type instanceof EnumType e ? e.decl.name + "." + e.decl.cases.get(n.intValueExact())
                    : type == NativeType.BOOL ? Boolean.toString(n.equals(ONE)) : n.toString());
        }
        Map<String, String> args = new LinkedHashMap<>();
        for (var param : function.params) {
            if (param.type instanceof ClassType c) {
                var fields = c.decl.fields.stream().map(f -> f.name + "=" + values.get(param.name + "." + f.name)).toList();
                args.put(param.name, c.decl.name + "(" + String.join(", ", fields) + ")");
            } else args.put(param.name, values.get(param.name));
        }
        return args;
    }
}
