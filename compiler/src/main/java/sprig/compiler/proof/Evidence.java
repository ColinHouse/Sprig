package sprig.compiler.proof;

import java.math.BigInteger;
import java.util.List;

/**
 * Check the answer against the original rows, without calling the eliminator
 * or its vector arithmetic. Each row means a.x + c <= 0. A witness must be
 * integral. A refutation must add nonnegative multiples of the rows to give
 * a positive constant <= 0 after rounding each row to its integer lattice.
 */
record Evidence(boolean feasible, List<BigInteger> values) {
    Evidence {
        values = List.copyOf(values);
    }

    boolean valid(List<Linear> rows, int columns) {
        if (values.size() != (feasible ? columns : rows.size())) return false;
        BigInteger[] totals = new BigInteger[columns + 1];
        java.util.Arrays.fill(totals, BigInteger.ZERO);
        for (int i = 0; i < rows.size(); i++) {
            List<BigInteger> row = rows.get(i).cells();
            if (row.size() != columns + 1) return false;
            if (feasible) {
                BigInteger sum = row.get(columns);
                for (int j = 0; j < columns; j++) sum = sum.add(row.get(j).multiply(values.get(j)));
                if (sum.signum() > 0) return false;
            } else {
                BigInteger weight = values.get(i);
                if (weight.signum() < 0) return false;
                BigInteger divisor = BigInteger.ZERO;
                for (int j = 0; j < columns; j++) {
                    divisor = divisor.gcd(row.get(j));
                    totals[j] = totals[j].add(weight.multiply(row.get(j)));
                }
                BigInteger constant = row.get(columns);
                if (divisor.signum() != 0) {
                    BigInteger[] qr = constant.divideAndRemainder(divisor);
                    BigInteger ceil = qr[1].signum() > 0 ? qr[0].add(BigInteger.ONE) : qr[0];
                    constant = divisor.multiply(ceil);
                }
                totals[columns] = totals[columns].add(weight.multiply(constant));
            }
        }
        if (feasible) return true;
        for (int j = 0; j < columns; j++) if (totals[j].signum() != 0) return false;
        return totals[columns].signum() > 0;
    }
}
