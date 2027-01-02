# 19. Testing

Change a line, run the program by hand, look at the output — after three rounds this gets tiring, and tired eyes miss things. Tests write down "I expect it to behave like this" as a program, so the machine checks it for you every time. Chapter 18 showed the `tests/` directory; this chapter covers it properly.

In this chapter you will learn:

- the four tools of `@std/test`: `check`, `check_error`, `equal_*` and `finish`;
- a test is an ordinary program; finishing normally counts as a pass;
- how to run the suite with `sprig test`, select files by path with `--filter` and run independent tests in parallel with `--jobs`;
- `tests/compile_fail/` tests that "the compiler must reject this";
- why a test imports the module that does the work and never `main.spr`.

## 19.1 A test is a program

Start with the smallest test file; running it directly with `sprig run` shows each check's result:

<<< @/snippets/book_en/ch19_checks.spr

```text
ok parses a number
ok rejects
ok rejects text
3 passed, 0 failed
```

Line by line:

- `import "@std/test.spr" as testing` imports the test tools from the standard-library module `@std/test.spr`, under an alias as usual.
- `testing.check("parses a number", fn() => ...)` registers and immediately runs one check. The first argument is the check's name; the second is a function whose body passing means the check passes.
- `testing.equal_int(parse_count("42"), 42, "parse")` compares two integers and throws an `Error` naming both when they differ. `check` catches that error and prints the reason.
- `testing.check_error("rejects", fn() => parse_count("abc"))` asserts the opposite: this code **must** fail. `parse_count("abc")` throws an `Error`, so the check passes.
- `testing.finish()` prints `N passed, N failed` and ends the program with exit status 1 when something failed, so `sprig test` knows the file failed. If you forget it, a failed check still fails the file; you just don't get the tally line.
- Every passing check prints one `ok name` line, then the totals.

`parse_count` is the code under test: it turns text into an integer or throws. `toIntOrNull()` was introduced in chapter 4: it returns `Int?`, and `null` means the text is not an integer.

### What a failure looks like

A failed `equal` throws an `Error` carrying both values. You can catch it like any other error and read exactly what it says:

<<< @/snippets/book_en/ch19_failure.spr

```text
greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
sum: expected 4, got 3
```

The second line shows the first difference. Both greetings start with `H`. The next characters are `i` and `e`. Lines and columns start at one. For a list or map, `equal` shows an index or key such as `[1][0]` or `["title"]`. When `assert(price + tax == total)` fails, you see both `price + tax` and `total` with their values. Each side runs once.

The message format is `what: expected EXPECTED, got ACTUAL`. `equal_text` quotes both sides and escapes newlines and tabs, so invisible differences such as a trailing space or a Windows `\r\n` versus a Unix `\n` are immediately visible. `equal_int`, `equal_bool`, `equal_text` and `equal` (any value that supports `==`, lists and maps included) are one family with the same shape.

Uncaught, a failure prints and ends the program:

```text
$ sprig test --filter failing
FAIL failing.spr
ok two plus two
FAIL greeting: greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
1 passed, 1 failed
  Program exited with status 1

0 passed, 1 failed
```

The first check passed. The second expected `"Hi, Ada!"` and got `"Hello, Ada!"`. The output includes two sets of counts.

- `FAIL failing.spr`: this test file did not pass;
- `ok two plus two`: the first check passed;
- `FAIL greeting: ...`: the second failed; `greeting` is the label passed to `equal_text`, followed by the two values;
- `1 passed, 1 failed`: the file's own tally, printed by `finish()`;
- `Program exited with status 1`: the file exited with a failure status;
- the last line `0 passed, 1 failed` is `sprig test`'s tally over all test files: one file, zero passing.

A failing `check` does not stop the later checks — both checks ran. That is the point of `check`: one run tries everything you wrote instead of stopping at the first error.

## 19.2 Tests in a project: sprig test

In an empty directory, create a project named `greeter`. Start with one test file and add two more later. The following commands work in Bash and Zsh.

```bash
sprig init greeter
cd greeter
sprig resolve
mkdir -p tests/compile_fail
```

Start with these three files.

Create `src/app.spr`. This module defines the functions that the program and the tests call.

<<< @/snippets/book_en/ch19_testing/src/app.spr

Replace `src/main.spr` with the following code to read the arguments and call `app.run`.

<<< @/snippets/book_en/ch19_testing/src/main.spr

Create `tests/app_test.spr`. It calls the functions in `app.spr` directly. Run `sprig run tests/app_test.spr` from `greeter` to see the output of each check.

<<< @/snippets/book_en/ch19_testing/tests/app_test.spr

```text
ok greets
usage: greet NAME
ok needs a name
2 passed, 0 failed
```

The line `usage: greet NAME` comes from calling `app.run([])` with no arguments. Now run `sprig test`. It counts files. Both checks live in one file, so you see one pass.

```text
$ sprig test
PASS app_test.spr

1 passed, 0 failed
```

- `sprig test` finds `.spr` files under `tests/`, including subdirectories. By default, it handles one file at a time.
- Each ordinary test runs in its own JVM and passes when it exits successfully. For files in `tests/compile_fail/`, Sprig checks for the expected compiler errors. See section 19.4.
- `sprig test --filter app` runs only the files whose path contains `app`:

```text
$ sprig test --filter app
PASS app_test.spr

1 passed, 0 failed
```

For independent tests, use `sprig test --jobs 4` to run up to four files at once. Results stay in path order. Tests share the project directory, so keep the default of one file at a time if they write to the same file.

If several test files use Java generics on v0.11.0-beta.1, use the default `sprig test`. Parallel checking can report `SPR-TYPE-RETURN` inside `@std/jvm.spr` for a valid return value. If the serial run reports a mismatch too, check the source location and the types.

`--filter` matches the **file name or path**, not check names: `--filter greets` runs nothing just because a check is called `greets`. `sprig test --json` gives a machine-readable result for tools; like the project's other commands, `sprig test` needs a current `sprig.lock` (run `sprig resolve` first).

### A temporary directory per test file

Create `tests/tempdir.spr`. Each test file gets a separate directory from `testing.temp_dir()`. This test writes a file there and reads it back. The runner cleans up afterward.

<<< @/snippets/book_en/ch19_testing/tests/tempdir.spr

Run `sprig test --filter tempdir` to see `PASS tempdir.spr`. Running this file directly with `sprig run` fails because it needs the directory supplied by the test runner.

## 19.3 Deliberate mistake: a test imports main.spr

Try putting this single line in `tests/wrong_way.spr`.

```sprig
import "../src/main.spr" as main
```

Recall 18.1: importing a module runs its top-level statements. The top-level statements of `main.spr` are the entire program — it reads arguments, runs `app.run` and calls `process.exit`. So the program runs once before the test even starts:

```text
$ sprig test --filter wrong_way
FAIL wrong_way.spr
usage: greet NAME
  Program exited with status 2

0 passed, 1 failed
```

Reading it: `main.spr` gets an empty argument list, prints `usage: greet NAME` and returns 2; `process.exit(2)` ends the process on the spot. None of the checks in the test file ran (there is not even an `ok never runs` line), and `sprig test` only sees a process that exited with status 2, so the file fails. If the program happened to exit 0, `sprig test` might even report a pass — while the checks never ran.

Move `tests/wrong_way.spr` out of `tests/` before you continue. Keep argument handling in `main.spr` and the functions in `app.spr`. Both the tests and the entry point can import `app.spr`.

## 19.4 Testing what must not compile

Some guarantees are about the compiler, not runtime behaviour: for example, "assigning `null` to an `Int` must be rejected". Files like that live in `tests/compile_fail/`, each with a sibling `.expect.toml` listing the expected error codes.

`tests/compile_fail/not_int.spr`:

<<< @/snippets/book_en/ch19_testing/tests/compile_fail/not_int.spr

```text
SPR-TYPE-NULL [TYPE] main.spr:2:14: null is not assignable to Int (initializer); use Int? (expected Int, actual null)
```

`tests/compile_fail/not_int.expect.toml`:

```toml
codes = ["SPR-TYPE-NULL"]
```

Only the expected code goes in the `.expect.toml` file. Run `sprig test` again. The second file passes because the compiler rejected the example with that code. You can also try `sprig test --jobs 4` since these three files are independent.

```text
$ sprig test
PASS app_test.spr
PASS compile_fail/not_int.spr
PASS tempdir.spr

3 passed, 0 failed
```

If someone ever loosens the compiler, that line turns into `FAIL` — that is what this kind of test is for.

## 19.5 Ask the runner for a counterexample

> Use the compiler built from main for this section. The published v0.11.0-beta.1 SDK predates these features.

A coupon worth 15 on an order of 10 should leave the customer with zero to pay. Put this function in `src/prices.spr`.

<<< @/snippets/book/ch19_testing/src/prices.spr

`requires` checks what the caller supplies. Both amounts must be nonnegative. `ensures` checks what the function delivers. Its return value, `result`, must lie between zero and the original price. The exit checks run only on normal return, after any `finally` block.

What did those two guarantees miss? With `return 0` every order would be free and both checks would pass. Write down answers you know in `tests/price_test.spr` too.

<<< @/snippets/book/ch19_testing/tests/price_test.spr

```text
7
0
```

`each_pair` tries each price with each coupon. Now try another mistake. Temporarily change the last line of the function to `return price - amount`. In a project where you have already run `sprig resolve`, run these commands.

```sh
sprig test --contracts src/prices.spr --seed 7 --samples 128
sprig test --contracts src/prices.spr --seed 7 --replay 2 --save tests/coupon.spr
```

The first command tries inputs for you. Counting from zero, sample 2 calls `discount(0, 1)` and gets −1. The second command replays just that sample, tries to shrink the failure and writes an ordinary test. Fix the function and run `sprig test`. The saved test still checks the guarantee if someone later removes the `ensures` clause. `--save` only creates new files.

As you edit, try `sprig test --contracts src/prices.spr --against HEAD --json`. It reads previous rules from local Git and checks them on the current implementation. Inspect `contractChanges` for any rule you didn't mean to relax or delete.

Choose trusted code you can call repeatedly. Top-level statements in the module also run. A search covers only the inputs it tries. Ordinary runs and bundles enforce contracts too. A violation stops the call. Only test reports add limited previews of arguments and results.

## 19.6 Check every price in a small model

```sh
sprig prove src/prices.spr --filter discount
```

Use the compiler from `main` for this experiment. The command is available when
`sprig capabilities --json` reports `features.contractProofs`.

Restore the original function from §19.5 and run the command. Why does it
print `proved`? If the coupon exceeds the price, you pay zero. Otherwise
the coupon is between zero and the price, so the subtraction fits in a
signed 64-bit integer and the result stays in that range. Both branches
cover every input allowed by the two `requires` clauses.

Now try this version. Only coupons between 100 and 200 dollars count.
Amounts are in cents.

<<< @/snippets/book/ch19_testing/src/voucher.spr

```sh
sprig test --contracts src/prices.spr --seed 7 --samples 128
sprig prove src/prices.spr --save tests/voucher.spr
sprig test tests/voucher.spr
```

Replace the contents of `src/prices.spr` before running the three commands.
The current sampler misses this bug with seed 7. The proof command reports
`counterexample`. For example, a 10000-cent coupon on a zero-price order
gives −10000. The last command reproduces the failure on the JVM. Keep the
coupon range check, restore the original final line and rerun the test.

If you committed the original rules, try
`sprig prove src/prices.spr --against HEAD --json`. Change `price >= 0` to
`price > 0` and run it again. The baseline check finds an old caller you
just excluded. It also checks earlier guarantees if you delete them.

`proved` applies to the written rules in this small model. Every order
could still be free, so keep the example that checks `discount(10, 3) == 7`.
If you see `vacuous`, no input meets your entry conditions. An unsupported
operation, an inconclusive result or a timeout also fails the command.
Keep file reads and other calls outside the calculation. Use `sprig help prove`
to see which operations you can check.

## Summary

- A test is an ordinary program: `check`/`check_error` register checks, `equal_int`, `equal_bool`, `equal_text` and `equal` compare values, `finish()` prints the tally and sets the exit status.
- On success `sprig run` prints `ok name` lines and the totals; `sprig test` prints only `PASS`/`FAIL` per file.
- `--filter` selects by file path; tests need a current `sprig.lock`.
- `testing.temp_dir()` is a test-only temporary directory, available only under `sprig test`.
- A test imports the module that does the work, never `main.spr`.
- `tests/compile_fail/` plus `.expect.toml` turns "the compiler must reject this" into a test.

## Exercises

### Exercise 1: write a first passing check

Write a test file: the function `double(x)` returns `x * 2`; use `check` and `equal_int` to verify that `double(3)` is `6`, then call `finish()`.

Hint: all three parts are needed — the import, the check, and `finish()`; without `finish()` there is no tally (a failed check still fails the file).

::: details Answer

<<< @/snippets/book_en/ch19_ex1.spr

```text
ok doubles 3
1 passed, 0 failed
```

:::

### Exercise 2: assert "this must fail"

Given a function `parse_count(text)`, write one `check_error` that its input must throw on the empty string.

Hint: what the `check_error` body returns does not matter, as long as it throws an `Error`.

::: details Answer

<<< @/snippets/book_en/ch19_ex2.spr

```text
ok rejects empty
1 passed, 0 failed
```

:::

### Exercise 3: read a failure message

Call `testing.equal_text(greet("Ada"), "Hi, Ada!", "greeting")` where `greet` returns `"Hello, Ada!"`. Catch the failure with `try`/`catch` and print `problem.message` to see how the message separates the expected and the actual value.

Hint: the format is `what: expected EXPECTED, got ACTUAL`.

::: details Answer

<<< @/snippets/book_en/ch19_ex3.spr

```text
greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
```

:::

Next chapter: [The standard library at work](/en/tutorial/ch20-stdlib).
