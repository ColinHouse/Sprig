package sprig.compiler.ast;

import java.util.List;
import sprig.compiler.ast.Decl;
import sprig.compiler.sem.ResolvedCall;
import sprig.compiler.sem.ResolvedField;
import sprig.compiler.sem.Symbol;
import sprig.compiler.diag.Span;
import sprig.compiler.types.Type;

/** Expressions. The checker stores the static {@link #type} on every node. */
public abstract class Expr extends Node {
    public Type type;
    /**
     * A function reference ({@code inc}, {@code module.f}, {@code obj.method}, {@code print})
     * used as a value is checked and generated as this lambda, built by the checker.
     */
    public Expr rewritten;

    public static final class IntLit extends Expr {
        public final java.math.BigInteger value;
        public final String sourceText;

        /**
         * The token may be hexadecimal ({@code 0xFF}) and may hold digit
         * separators ({@code 1_000}); {@code sourceText} is its value in plain
         * decimal digits, which is what the checker and its messages read.
         */
        public IntLit(String token) {
            String digits = token.replace("_", "");
            this.value = digits.startsWith("0x") || digits.startsWith("0X")
                    ? new java.math.BigInteger(digits.substring(2), 16) : new java.math.BigInteger(digits);
            this.sourceText = this.value.toString();
        }
    }

    public static final class FloatLit extends Expr {
        public final double value;
        public final String sourceText;

        /** The token may hold digit separators ({@code 1_000.5}); {@code sourceText} is without them. */
        public FloatLit(String token) {
            this.sourceText = token.replace("_", "");
            this.value = Double.parseDouble(this.sourceText);
        }
    }

    public static final class StringLit extends Expr {
        public final String value;

        public StringLit(String value) {
            this.value = value;
        }
    }

    public static final class BoolLit extends Expr {
        public final boolean value;

        public BoolLit(boolean value) {
            this.value = value;
        }
    }

    public static final class NullLit extends Expr {
    }

    /** A bare identifier resolved to a local, parameter, field or top-level name. */
    public static final class Name extends Expr {
        public final String name;
        public Symbol symbol;

        public Name(String name) {
            this.name = name;
        }
    }

    /** {@code receiver.name}; also covers module members and {@code Type.Case}. */
    public static final class FieldAccess extends Expr {
        public final Expr receiver;
        public final String name;
        public ResolvedField resolved;
        /** The member name after the dot; span covers the whole postfix chain. */
        public Span nameSpan;

        public FieldAccess(Expr receiver, String name) {
            this.receiver = receiver;
            this.name = name;
        }
    }

    public static final class Arg {
        public final String name; // null for positional
        public final Expr value;
        public Span nameSpan;

        public Arg(String name, Expr value) {
            this.name = name;
            this.value = value;
        }
    }

    public static final class Call extends Expr {
        public final Expr callee;
        public final List<Arg> args;
        public ResolvedCall resolved;

        public Call(Expr callee, List<Arg> args) {
            this.callee = callee;
            this.args = List.copyOf(args);
        }

        public boolean hasNamedArgs() {
            for (Arg arg : args) {
                if (arg.name != null) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasPositionalArgs() {
            for (Arg arg : args) {
                if (arg.name == null) {
                    return true;
                }
            }
            return false;
        }
    }

    public static final class Index extends Expr {
        public final Expr receiver;
        public final Expr index;

        public Index(Expr receiver, Expr index) {
            this.receiver = receiver;
            this.index = index;
        }
    }

    /**
     * v0.8 postfix bracket with an ambiguous payload. Exactly one of
     * {@link #index} and {@link #typeArgs} is set: type arguments when the
     * bracket parsed as type references, an expression otherwise. The checker
     * decides from symbol kinds whether the whole form is an indexing
     * operation or a generic type application, so {@code values[index]} keeps
     * indexing while {@code Box[Int].Some(...)} is a generic use.
     */
    public static final class Subscript extends Expr {
        public final Expr base;
        public final Expr index;
        public final List<TypeRef> typeArgs;
        /** Set by the checker when the type-argument payload is really indexing. */
        public Expr resolvedIndex;
        /** Set by the checker when this is a generic type application. */
        public Type applicationType;

        public Subscript(Expr base, Expr index, List<TypeRef> typeArgs) {
            this.base = base;
            this.index = index;
            this.typeArgs = typeArgs == null ? null : List.copyOf(typeArgs);
        }
    }

    public static final class Unary extends Expr {
        public final String op; // "-", "+", "not"
        public final Expr operand;

        public Unary(String op, Expr operand) {
            this.op = op;
            this.operand = operand;
        }
    }

    /** Binary and comparison operators (including {@code and}, {@code or}, {@code in}). */
    public static final class Binary extends Expr {
        public final String op;
        public final Expr left;
        public final Expr right;
        public boolean stringConcat;
        public boolean valueEquality; // use equals() instead of ==
        public Type comparisonType; // null-safe scalar equality target decided by the checker
        public boolean genericOrdering; // < <= > >= on a Comparable type parameter

        public Binary(String op, Expr left, Expr right) {
            this.op = op;
            this.left = left;
            this.right = right;
        }
    }

    public static final class ListLit extends Expr {
        public final List<Expr> items;
        public boolean mutable;

        public ListLit(List<Expr> items) {
            this.items = List.copyOf(items);
        }
    }

    public static final class MapLit extends Expr {
        public final List<Expr> keys;
        public final List<Expr> values;
        public boolean mutable;

        public MapLit(List<Expr> keys, List<Expr> values) {
            this.keys = List.copyOf(keys);
            this.values = List.copyOf(values);
        }
    }

    /** Expression branches use the same resolved case/binder plan as statement match.
     * Each body contains exactly one ExprStmt, enforced by the grammar/builder. */
    public static final class Match extends Expr {
        public final Stmt.Match cases;
        public Match(Stmt.Match cases) { this.cases = cases; }
    }

    /**
     * {@code if c: a elif d: b else: e} used as a value. The conditions are
     * tested in source order and exactly one branch value is evaluated; the
     * grammar requires the else branch, so every path produces a value.
     * {@code values.get(i)} is the value chosen when {@code conditions.get(i)}
     * is the first true condition.
     */
    public static final class If extends Expr {
        /** The if condition, then each elif condition. */
        public final List<Expr> conditions;
        /** One value per condition, in the same order. */
        public final List<Expr> values;
        /**
         * The else branch's value, or null when the source has no else branch.
         * The front end reports that as a syntax error but keeps the if
         * expression, so the editor still resolves and types the rest of the
         * program while the else is being written; no code is generated.
         */
        public final Expr elseValue;

        public If(List<Expr> conditions, List<Expr> values, Expr elseValue) {
            if (conditions.isEmpty() || conditions.size() != values.size()) {
                throw new IllegalArgumentException("an if expression has one value per condition");
            }
            this.conditions = List.copyOf(conditions);
            this.values = List.copyOf(values);
            this.elseValue = elseValue;
        }
    }

    public static final class Lambda extends Expr {
        public final List<Decl.Param> params;
        public final Expr body;
        /**
         * For a method reference whose receiver is not an immutable name: the
         * receiver expression, evaluated once when the value is created and
         * bound to {@link #receiverSymbol}, which the body reads.
         */
        public Expr boundReceiver;
        public Symbol receiverSymbol;

        public Lambda(List<Decl.Param> params, Expr body) {
            this.params = List.copyOf(params);
            this.body = body;
        }

        public boolean needsContext() {
            return params.stream().anyMatch(param -> param.contextual);
        }
    }
}
