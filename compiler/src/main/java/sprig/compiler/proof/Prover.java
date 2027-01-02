package sprig.compiler.proof;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Expr;
import sprig.compiler.ast.Stmt;
import sprig.compiler.diag.Span;
import sprig.compiler.sem.ResolvedField;
import sprig.compiler.sem.Symbol;
import sprig.compiler.types.NativeType;

import static java.math.BigInteger.ONE;
import static java.math.BigInteger.ZERO;
import static sprig.compiler.proof.Inputs.unsupported;

/**
 * Symbolic execution of a typed, loop-free function. Every live path has a
 * checked integer witness. Only a checked contradiction can remove a branch.
 * Execution stops at the first unsupported operation or inconclusive query.
 */
public final class Prover {
    public static final String MODEL = "sprig-linear-int64-v1";
    public static final int TIMEOUT_MS = 10_000;

    public record Result(String status, String reason, Span span, String file, Map<String, String> inputs,
                         int checks, int returns, List<String> columns, List<Map<String, Object>> certificate) {}

    private record State(List<Linear> rows, List<BigInteger> witness, Map<Symbol, Linear> locals) {
        State bind(Symbol name, Linear value) {
            var updated = new HashMap<>(locals);
            updated.put(name, value);
            return new State(rows, witness, updated);
        }
    }
    private record Value(State state, Linear term) {}
    private record Fork(List<State> yes, List<State> no) {}

    private final Budget budget;
    private final boolean capture;
    private final List<Map<String, Object>> trace = new ArrayList<>();
    private final Decl.Func function;
    private final String source;
    private final String rules;
    private String file;
    private Span site;
    private Inputs inputs;
    private int checks;
    private int returns;
    private int traceCells;
    private Map<String, String> example = Map.of();

    private Prover(Decl.Func function, String source, String rules, int milliseconds, boolean capture) {
        this.function = function;
        this.source = source;
        this.rules = rules;
        this.file = source;
        this.site = function.nameSpan;
        this.budget = new Budget(milliseconds);
        this.capture = capture;
    }

    /**
     * For a baseline, function is the current implementation checked with the
     * old clauses. The new entry conditions must also accept every old caller.
     */
    public static Result check(Decl.Func function, String source, String baseline, Decl.Func current,
                               int milliseconds, boolean capture) {
        Prover p = new Prover(function, source, baseline == null ? source : baseline, milliseconds, capture);
        try {
            p.verify(current);
            p.budget.tick();
            return p.result("proved", "All reachable returns and checked operations satisfy the model");
        } catch (Budget.Limit stop) {
            return p.result(stop.status, stop.getMessage());
        }
    }

    private Result result(String status, String reason) {
        return new Result(status, reason, site, file, example, checks, returns,
                inputs == null ? List.of() : inputs.columns(), trace);
    }

    private void verify(Decl.Func current) {
        if (function.isGeneric() || function.rethrows || !function.throwsRefs.isEmpty())
            throw unsupported("generic or throwing function");
        inputs = new Inputs(function);
        inspect(function.body, 0);
        if (current != null) for (Stmt.Contract clause : current.contracts())
            if (!clause.post) inspect(clause.condition, 0);
        site = function.nameSpan;
        var initial = feasible(inputs.bounds(), "input domain", Map.of());
        if (initial == null) throw new Budget.Limit("vacuous", "No constructible inputs");
        List<State> paths = List.of(initial);
        file = rules;
        for (Stmt.Contract clause : function.contracts()) if (!clause.post) {
            paths = branch(paths, clause.condition).yes;
            if (paths.isEmpty()) {
                site = clause.span;
                throw new Budget.Limit("vacuous", "No input satisfies the entry conditions");
            }
        }
        file = source;
        if (current != null) {
            for (Stmt.Contract clause : current.contracts()) if (!clause.post)
                paths = require(paths, clause);
        }
        if (!block(paths, function.body).isEmpty() || returns == 0)
            throw unsupported("fallthrough without a value");
        site = function.nameSpan;
    }

    // Validate the whole declaration before discarding infeasible branches.
    // Otherwise adding a hidden call could silently widen the stated subset.
    private void inspect(List<Stmt> statements, int depth) {
        for (Stmt s : statements) {
            site = s.span;
            if (s instanceof Stmt.Pass) continue;
            if (s instanceof Stmt.Contract c) {
                file = rules;
                inspect(c.condition, depth);
                file = source;
            } else if (s instanceof Stmt.Return r && r.value != null) {
                inspect(r.value, depth);
            } else if (s instanceof Stmt.VarDecl v && !v.mutable) {
                inputs.scalar(v.symbol.type);
                inspect(v.init, depth);
            } else if (s instanceof Stmt.IfStmt cond) {
                inspect(cond.cond, depth);
                inspect(cond.thenBody, depth + 1);
                for (var elif : cond.elifs) {
                    inspect(elif.cond, depth);
                    inspect(elif.body, depth + 1);
                }
                if (cond.elseBody != null) inspect(cond.elseBody, depth + 1);
            } else throw unsupported(s.getClass().getSimpleName());
        }
    }

    private void inspect(Expr e, int depth) {
        budget.tick();
        site = e.span;
        if (depth > 96) throw new Budget.Limit("unknown", "Expression too deep");
        if (e.rewritten != null) throw unsupported("function reference");
        inputs.scalar(e.type);
        if (e instanceof Expr.IntLit || e instanceof Expr.BoolLit) return;
        if (e instanceof Expr.Name n) {
            if (n.symbol.kind == Symbol.Kind.LOCAL || n.symbol.kind == Symbol.Kind.PARAM) return;
            throw unsupported("non-local " + n.name);
        }
        if (e instanceof Expr.FieldAccess f && f.receiver instanceof Expr.Name receiver) {
            if (f.resolved.kind == ResolvedField.Kind.ENUM_CASE && receiver.symbol.kind == Symbol.Kind.ENUM) return;
            if (f.resolved.kind == ResolvedField.Kind.CLASS_FIELD && receiver.symbol.kind == Symbol.Kind.PARAM) {
                inputs.variable(receiver.name + "." + f.name);
                return;
            }
        }
        if (e instanceof Expr.Unary u && List.of("not", "+", "-").contains(u.op)) {
            inspect(u.operand, depth + 1);
        } else if (e instanceof Expr.Binary b) {
            switch (b.op) {
                case "+", "-", "==", "!=", "<", "<=", ">", ">=", "and", "or" -> {}
                case "*" -> {
                    if (!literal(b.left) && !literal(b.right)) throw unsupported("product without a literal factor");
                }
                default -> throw unsupported(b.op);
            }
            inspect(b.left, depth + 1);
            inspect(b.right, depth + 1);
        } else if (e instanceof Expr.If choice) {
            for (Expr condition : choice.conditions) inspect(condition, depth + 1);
            for (Expr value : choice.values) inspect(value, depth + 1);
            inspect(choice.elseValue, depth + 1);
        } else throw unsupported(e.getClass().getSimpleName());
    }

    private static boolean literal(Expr e) {
        return e instanceof Expr.IntLit || e instanceof Expr.Unary u && u.operand instanceof Expr.IntLit;
    }

    private List<State> require(List<State> paths, Stmt.Contract clause) {
        Fork test = branch(paths, clause.condition);
        if (!test.no.isEmpty()) {
            site = clause.span;
            fail(test.no.getFirst(), clause.keyword() + " " + clause.displayText());
        }
        return test.yes;
    }

    private void fail(State state, String reason) {
        example = inputs.render(state.witness);
        throw new Budget.Limit("counterexample", reason);
    }

    private State feasible(List<Linear> rows, String goal, Map<Symbol, Linear> locals) {
        if (++checks > 4096) throw new Budget.Limit("unknown", "Too many paths");
        Evidence answer = Linear.solve(rows, inputs.size(), budget);
        if (capture) {
            traceCells += (inputs.size() + 1) * rows.size() + answer.values().size();
            if (traceCells > 500_000) throw new Budget.Limit("unknown", "Certificate size limit reached");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("location", file + ":" + site.display());
            item.put("goal", goal);
            item.put("rows", rows.stream().map(r -> r.cells().stream().map(BigInteger::toString).toList()).toList());
            item.put(answer.feasible() ? "witness" : "multipliers",
                    answer.values().stream().map(BigInteger::toString).toList());
            trace.add(item);
        }
        return answer.feasible() ? new State(rows, answer.values(), locals) : null;
    }

    private State extend(State state, String goal, Linear... facts) {
        var rows = new ArrayList<>(state.rows);
        rows.addAll(List.of(facts));
        return feasible(rows, goal, state.locals);
    }

    // Statements consume the live paths in source order. A return discharges
    // its postconditions immediately and never reaches the next statement.
    private List<State> block(List<State> paths, List<Stmt> body) {
        for (Stmt stmt : body) {
            budget.tick();
            site = stmt.span;
            if (paths.isEmpty()) break;
            if (stmt instanceof Stmt.Contract || stmt instanceof Stmt.Pass) continue;
            var next = new ArrayList<State>();
            if (stmt instanceof Stmt.Return ret && ret.value != null) {
                for (State state : paths) for (Value value : eval(state, ret.value)) {
                    List<State> ends = List.of(function.resultSymbol == null ? value.state
                            : value.state.bind(function.resultSymbol, value.term));
                    file = rules;
                    for (Stmt.Contract clause : function.contracts()) if (clause.post) ends = require(ends, clause);
                    file = source;
                    returns += ends.size();
                }
            } else if (stmt instanceof Stmt.VarDecl local && !local.mutable) {
                for (State state : paths) for (Value value : eval(state, local.init))
                    next.add(value.state.bind(local.symbol, value.term));
            } else if (stmt instanceof Stmt.IfStmt test) {
                Fork fork = branch(paths, test.cond);
                next.addAll(block(fork.yes, test.thenBody));
                for (var elif : test.elifs) {
                    fork = branch(fork.no, elif.cond);
                    next.addAll(block(fork.yes, elif.body));
                }
                next.addAll(test.elseBody == null ? fork.no : block(fork.no, test.elseBody));
            } else throw unsupported(stmt.getClass().getSimpleName());
            paths = next;
        }
        return paths;
    }

    private Linear number(BigInteger n) { return Linear.constant(inputs.size(), n); }

    private List<Value> single(State state, Linear term) { return List.of(new Value(state, term)); }

    private List<Value> eval(State state, Expr expr) {
        budget.tick();
        site = expr.span;
        if (expr instanceof Expr.IntLit n) return single(state, number(n.value));
        if (expr instanceof Expr.BoolLit b) return single(state, number(b.value ? ONE : ZERO));
        if (expr instanceof Expr.Name name) {
            if (name.symbol.kind == Symbol.Kind.PARAM) return single(state, inputs.variable(name.name));
            Linear local = state.locals.get(name.symbol);
            if (local == null) throw unsupported("non-local " + name.name);
            return single(state, local);
        }
        if (expr instanceof Expr.FieldAccess f && f.receiver instanceof Expr.Name receiver) {
            if (f.resolved.kind == ResolvedField.Kind.ENUM_CASE && receiver.symbol.kind == Symbol.Kind.ENUM) {
                int index = f.resolved.enumDecl.cases.indexOf(f.resolved.enumCaseName);
                return single(state, number(BigInteger.valueOf(index)));
            }
            if (f.resolved.kind == ResolvedField.Kind.CLASS_FIELD && receiver.symbol.kind == Symbol.Kind.PARAM)
                return single(state, inputs.variable(receiver.name + "." + f.name));
        }
        var values = new ArrayList<Value>();
        if (expr instanceof Expr.If choice) {
            List<State> rest = List.of(state);
            for (int i = 0; i < choice.conditions.size(); i++) {
                Fork fork = branch(rest, choice.conditions.get(i));
                for (State path : fork.yes) values.addAll(eval(path, choice.values.get(i)));
                rest = fork.no;
            }
            for (State path : rest) values.addAll(eval(path, choice.elseValue));
        } else if (expr instanceof Expr.Unary u) {
            for (Value arg : eval(state, u.operand)) {
                site = u.span;
                Linear result = switch (u.op) {
                    case "+" -> arg.term;
                    case "not" -> number(ONE).subtract(arg.term);
                    case "-" -> checked(arg.state, arg.term.negate());
                    default -> throw unsupported(u.op);
                };
                values.add(new Value(arg.state, result));
            }
        } else if (expr instanceof Expr.Binary b) {
            if (b.op.equals("and") || b.op.equals("or")) {
                Fork left = branch(List.of(state), b.left);
                boolean and = b.op.equals("and");
                for (State skip : and ? left.no : left.yes) values.add(new Value(skip, number(and ? ZERO : ONE)));
                for (State path : and ? left.yes : left.no) values.addAll(eval(path, b.right));
            } else {
                for (Value left : eval(state, b.left)) for (Value right : eval(left.state, b.right)) {
                    site = b.span;
                    if (b.type == NativeType.BOOL) compare(values, right.state, left.term, b.op, right.term);
                    else values.add(new Value(right.state, checked(right.state, arithmetic(left.term, b.op, right.term))));
                }
            }
        } else throw unsupported(expr.getClass().getSimpleName());
        return values;
    }

    private Linear arithmetic(Linear left, String op, Linear right) {
        return switch (op) {
            case "+" -> left.add(right);
            case "-" -> left.subtract(right);
            case "*" -> {
                if (left.isConstant()) yield right.scale(left.offset());
                if (right.isConstant()) yield left.scale(right.offset());
                throw unsupported("product of two symbolic values");
            }
            default -> throw unsupported(op);
        };
    }

    private Linear checked(State state, Linear term) {
        State low = extend(state, "underflow", term.subtract(number(Inputs.MIN)).add(number(ONE)));
        if (low != null) fail(low, "Int overflow below -9223372036854775808");
        State high = extend(state, "overflow", number(Inputs.MAX).subtract(term).add(number(ONE)));
        if (high != null) fail(high, "Int overflow above 9223372036854775807");
        return term;
    }

    private Fork branch(List<State> paths, Expr condition) {
        var yes = new ArrayList<State>();
        var no = new ArrayList<State>();
        for (State state : paths) for (Value value : eval(state, condition)) {
            site = condition.span;
            if (value.term.isConstant()) {
                (value.term.offset().equals(ONE) ? yes : no).add(value.state);
            } else {
                // A Bool input or its negation, already bounded to 0..1.
                State t = extend(value.state, "true", number(ONE).subtract(value.term));
                State f = extend(value.state, "false", value.term);
                if (t != null) yes.add(t);
                if (f != null) no.add(f);
            }
        }
        return new Fork(yes, no);
    }

    // Strict comparisons use the unit gap between *integers*. Equality has
    // two disjoint false paths. Do not conflate either with an infeasible path.
    private void compare(List<Value> out, State state, Linear a, String op, Linear b) {
        Linear d = a.subtract(b);
        Linear one = number(ONE);
        if (op.equals("==") || op.equals("!=")) {
            boolean eq = op.equals("==");
            emit(out, extend(state, "equal", d, d.negate()), eq);
            emit(out, extend(state, "less", d.add(one)), !eq);
            emit(out, extend(state, "greater", d.negate().add(one)), !eq);
            return;
        }
        Linear le = switch (op) {
            case "<=" -> d;
            case "<" -> d.add(one);
            case ">=" -> d.negate();
            case ">" -> d.negate().add(one);
            default -> throw unsupported(op);
        };
        emit(out, extend(state, op + " true", le), true);
        emit(out, extend(state, op + " false", le.negate().add(one)), false);
    }

    private void emit(List<Value> out, State path, boolean value) {
        if (path != null) out.add(new Value(path, number(value ? ONE : ZERO)));
    }
}
