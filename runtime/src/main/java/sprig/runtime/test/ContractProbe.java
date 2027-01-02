package sprig.runtime.test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.StringJoiner;
import sprig.runtime.ContractViolation;

/** One explicitly selected function per test JVM. The program supplies a typed invocation. */
public final class ContractProbe {
    public static final int MAX_SAMPLES = 100000;
    public static final int DEFAULT_SAMPLES = 128;
    public static final int SHRINK_BUDGET = 128;

    @FunctionalInterface
    public interface Trial {
        /** False means the proposed input did not meet the entry conditions. */
        boolean invoke(Object[] arguments) throws Exception;
    }

    private final String function;
    private final Samples[] domains;
    private final Trial trial;
    private final int fixedCount;
    private final long seed = Long.parseLong(System.getenv("SPRIG_TEST_SEED"));
    private final Map<String, String> report = new LinkedHashMap<>();
    private int attempts;

    private ContractProbe(String function, Samples[] domains, Trial trial) {
        this.function = function;
        this.domains = domains;
        this.trial = trial;
        this.fixedCount = combinations(domains);
        report.put("target", function);
        report.put("seed", Long.toString(seed));
    }

    public static void run(String function, Samples[] domains, Trial trial) throws Exception {
        ContractProbe probe = new ContractProbe(function, domains, trial);
        try {
            probe.search();
        } catch (ContractViolation error) {
            error.details.putAll(probe.report);
            throw error;
        } catch (Exception error) {
            ContractReport.write(probe.report);
            throw error;
        }
        ContractReport.write(probe.report);
    }

    // Enumerate the product of fixed domains once. A nullary function has
    // one input. Saturate at the largest addressable sample before multiplying
    // again, so even many parameters cannot overflow the product.
    private static int combinations(Samples[] domains) {
        int count = 1;
        for (Samples domain : domains) {
            int choices = domain.fixedCount();
            if (choices == 0) return 0;
            count = (int)Math.min(MAX_SAMPLES, (long)count * choices);
        }
        return count;
    }

    private Object[] generate(int sample) {
        // A sample has its own stream so replay never executes earlier cases.
        SplittableRandom rng = new SplittableRandom(seed + sample);
        Object[] args = new Object[domains.length];
        for (int i = 0; i < domains.length; i++) {
            if (fixedCount > 0) {
                int choices = domains[i].fixedCount();
                args[i] = domains[i].draw(sample % choices, rng);
                sample /= choices;
                continue;
            }
            // Change one argument at a time against zero, then vary all axes.
            int slot = sample == 0 ? 0 : sample <= 12 * domains.length
                    ? ((sample - 1) % domains.length == i ? 1 + (sample - 1) / domains.length : 0)
                    : rng.nextInt(Math.max(64, domains[i].fixedCount()));
            args[i] = domains[i].draw(slot, rng);
        }
        return args;
    }

    private void search() throws Exception {
        int start = Integer.parseInt(System.getenv("SPRIG_TEST_START"));
        int total = Integer.parseInt(System.getenv("SPRIG_TEST_SAMPLES"));
        if (fixedCount > 0) {
            if (start >= fixedCount) throw problem("Sample index outside the " + fixedCount + " fixed input combinations.");
            total = Math.min(total, fixedCount - start);
        }
        int checked = 0;
        int rejected = 0;
        for (int k = 0; k < total; k++) {
            int sample = start + k;
            Object[] args = generate(sample);
            try {
                if (trial.invoke(args)) checked++;
                else rejected++;
            } catch (ContractViolation | Exception failure) {
                report.put("checked", Integer.toString(checked));
                report.put("rejected", Integer.toString(rejected));
                report.put("sample", Integer.toString(sample));
                report.put("initial", source(args));
                reduce(args, failure);
                throw failure;
            }
        }
        report.put("checked", Integer.toString(checked));
        report.put("rejected", Integer.toString(rejected));
        if (checked == 0) throw problem("No input satisfied requires. Use explicit cases or a wider search.");
    }

    private IllegalStateException problem(String reason) {
        report.put("problem", reason);
        return new IllegalStateException(reason);
    }

    private String source(Object[] args) {
        StringJoiner out = new StringJoiner(", ", function + "(", ")");
        for (int i = 0; i < args.length; i++) out.add(domains[i].source(args[i]));
        return out.toString();
    }

    private static String identity(Throwable error) {
        if (error instanceof ContractViolation c)
            return c.function + ":" + c.location + ":" + c.clause + ":" + c.expression;
        for (StackTraceElement frame : error.getStackTrace()) {
            if (frame.getClassName().startsWith("sprig.user.")) return error.getClass() + " " + frame;
        }
        return error.getClass().getName();
    }

    private Throwable reproduce(Object[] args, String reason) {
        try {
            trial.invoke(args);
        } catch (ContractViolation | Exception failure) {
            if (identity(failure).equals(reason)) return failure;
        }
        return null;
    }

    private void reduce(Object[] original, Throwable first) throws Exception {
        String reason = identity(first);
        Object[] best = original;
        search:
        while (attempts < SHRINK_BUDGET) {
            for (int i = 0; i < best.length; i++) {
                for (Object next : domains[i].smaller(best[i])) {
                    if (attempts == SHRINK_BUDGET) break search;
                    Object[] candidate = best.clone();
                    candidate[i] = next;
                    attempts++;
                    if (reproduce(candidate, reason) != null) {
                        best = candidate;
                        continue search;
                    }
                }
            }
            break;
        }
        Throwable again = reproduce(original, reason);
        Throwable failure = reproduce(best, reason);
        if (again == null || failure == null) throw problem("The original failure did not reproduce. Check for state or I/O.");
        report.put("attempts", Integer.toString(attempts));
        report.put("budget", Integer.toString(SHRINK_BUDGET));
        report.put("smallest", source(best));
        for (int i = 0; i < best.length; i++) report.put("arg." + i, domains[i].source(best[i]));
        if (failure instanceof ContractViolation c) throw c;
        throw (Exception)failure;
    }
}
