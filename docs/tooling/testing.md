# Testing Sprig projects

`sprig test` runs ordinary Sprig programs. It adds no test keyword, annotation,
function discovery or reflection rule. A test succeeds when it checks, compiles
with `javac`, and exits with status 0 in a child JVM. Use the existing `assert`
function or throw `Error` to fail a test.

```text
sprig resolve
sprig test [PATH] [--filter TEXT] [--jobs N] [--classpath PATH] [--json] [--offline]
```

Run the command inside a `sprig.toml` project or pass a project path. A current
`sprig.lock` is required. With no `PATH`, the runner discovers `tests/**/*.spr`.
You can pass the project directory, a subdirectory, or one `.spr` file. The
runner sorts names lexically relative to `tests/`; `--filter` selects names
containing the supplied text. It uses the project's normal source imports,
Sprig dependencies, locked Maven classpath and offline cache rules. `sprig
test` never resolves or updates a lockfile for you.

`--classpath PATH` adds host Java JARs or output directories to compilation
and test execution; repeat the option or pass a platform-separated classpath.
Relative paths use the command's working directory. The Gradle plugin supplies
the selected source set's real compile classpath so Sprig tests can check
Java bridge types without building a second classpath by hand.

## Runtime tests

For example, `tests/table_squares.spr` can contain a table without extra test
syntax:

```sprig
class Case:
    let input: Int
    let expected: Int

let cases: List[Case] = [Case(input=2, expected=4), Case(input=7, expected=49)]
for item in cases:
    assert(item.input * item.input == item.expected)
```

Each file gets a fresh JVM and a unique temporary directory. The child runs
with the project root as its working directory and receives
`SPRIG_TEST_TMPDIR`; the runner removes that directory after the test. A test
that exits nonzero, raises an uncaught error, fails checking or `javac`, or runs
longer than 30 seconds fails. By default, files run one at a time.

Use `sprig test --jobs 4` to check and run up to four files at once. The number
must be a positive integer. Text and JSON results stay in path order. Files
share the project directory, so use `testing.temp_dir()` for scratch files
and keep the default if tests depend on a shared database or a fixed port.

With the v0.11.0-beta.1 SDK, run files that use Java generics serially. For
example, checking several tests that import `@std/jvm.spr` concurrently can
report a spurious `SPR-TYPE-RETURN` on a Java collection. See [the fix on
main](https://github.com/ColinHouse/Sprig/pull/312).

`@std/test.spr` provides the test-specific helpers:

```sprig
import "@std/test.spr" as testing
import "@std/files.spr" as files

let path = files.join(testing.temp_dir(), "note.txt")
files.write_utf8(path, "ready")
assert(files.read_utf8(path) == "ready")

let child = testing.run_process(["java", "--version"])
assert(child.exit_code == 0)
assert(child.stdout.length() + child.stderr.length() > 0)
```

`temp_dir() -> String throws Error` fails clearly outside `sprig test`.
`run_process(command: List[String]) -> ProcessResult throws Error` passes an
argv vector directly to the operating system, with no shell interpretation.
`ProcessResult` has `exit_code: Int32`, `stdout: String`, and `stderr: String`.
It captures the two output streams separately as UTF-8. A nonzero child exit
is a result value; an empty command, failure to start, invalid UTF-8 output,
or a 30-second child-process timeout raises `Error`. Child processes inherit
the test's environment and project working directory.

When `assert(price + tax == total)` fails, you see the condition, the value
of `price + tax` and the value of `total`. With `assert(condition, message)`,
your message comes first. The comparison evaluates each side once, left to
right. The failure report omits values already spelled out as literals.

`equal_int`,
`equal_bool` and `equal_text` compare two values and, when they differ, throw
an `Error` that names both, so the test report shows what went wrong:

```sprig
import "@std/test.spr" as testing

let quantity = 3
testing.equal_int(2 + 2, 4, "sum")
testing.equal_text("tea x" + quantity, "tea x2", "order line")
```

The second check fails with `order line: expected "tea x2", got "tea x3"`
followed by `at line 1, column 6`. The third argument says which value was checked. See the
[standard library](../projects/standard-library.md) for the exact text format.

A thrown `Error` ends the program, so the checks above stop at the first
failure. To run several named checks and see every failure, give each one a
name and a lambda, and finish with the tally:

```sprig
import "@std/test.spr" as testing

testing.check("adds", fn() => testing.equal_int(2 + 2, 4, "sum"))
testing.check("joins", fn() => testing.equal_text("tea x" + 3, "tea x3", "order line"))
testing.check_error("rejects text", fn() => parse("x"))
testing.finish()
```

`check` prints `ok adds` or `FAIL adds: message` and goes on to the next
check; `check_error[T]` passes when the body throws `Error` (the body may
return a value, and `T` is the type of the lambda's result); `finish` prints
`N passed, M failed` and ends the program with status 1 when a check failed,
which `sprig test` reports as a failed program. A file that leaves `finish`
out still fails after a failed check: it ends with status 1 and a line on
standard error in place of the tally. A lambda may call any function
that throws `Error`, so a check body can be the code under test itself.
`testing.run_process` is `process.run` from `@std/process.spr` under its
earlier name; both run an argv vector with no shell.

For a nested failure, follow the path in the message. For example,
`at blocks[0].payload[1]: expected 254, got 255` points to the second byte
of the first block. `equal` can follow public data fields, variant payloads,
list indices and map keys. If a path loops back to the same mutable
collection, the message stops there and reports the cycle.

## Shrink a failing input in the compiler checkout

```sh
bin/sprig run tests/runtime/86_counterexamples.spr
```

The first check sends 132 JSON strings through UTF-8 and compares each
decoded value with the original. The second deliberately tries a false
rule. Watch the input shrink from 6 to 3. The value 1 fails for a different
reason, so the check discards it.

The test helper in `tests/runtime/finite.spr` takes a generator, a check
that returns `null` or a stable failure name, a list of smaller candidates
in the order you want to try them, a size measure and a function that writes
a Sprig example. Keep the inputs immutable and the callbacks deterministic.
Every proposal costs one attempt. The helper accepts only a smaller input
with the same failure and checks both the original and the final input again.

Use `replay(law, seed, sample, bound, budget)` with the reported numbers
to repeat a case offline. Review the witness's `program` before saving it
as a standalone `.spr` test. The smallest input found depends on the order
and budget. Passing a finite set of inputs leaves other inputs untested.
This helper lives in the repository tests only.

## Testing a program: keep `main.spr` thin

A test imports the module it checks with a relative path, such as
`import "../src/app.spr" as app`. Importing a module runs its top-level
statements once, so a test that imports `../src/main.spr` first runs the whole
program with the test's empty argument list: it prints, writes files and fails
as it would on the command line. If the program calls `process.exit`, the test
ends there; with status 0 it passes without running a single check.

Keep `src/main.spr` to argument handling, and put the work in another module
that `main.spr` and the tests both import:

```text
src/main.spr        reads the arguments and passes them to app.run
src/app.spr         the work, as functions; no top-level statement acts
tests/app_test.spr  imports ../src/app.spr and calls its functions
```

`src/main.spr` is one statement:

```sprig
import "@std/process.spr" as process
import "./app.spr" as app

process.exit(app.run(process.arguments()))
```

`src/app.spr` takes the arguments as a parameter and returns the exit status,
so a test can try any command line without starting a process:

```sprig
func greeting(name: String) -> String:
    return "Hello, " + name + "!"

# Runs one command line and returns the exit status.
func run(arguments: List[String]) -> Int:
    if arguments.size() != 1:
        print("usage: greet NAME")
        return 2
    print(greeting(arguments[0]))
    return 0
```

`tests/app_test.spr`:

```sprig
import "@std/test.spr" as testing
import "../src/app.spr" as app

testing.check("greets", fn() => testing.equal_text(app.greeting("Ada"), "Hello, Ada!", "greeting"))
testing.check("needs a name", fn() => testing.equal_int(app.run([]), 2, "status"))
testing.finish()
```

`examples/tasks` is a complete program with this layout; `examples/blog`,
`examples/crawler` and `examples/todo` keep their work out of `main.spr` the
same way.

## Expected compiler failures

Place negative fixtures under `tests/compile_fail/`. Each `.spr` file needs a
sibling `.expect.toml` file:

```text
tests/compile_fail/nullable.spr
tests/compile_fail/nullable.expect.toml
```

```toml
codes = ["SPR-TYPE-NULLABLE"]
exact = true
```

The runner calls the Sprig checker, without invoking `javac` or executing the
fixture. Every listed code must occur among **error** diagnostics. By default,
additional error codes are allowed. `exact = true` rejects additional error
codes. Warnings are retained in the structured result but do not change the
code comparison. Codes are stable; complete English messages are not matched.
The expectation schema accepts only root `codes` (a nonempty array of unique
`SPR-*` strings) and optional bare `exact = true` or `false`. Missing or
malformed expectations are runner errors.

## Debug a compiled program

```sh
sprig build --json -d out main.spr
```

Use the `classes` directory and `mainClass` from that output when you launch
the program in a JVM debugger. Add your dependency JARs to its classpath.
If your debugger supports JSR-45, choose the `Sprig` stratum and add the
directory containing `main.spr` to the source path. Set a breakpoint on
an executable statement. The debugger can still show the generated Java
by switching to the `Java` stratum.

The compiler writes file names and line numbers, without the absolute path
of your checkout. With two files of the same name, select the class that
belongs to the right module. Some generated code, such as a class
initializer, has no Sprig line. `build --emit-java-only` leaves compilation
to you, so those sources do not contain the class-file mapping. The
VS Code extension does not install a debugger.

## Output and exit status

Human output prints one `PASS` or `FAIL` line per file and a summary. Failures
include the relevant compiler/runtime diagnostic, except a program's deliberate
nonzero process exit: its output comes first and the exit status appears once.
`--json` prints one object
with `schemaVersion`, `toolVersion`, `command`, `exitCode`, `summary`, `tests`,
and top-level `diagnostics`. Each test row has `name`, absolute `path`, `mode`
(`run` or `compile_fail`), `status`, structured `diagnostics`, `programOutput`,
and `programErrorOutput`; a failed row also has `failure`. Rows and diagnostics
retain deterministic discovery/checking order. Program output and filesystem
paths are the program's actual values and may vary if the program makes them
vary. A test's standard input is empty, so `process.read_line()` returns `null`
at once.

Exit 0 means every discovered test passed. Exit 1 means at least one program or
expected-diagnostic comparison failed. Exit 2 means an invalid command,
project/lock error, or malformed test expectation. The existing Python compiler
regression harness remains useful for compiler implementation tests; this
command is the product-facing package and application test runner.

See the runnable five-case project in `examples/test_runner/`.
