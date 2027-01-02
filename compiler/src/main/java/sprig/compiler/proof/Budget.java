package sprig.compiler.proof;

/** Shared by all paths and arithmetic queries for one function. */
final class Budget {
    private final long deadline;
    private int remaining = 250_000;

    Budget(int milliseconds) {
        deadline = System.nanoTime() + milliseconds * 1_000_000L;
    }

    void tick() {
        if (System.nanoTime() - deadline >= 0) throw new Limit("timeout", "Proof deadline reached");
        if (--remaining < 0) throw new Limit("unknown", "Proof work limit reached");
    }

    static final class Limit extends RuntimeException {
        final String status;

        Limit(String status, String reason) {
            super(reason);
            this.status = status;
        }
    }
}
