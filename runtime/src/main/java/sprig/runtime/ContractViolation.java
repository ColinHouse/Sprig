package sprig.runtime;

/** A programming error, distinct from a recoverable Sprig Error. */
public final class ContractViolation extends AssertionError {
    private static final long serialVersionUID = 1L;
    public final String function;
    public final String clause;
    public final String expression;
    public final String location;
    /** Populated only by the test compiler on the failure path. */
    public final transient java.util.Map<String, String> details = new java.util.LinkedHashMap<>();

    public ContractViolation(String function, String clause, String expression, String location) {
        super(function + " failed " + clause + " " + expression + " at " + location);
        this.function = function;
        this.clause = clause;
        this.expression = expression;
        this.location = location;
    }
}
