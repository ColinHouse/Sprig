package sprig.compiler.sem;

import java.util.Set;
import sprig.compiler.ast.Expr;
import sprig.compiler.ast.Stmt;

/** Syntactic observations with resolved built-ins. No general effect inference. */
final class ContractRules {
    private ContractRules() {}

    private static final Set<String> QUERIES = Set.of(
            "List.size", "List.isEmpty", "List.contains", "List.indexOf", "List.get",
            "Map.size", "Map.isEmpty", "Map.get", "Map.containsKey", "Bytes.length", "Bytes.byte_at",
            "String.length", "String.isEmpty", "String.startsWith", "String.endsWith", "String.contains",
            "String.charAt", "String.codeAt", "String.trim", "String.indexOf", "String.lastIndexOf",
            "String.toIntOrNull", "String.toFloatOrNull", "Int.divTrunc", "Int32.divTrunc", "Int32.toInt",
            "Float.isFinite", "Float.isNaN", "Float.isInfinite", "Float.approxEqual",
            "Float32.isFinite", "Float32.isNaN", "Float32.isInfinite", "Float32.toFloat");

    static boolean observation(Expr value) {
        if (value == null) return true; // incomplete syntax, already diagnosed
        if (value.rewritten != null) return observation(value.rewritten);
        if (value instanceof Expr.Name || value instanceof Expr.IntLit || value instanceof Expr.FloatLit
                || value instanceof Expr.StringLit || value instanceof Expr.BoolLit || value instanceof Expr.NullLit) return true;
        if (value instanceof Expr.Unary u) return observation(u.operand);
        if (value instanceof Expr.Binary b) return observation(b.left) && observation(b.right);
        if (value instanceof Expr.FieldAccess field)
            return (field.resolved == null || field.resolved.kind != ResolvedField.Kind.JAVA_FIELD)
                    && observation(field.receiver);
        if (value instanceof Expr.Index index) return observation(index.receiver) && observation(index.index);
        if (value instanceof Expr.Subscript s)
            return observation(s.base) && observation(s.index != null ? s.index : s.resolvedIndex);
        if (value instanceof Expr.Call call)
            return call.resolved != null && call.resolved.kind == ResolvedCall.Kind.BUILTIN_METHOD
                    && call.resolved.builtinId != null && QUERIES.contains(call.resolved.builtinId)
                    && observation(call.callee) && call.args.stream().allMatch(arg -> observation(arg.value));
        if (value instanceof Expr.If choice)
            return choice.conditions.stream().allMatch(ContractRules::observation)
                    && choice.values.stream().allMatch(ContractRules::observation) && observation(choice.elseValue);
        if (value instanceof Expr.Match match)
            return observation(match.cases.scrutinee) && match.cases.branches.stream()
                    .allMatch(b -> observation(((Stmt.ExprStmt)b.body.get(0)).expr));
        if (value instanceof Expr.ListLit list) return list.items.stream().allMatch(ContractRules::observation);
        if (value instanceof Expr.MapLit map)
            return map.keys.stream().allMatch(ContractRules::observation) && map.values.stream().allMatch(ContractRules::observation);
        return false;
    }
}
