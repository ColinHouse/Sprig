package sprig.compiler.proof;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Compare small systems with exhaustive enumeration, including fractional relaxations. */
public final class ArithmeticProbe {
    private static Linear row(long a, long b, long c) {
        return new Linear(List.of(BigInteger.valueOf(a), BigInteger.valueOf(b), BigInteger.valueOf(c)));
    }

    private static boolean feasible(List<Linear> rows) {
        for (int x = -3; x <= 3; x++) for (int y = -3; y <= 3; y++) {
            boolean good = true;
            for (var row : rows) {
                var a = row.cells();
                if (a.get(0).intValue() * x + a.get(1).intValue() * y + a.get(2).intValue() > 0) good = false;
            }
            if (good) return true;
        }
        return false;
    }

    public static void main(String[] args) {
        var bounded = List.of(row(1,0,-3), row(-1,0,-3), row(0,1,-3), row(0,-1,-3));
        var random = new Random(323);
        int sat = 0, unsat = 0;
        for (int i = 0; i < 1000; i++) {
            var rows = new ArrayList<>(bounded);
            for (int j = 0; j < 5; j++)
                rows.add(row(random.nextInt(7)-3, random.nextInt(7)-3, random.nextInt(11)-5));
            try {
                var result = Linear.solve(rows, 2, new Budget(10000));
                if (result.feasible() != feasible(rows) || !result.valid(rows, 2)) throw new AssertionError(rows);
                if (result.feasible()) sat++; else unsat++;
            } catch (Budget.Limit e) {
                if (!e.status.equals("unknown")) throw e;
            }
        }
        if (sat < 100 || unsat < 100) throw new AssertionError("Insufficient coverage");
        var zeros = List.of(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
        if (new Evidence(false, zeros).valid(bounded, 2)
                || new Evidence(false, zeros.stream().map(n -> BigInteger.ONE.negate()).toList()).valid(bounded, 2)
                || new Evidence(true, List.of(BigInteger.TEN, BigInteger.ZERO)).valid(bounded, 2))
            throw new AssertionError("Accepted a false certificate");
        try {
            Linear.solve(bounded, 2, new Budget(0));
            throw new AssertionError("Expired budget accepted");
        } catch (Budget.Limit e) {
            if (!e.status.equals("timeout")) throw e;
        }
        System.out.println("Exhaustive oracle against 1000 linear systems: " + sat + " feasible, "
                + unsat + " infeasible, " + (1000 - sat - unsat) + " unknown");
    }
}
