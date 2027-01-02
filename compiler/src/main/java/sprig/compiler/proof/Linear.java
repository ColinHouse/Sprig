package sprig.compiler.proof;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static java.math.BigInteger.ONE;
import static java.math.BigInteger.ZERO;

/** An affine expression, constant last. In a path constraint the expression is <= 0. */
record Linear(List<BigInteger> cells) {
    Linear {
        cells = List.copyOf(cells);
    }

    static Linear unit(int size, int index) {
        var entries = new ArrayList<>(Collections.nCopies(size, ZERO));
        entries.set(index, ONE);
        return new Linear(entries);
    }

    static Linear constant(int columns, BigInteger number) {
        var entries = new ArrayList<>(Collections.nCopies(columns, ZERO));
        entries.add(number);
        return new Linear(entries);
    }

    BigInteger offset() { return cells.getLast(); }

    boolean isConstant() {
        for (int i = 0; i < cells.size() - 1; i++) if (cells.get(i).signum() != 0) return false;
        return true;
    }

    Linear add(Linear other) {
        var result = new ArrayList<BigInteger>(cells.size());
        for (int i = 0; i < cells.size(); i++) result.add(cells.get(i).add(other.cells.get(i)));
        return new Linear(result);
    }

    Linear scale(BigInteger factor) {
        if (factor.equals(ONE)) return this;
        return new Linear(cells.stream().map(v -> v.multiply(factor)).toList());
    }

    Linear negate() { return scale(ONE.negate()); }
    Linear subtract(Linear other) { return add(other.negate()); }

    // If every variable coefficient is a multiple of g, their dot product
    // is a multiple of g too. Round the upper bound down before elimination:
    // e.g. 2*x <= 1 becomes 2*x <= 0. Leave the original row in the trace.
    private Linear tighten() {
        BigInteger g = ZERO;
        for (int i = 0; i < cells.size() - 1; i++) g = g.gcd(cells.get(i));
        if (g.compareTo(ONE) <= 0) return this;
        BigInteger gap = offset().negate().mod(g);
        return gap.signum() == 0 ? this : add(constant(cells.size() - 1, gap));
    }

    private record Derived(Linear row, Linear weights) {}

    static Evidence solve(List<Linear> rows, int columns, Budget budget) {
        budget.tick();
        if (rows.size() > 128 || columns > 16)
            throw new Budget.Limit("unknown", "Too many inequalities or inputs");
        var initial = new ArrayList<Derived>();
        for (int i = 0; i < rows.size(); i++) {
            initial.add(new Derived(rows.get(i).tighten(), unit(rows.size(), i)));
        }
        Evidence result = eliminate(initial, columns, budget);
        if (!result.valid(rows, columns)) throw new Budget.Limit("unknown", "Arithmetic evidence failed validation");
        budget.tick();
        return result;
    }

    // Fourier-Motzkin elimination over exact integers. Keep a nonnegative
    // combination of the initial rows alongside every derived inequality.
    private static Evidence eliminate(List<Derived> rows, int remaining, Budget budget) {
        int column = remaining - 1;
        var upper = new ArrayList<Derived>();
        var lower = new ArrayList<Derived>();
        var next = new LinkedHashMap<Linear, Derived>();
        for (Derived d : rows) {
            budget.tick();
            if (d.row.isConstant()) {
                if (d.row.offset().signum() > 0) return new Evidence(false, d.weights.cells);
                continue;
            }
            int sign = d.row.cells.get(column).signum();
            if (sign < 0) lower.add(d);
            else if (sign > 0) upper.add(d);
            else next.put(d.row, d);
        }
        if (remaining == 0) return new Evidence(true, List.of());
        for (Derived lo : lower) for (Derived hi : upper) {
            budget.tick();
            BigInteger a = hi.row.cells.get(column);
            BigInteger b = lo.row.cells.get(column).negate();
            BigInteger gcd = a.gcd(b);
            a = a.divide(gcd);
            b = b.divide(gcd);
            Linear row = lo.row.scale(a).add(hi.row.scale(b));
            if (next.containsKey(row) || row.isConstant() && row.offset().signum() <= 0) continue;
            Linear weights = lo.weights.scale(a).add(hi.weights.scale(b));
            if (next.size() >= 512 || weights.cells.stream().anyMatch(n -> n.bitLength() > 2048))
                throw new Budget.Limit("unknown", "Elimination limit reached");
            next.put(row, new Derived(row, weights));
        }
        Evidence prefix = eliminate(List.copyOf(next.values()), column, budget);
        if (!prefix.feasible()) return prefix;

        // Back-substitute, preferring zero. A rational solution need not
        // extend to an integer one. Never call a failed reconstruction a proof.
        BigInteger low = null, high = null;
        for (Derived d : rows) {
            BigInteger coefficient = d.row.cells.get(column);
            if (coefficient.signum() == 0) continue;
            BigInteger rest = d.row.offset();
            for (int i = 0; i < column; i++)
                rest = rest.add(d.row.cells.get(i).multiply(prefix.values().get(i)));
            BigInteger bound = floor(rest.negate(), coefficient.abs());
            if (coefficient.signum() > 0) high = high == null ? bound : high.min(bound);
            else low = low == null ? bound.negate() : low.max(bound.negate());
        }
        if (low != null && high != null && low.compareTo(high) > 0)
            throw new Budget.Limit("unknown", "No integral witness reconstructed");
        BigInteger value = low == null ? ZERO : ZERO.max(low);
        var witness = new ArrayList<>(prefix.values());
        witness.add(high == null ? value : value.min(high));
        return new Evidence(true, witness);
    }

    private static BigInteger floor(BigInteger n, BigInteger positive) {
        BigInteger[] qr = n.divideAndRemainder(positive);
        return qr[1].signum() < 0 ? qr[0].subtract(ONE) : qr[0];
    }
}
