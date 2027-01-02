# Testing Sprig projects

`sprig test` runs ordinary Sprig programs. It adds no test keyword, annotation,
automatic function discovery or reflection rule. A test succeeds when it checks, compiles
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

## Test a contract

```sh
sprig test --contracts src/prices.spr --filter discount --seed 7 --samples 128 --offline
sprig test --contracts src/prices.spr --filter discount --seed 7 --replay 2 --save tests/coupon.spr
sprig test --offline
```

Try this in a resolved project. Put the
[discount function](../language/executable-contracts.md) in `src/prices.spr`.
Temporarily replace the last line with `return price - amount`. For the
current generator, sample 2 calls `discount(0, 1)` and gets −1. The second
command replays that sample, reduces it and writes an ordinary regression.
Restore the fix and run the suite. Keep `tests/coupon.spr`. It asserts the
written guarantees even if you remove them from the function later.

Choose a trusted module without startup work. The runner executes its
top-level statements and may call the function hundreds of times, including
during reduction. Use deterministic functions on fresh immutable inputs.
A search can repeat writes or requests if your code does I/O. Running
`sprig test` by itself never starts an input search.

- Give `--contracts` one project file. It looks for public, non-generic,
  non-throwing top-level functions with executable clauses. Here `--filter`
  matches an exact function name. For methods, throwing functions and
  other input types use ordinary tests or `@std/property.spr`.
- Automatic inputs cover `Int`, `Int32`, `Bool`, `String`, public enums
  declared in that file, nullable types and up to two layers of read-only
  `List`. For booleans, enums and a fixed set of example strings, including
  nullable forms, the runner visits combinations without repeating them,
  up to the sample limit. It calls a zero-argument function once. With
  integers or lists it starts with edge values, then mixes the parameters.
  Each sample has an independent stream. The same SDK, source, seed and
  zero-based index replay the same generated input regardless of `--jobs`.
- The default seed is 0. Set `--samples` from 1 to 100000 per function
  (default 128), or pass `--replay` from 0 to 99999. Inputs outside the
  selected function's entry conditions count as rejected. A call to
  another function that breaks its entry condition is a real failure.
  If no input qualifies, the search fails with `SPR-TEST-CONTRACT`.
- After a failure, the runner tries up to 128 reductions. It accepts only
  smaller inputs that fail at the same rule or error site. It checks both
  the first and final failing calls again. If either fails to reproduce
  it reports a search error and skips the export. The best input found
  depends on the order and budget.
- `--save` takes a fresh `.spr` path directly under `tests/`. Select one
  function. The runner type-checks the generated test before writing it.
  An expression that depends on private names may need a hand-written
  test. Look for `exportError` in that case. Existing files stay untouched.

### Check changes to a rule

```sh
sprig test --contracts src/prices.spr --against HEAD --json --offline
sprig test --contracts src/prices.spr --against before.spr --json --offline
```

The first command reads the local Git blob for this file. The second takes
a saved copy. Both check the **current implementation**. Only the old
clauses come from the baseline. Its imports, initializers and function
bodies never run. Names in those clauses resolve against the current
module. Check the reported changes and the current dependencies together.

If the rules differ, you get separate runs for the current and old rules.
Deleting every rule still leaves the baseline check. Removing the function,
making it private or changing a parameter name or type prevents a direct
comparison and fails the command. When saving from two runs, the current
run gets first choice, independently of worker order.

With `--json` the top-level `contractChanges` lists the written rules
before and after each change and which were added or removed. A wording
change may appear even when the meaning is the same. Review that list
even when both runs pass.

### Read the report

The test row carries a `contract` object. On failure you also get it at
`diagnostics[].data.contract` for that row. A search reports `target`,
`seed`, `checked` and `rejected`. A reproducible failure includes `sample`,
`initial`, `smallest`, `attempts`, `budget` and, when export succeeds,
`regression`. A failed clause names the actual `function`, `clause`,
`expression` and `location`. The function may be a callee of the target.

Tests show at most 16 parameter previews and one return preview. Strings
stop at 80 code points. Lists show a size and other objects stay opaque.
Generated calls and regression source use the synthetic input values.
Treat test reports as potentially sensitive. Your own print statements
and ordinary error messages are still yours to control. A normal run or
bundle never adds argument or result previews to a contract violation.

## Supply your own inputs

```sprig
import "@std/property.spr" as property

func check_pair(a: Int, b: Int) -> Unit:
    assert(a + b == b + a)

property.each_pair([0, 1, 2], [0, 1, 2], check_pair)
```

`each_pair` visits the pairs in row order and rejects an empty side.
In `libraries/sprig-reconcile/tests/compare_test.spr` the two lists are
record counts. Testing two copies on one side and none on the other
guards against reporting a duplicate order as a missing one.

For custom generators and shrinkers, run the complete example in the
compiler checkout.

```sh
bin/sprig run tests/runtime/86_counterexamples.spr
```

The first check sends 132 JSON strings through UTF-8. The second deliberately
tries a false rule. Watch the input shrink from 6 to 3. The value 1 fails
for a different reason, so the check discards it.

Construct a `property.Law[T]` with a generator, a check that returns
`null` or a stable failure name, smaller candidates in the order you want
to try them, a size measure and a function that writes a Sprig example.
`property.deletions(xs)` makes the one-element deletions of a short list.
Keep the inputs immutable and the callbacks deterministic. Every proposal
costs one attempt.

Use `property.search(law, seed, samples, bound, budget)` with a positive
sample count and nonnegative size and reduction limits. It returns a
`Witness[T]?`. Repeat a failure offline with
`property.replay(law, seed, sample, bound, budget)`. Review the witness's
`program` before saving it. You control what `report()` prints for a
custom law, so use synthetic data.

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

## Prove a small function

```sh
sprig prove src/prices.spr --filter discount --offline
sprig prove src/prices.spr --against HEAD --json
```

Start with [the coupon function](../language/executable-contracts.md).
With nonnegative inputs, either the coupon exceeds the price and the function
returns zero, or you subtract an amount between zero and the price. The
subtraction fits in an `Int` and the result stays within both bounds.
`sprig prove` checks those facts for every input in the model. It does no
sampling and runs no Sprig code.

Try a change that only affects coupons between 100 and 200 dollars, in cents.
Temporarily replace the last line with these three lines.

```sprig
    if amount < 10000 or amount > 20000:
        return price
    return price - amount
```

```sh
sprig prove src/prices.spr --save tests/voucher.spr
sprig test tests/voucher.spr --offline
```

For example, `discount(0, 10000)` returns −10000. The proof command exits
with a counterexample. The exported test reproduces the failure on the JVM.
Clamp the discounted price to zero when the coupon is larger and run the
test again. Keep concrete examples too. An implementation that returns
zero for every order still meets both written guarantees.

### Choose what to check

- Give one file, or omit it to use a project's entry. In a project run
  `sprig resolve` first. `--offline` uses the local dependency cache.
  The command considers public top-level functions with executable rules.
  `--filter` selects one exact function name. An empty selection fails.
- `--against main` reads the same path at the local Git ref `main`.
  Use `HEAD`, another local ref such as `origin/main`, or a previous
  `.spr` file. No checkout is necessary. Only old clauses are applied, in
  the current type environment. Changing a parameter name, type, local enum
  cases or the shape of a parameter class can prevent comparison.
- When the rules change, the current implementation must satisfy the current
  rules and still accept every old caller and meet the old guarantees.
  Even deleting all rules leaves the old check in place. Removing a function
  or making it private fails comparison. Review what the rules say separately.
- `--save` needs a single function and a fresh `.spr` file directly under the
  project's `tests/`. It type-checks the first counterexample as an ordinary
  regression before creating the file. Only `sprig test` runs it. Use a trusted
  project because that step also runs module initialization.

### Read a proof report

With `--json`, inspect `proofs` in declaration order. Each record includes
the function, rules, status, reason, one-based location, arithmetic check
count and number of successful return paths. A separate baseline row names
the baseline and the current entry conditions. With `--against`, inspect
`contractChanges` for added or removed rules. A counterexample includes
synthetic `inputs` as Sprig expressions and, after a successful export, `saved`.
It need not be the smallest input. The report may quote literals from your
source. Keep secrets out of contracts.

| Status | What you know |
|---|---|
| `proved` | The model has a legal input. For every legal input, checked operations are safe and every normal return satisfies the guarantees. |
| `counterexample` | A concrete input reaches an overflow, a false guarantee or a newly rejected old call. |
| `vacuous` | No input satisfies the entry conditions. Check whether they contradict each other. |
| `unsupported` | The declaration uses an operation or type outside the subset below. |
| `unknown` | The solver reached a work limit, could not check its evidence or could not reconstruct an integer solution. |
| `timeout` | The analysis exceeded its time budget. |

Only a nonempty set of `proved` results exits 0. An unmet proof obligation
or source error exits 1. Invalid arguments, missing targets and preparation
errors exit 2. Proof failures use `SPR-PROOF`. `--timeout-ms` sets a budget
from 1 to 10000 ms per function and ruleset, default 10000. It covers the
single-threaded analysis after type checking. There is no proof cache.

### What the prototype models

- Use non-generic, non-throwing functions without default arguments.
  Parameters and results can be `Int`, `Bool` or a public enum in this file.
  A parameter may also be a local public class with a public constructor,
  no type parameters or Java superclass and only immutable scalar fields.
  Access those fields directly on the parameter.
- Use immutable `let` bindings, returns, `pass`, `if` statements and expressions,
  `elif`, comparisons, `not`, short-circuit `and` and `or`, unary signs,
  addition, subtraction and multiplication by an integer literal. Even an
  unreachable branch must stay in this subset. Calls, mutable state,
  loops, indexing, nullable values, floats and explicit throws are outside it.
- The checker splits branches in evaluation order. It checks signed 64-bit
  overflow at each operation, including inside a rule. Later entry conditions
  are evaluated only after earlier ones hold. Every live path has an integer
  witness. Only a checked contradiction can discard a path. Limits include
  16 input columns, 128 inequalities per query and 4096 queries per function.

### Audit the arithmetic

```sh
sprig prove src/prices.spr --json --certificate > proof.json
python3 scripts/check-proof.py < proof.json
```

The optional Python script runs independently of the compiler. The command
itself needs no external solver. The JSON identifies the tool version,
model, assumptions and input columns. Each step records rows of decimal
integers. The last entry is a constant. Each row means `a·x + c <= 0`.
For a witness, substitute every integer and check every row. For an
infeasible path, round each bound `-c` down to a multiple of the greatest
common divisor of its variable coefficients, leaving constant rows alone.
A nonnegative weighted sum of the resulting rows must reduce to a positive
constant less than or equal to zero. The checker rejects a missing or
altered witness or multiplier vector that fails these checks.

This evidence covers arithmetic in the supplied trace. You still trust the
typed front end, translation into inequalities and coverage of all branches.
The model assumes module initialization succeeded and callers supply
well-typed values. The script cannot authenticate a report or establish
that it matches your source. Neither check proves the Java generator, JVM,
external code or that the written rule captures your intent.
