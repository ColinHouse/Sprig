package sprig.runtime.host;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import sprig.runtime.SprigError;

/**
 * Child processes for {@code @std/process.spr}: an argv vector run directly,
 * with no shell, UTF-8 output captured to files and a configurable timeout. A
 * nonzero exit status is an ordinary result; only a host failure is an error.
 */
public final class HostProcess {
    private static final long DEFAULT_TIMEOUT_MS = 30_000;
    /** How long a cancelled run waits for the process it stopped to be gone. */
    private static final long STOP_WAIT_SECONDS = 5;

    private HostProcess() {}

    public static final class ProcessResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        ProcessResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    /** A narrow Java adapter: Sprig copies its typed List[String] into this argv. */
    public static final class Command {
        private final List<String> argv = new ArrayList<>();
        private final Map<String, String> environment = new LinkedHashMap<>();
        private String directory;
        private String input;

        public void directory(String path) { directory = path; }
        public void variable(String name, String value) {
            // ProcessBuilder.environment().putAll can bypass key checks on Windows.
            if (name.indexOf('=') >= 0)
                throw new SprigError("run environment variable name cannot contain '='");
            environment.put(name, value);
        }
        public void input(String text) { input = text; }

        public void add(String argument) {
            if (argument == null) throw new SprigError("run command contains null");
            argv.add(argument);
        }

        public ProcessResult run() { return runWithin(DEFAULT_TIMEOUT_MS); }
        public ProcessResult runWithin(long timeoutMillis) {
            return runProcess(argv, directory, environment, input, timeoutMillis);
        }
    }

    public static Command command() { return new Command(); }

    /** Executes an argv vector directly. Nonzero exits remain ordinary result values. */
    public static ProcessResult runProcess(List<String> command) {
        return runProcess(command, null, Map.of(), null, DEFAULT_TIMEOUT_MS);
    }

    private static ProcessResult runProcess(List<String> command, String directory, Map<String, String> environment,
                                            String input, long timeoutMillis) {
        if (timeoutMillis <= 0) throw new SprigError("run timeout_ms must be greater than zero");
        if (command.isEmpty())
            throw new SprigError("run requires a nonempty command");
        if (command.get(0).isBlank()) throw new SprigError("run executable is empty");
        Path stdin = null;
        Path stdout = null;
        Path stderr = null;
        Process process = null;
        try {
            String testTemp = System.getenv("SPRIG_TEST_TMPDIR");
            Path captureDirectory = Path.of(testTemp == null || testTemp.isBlank()
                    ? System.getProperty("java.io.tmpdir") : testTemp);
            stdout = Files.createTempFile(captureDirectory, "sprig-process-stdout-", ".txt");
            stderr = Files.createTempFile(captureDirectory, "sprig-process-stderr-", ".txt");
            ProcessBuilder builder = new ProcessBuilder(command);
            if (directory != null) builder.directory(Path.of(directory).toFile());
            if (!environment.isEmpty()) builder.environment().putAll(environment);
            if (input != null) {
                // A child that never reads cannot block a write before the timeout starts.
                stdin = Files.createTempFile(captureDirectory, "sprig-process-stdin-", ".txt");
                Files.writeString(stdin, input, StandardCharsets.UTF_8);
                builder.redirectInput(stdin.toFile());
            }
            builder.redirectOutput(stdout.toFile());
            builder.redirectError(stderr.toFile());
            process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                stop(process);
                awaitEnd(process);
                String duration = timeoutMillis == DEFAULT_TIMEOUT_MS ? "30 seconds" : timeoutMillis + " ms";
                throw new SprigError("run timed out after " + duration);
            }
            return new ProcessResult(process.exitValue(),
                    readUtf8(stdout), readUtf8(stderr));
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            if (process != null && process.isAlive()) {
                stop(process);
                awaitEnd(process);
            }
            throw new SprigError("run failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            // A cancelled task: what it started must not outlive it.
            if (process != null) {
                stop(process);
                awaitEnd(process);
            }
            Thread.currentThread().interrupt();
            throw new SprigError("run was interrupted", e);
        } finally {
            if (stdin != null) try { Files.deleteIfExists(stdin); } catch (IOException ignored) { }
            if (stdout != null) try { Files.deleteIfExists(stdout); } catch (IOException ignored) { }
            if (stderr != null) try { Files.deleteIfExists(stderr); } catch (IOException ignored) { }
        }
    }

    /** Ends the process and what it started. The children first: once their parent is gone they are no longer its descendants. */
    private static void stop(Process process) {
        for (ProcessHandle child : process.descendants().toList()) child.destroyForcibly();
        process.destroyForcibly();
    }

    /**
     * Waits a short while for a stopped process to be gone, so its output
     * files are closed before they are deleted. The calling thread has been
     * interrupted and stays so: the wait itself ignores further interrupts.
     */
    private static void awaitEnd(Process process) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(STOP_WAIT_SECONDS);
        while (process.isAlive()) {
            long left = deadline - System.nanoTime();
            if (left <= 0) return;
            try {
                process.waitFor(left, TimeUnit.NANOSECONDS);
            } catch (InterruptedException again) {
                // still interrupted; keep waiting until the deadline
            }
        }
    }

    private static String readUtf8(Path path) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(Files.readAllBytes(path))).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("child output is not valid UTF-8", e);
        }
    }
}
