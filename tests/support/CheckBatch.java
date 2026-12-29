package sprig.compiler.cli;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import sprig.compiler.jvm.StandardStreams;

/** Test-only driver. Reuse the JVM, but dispatch each command with a fresh compiler. */
public final class CheckBatch {
    public static void main(String[] args) throws Exception {
        StandardStreams.configure();
        var commands = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        // A hung command must not keep this process alive after its deadline.
        var worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
        long timeout = Long.parseLong(args[0]);
        for (String line; (line = commands.readLine()) != null;) {
            String[] command = line.split("\0", -1);
            try {
                int status = worker.submit(() -> Main.dispatch(command)).get(timeout, TimeUnit.SECONDS);
                // Literal NUL cannot appear in JSON. Keep the exit code independent of the envelope.
                System.out.print("\0" + status + "\0");
            } catch (TimeoutException e) {
                throw new AssertionError("command timed out: " + String.join(" ", command), e);
            }
        }
        worker.shutdown();
    }
}
