package sprig.compiler.cli;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Base64;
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
        // A child launched by a plain "run" inherits stdin. Drain the entire
        // command stream first so it sees EOF, never the next program's name.
        PrintStream output = System.out;
        PrintStream errors = System.err;
        for (String line : commands.lines().toList()) {
            String[] command = line.split("\0", -1);
            try {
                var stdout = new ByteArrayOutputStream();
                var stderr = new ByteArrayOutputStream();
                int status;
                try (var out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                     var err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
                    System.setOut(out);
                    System.setErr(err);
                    status = worker.submit(() -> Main.dispatch(command)).get(timeout, TimeUnit.SECONDS);
                } finally {
                    System.setOut(output);
                    System.setErr(errors);
                }
                // A valid program can print any separator, including a literal NUL.
                Base64.Encoder encoder = Base64.getEncoder();
                output.println(status + "\t" + encoder.encodeToString(stdout.toByteArray())
                        + "\t" + encoder.encodeToString(stderr.toByteArray()));
            } catch (TimeoutException e) {
                throw new AssertionError("command timed out: " + String.join(" ", command), e);
            }
        }
        worker.shutdown();
    }
}
