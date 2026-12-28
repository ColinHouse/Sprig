package sprig.compiler.cli;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import sprig.compiler.jvm.StandardStreams;

/** Test-only driver. Reuse the JVM, but run the CLI checker afresh for each file. */
public final class CheckBatch {
    public static void main(String[] args) throws Exception {
        StandardStreams.configure();
        var paths = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        // A hung checker must not keep this process alive after its deadline.
        var worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
        long timeout = Long.parseLong(args[0]);
        for (String path; (path = paths.readLine()) != null;) {
            String[] command = args.length == 1 ? new String[]{"check", "--json", path}
                    : new String[]{"check", "--json", "--syntax-only", path};
            try {
                int status = worker.submit(() -> Main.check(command)).get(timeout, TimeUnit.SECONDS);
                // Literal NUL cannot appear in JSON. Keep the exit code independent of the envelope.
                System.out.print("\0" + status + "\0");
            } catch (TimeoutException e) {
                throw new AssertionError("check timed out: " + path, e);
            }
        }
        worker.shutdown();
    }
}
