# Release status

The current published SDK is [v0.9.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.9.0-beta.1).

| Item | Current status |
|---|---|
| SDK / compiler | `0.9.0-beta.1` |
| Language | `0.8-dev`, not frozen yet |
| Runtime requirement | Separate JDK 21+; the SDK does not bundle a JDK |
| VS Code extension | `ColinHouse.sprig-language` on the Marketplace, version `0.3.1`; install the SDK separately |
| License | Apache-2.0 |
| Platforms | Linux and macOS are release-supported; Windows is an experimental preview |

This is an experimental Beta for trying Sprig and reporting problems, not for migrating production projects. The published SDK can run the current tutorial; building from source is optional. See [installation](/en/guide/getting-started) and the [extension guide](/en/guide/editor).

## What this release adds

These changes from v0.8.0-beta.1 are included in the v0.9.0-beta.1 SDK:

- Gradle and Fabric: a package of its own for each project's generated classes, `sprig.user.<project>`, and in Gradle builds the project's own copy of the runtime, so two Sprig mods work in one game.
- Compiler: building a long text with `text += part` in a function's loop takes time in proportion to the text. Using a deprecated Java API gives the `SPR-JVM-DEPRECATED` warning, and `sprig api` reports `deprecated` and `forRemoval`. Diagnostics about Java calls carry an `example` link into the new [Java interop cookbook](/en/guide/java-interop-cookbook).
- Libraries: `sqlite.transaction` and `transaction_run` in sprig-sqlite, and [sprig-csv](https://github.com/ColinHouse/Sprig/tree/main/libraries/sprig-csv), a new library that reads and writes CSV tables.
- Tools: `sprig build --emit-java-only --with-runtime`, and `sprig project` prints the generated package.

See the [v0.9.0-beta.1 notes](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.9.0-beta.1.md) for the complete changes and limits. Query `sprig capabilities --json` for your installed SDK's actual features.

## Upgrade from v0.8.0

For a managed Linux/macOS installation, run `sprig upgrade`. Manually extracted SDKs, including Windows, need a new verified ZIP. Run `sprig resolve` inside projects after upgrading to update the lock's compiler identity.

Sprig source needs no change. What this MINOR upgrade asks for is in the Java code of Gradle projects, Fabric mods among them:

- Java that names a generated class adds the project's package: `sprig.user.$M_main` becomes `sprig.user.<project>.$M_main`. `javac` points at every place and `./gradlew sprigInfo` prints the package; see [Gradle integration](/en/guide/gradle#using-sprig-classes-from-java).
- The Gradle plugin and the compiler come from one SDK. A project that includes the plugin from `SPRIG_HOME/libraries/sprig-gradle`, as the template does, has nothing to do.
- See the release notes' [upgrade section](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.9.0-beta.1.md#upgrade-from-v080-beta1) for the changes in tool output.

## Website, source and released SDK

The site follows `main`, so the tutorial uses a few features that aren't released yet; the list below names each one. `sprig version` identifies the SDK/compiler release, and `sprig capabilities --json` reports its language version and features. `languageVersion: 0.8-dev` does not mean that the SDK is unpublished.

On `main` and not in v0.9.0-beta.1 yet:

- a module's top-level statements run first when Java calls a generated function or makes a generated class with `new`, so top-level `let`s and `var`s have their values; see [Gradle integration](/en/guide/gradle#calling-from-java). In v0.9.0-beta.1 they are still `null` or `0` there, and a Fabric mod's entry point calls Sprig exactly that way;
- text becomes a number by one rule: an integer is an optional sign and ASCII digits, and a decimal adds an optional fraction and exponent. Text that used to slip through, such as `"1.5f"`, `"0x1p3"`, `"NaN"` and `"٣"`, is rejected. A failure of `Decimal.parse` or `BigInt.parse` is an `Error` you can `catch`, and `toFloatOrNull`, `Decimal.parseOrNull` and `BigInt.parseOrNull` are new;
- printing an object that leads back to itself, such as a node with a parent field, no longer overflows the stack: the repeated object shows as `Node(...)`;
- a source file with a UTF-8 byte order mark compiles;
- the errors for `not in`, `?.`, `??` and `for i, x in` say how to write it in Sprig;
- numbers can be written `1_000_000` and `0xFF`, a string can name a character by its code point with `\u{1F600}`, and compound assignment gains `%=`; a wrong escape is reported by name, with what to write instead;
- one `match` branch can name several cases: `case Day.Sat, Day.Sun:`;
- a null check narrows a `var` in a function until its next assignment, so a loop like `while node != null:` needs no copy into a `let`; a module-level `var` and a field still never narrow;
- `@std/nulls` gains `or_else_with`, whose fallback runs only when the value is `null`, and `or_throw`; `@std/lists` gains `flat_map`, `flatten`, `filter_map` and `compact`; the new `@std/maps` has `entries`, `get_or`, `get_or_put` and `add_int`. A method from another language on a list or a map, such as `items.find(...)` or `stock.getOrDefault(...)`, gets a hint that names the function to call, and a parameter without its type, as in `fn(n) => n * 2`, gets one that shows what to write;
- a test file that leaves out `test.finish()` no longer passes with a failed check: the program ends with status 1;
- the JVM's own warnings and output go to standard error, so `--json` output and a program's standard output hold nothing else;
- a bundle's `lib/sprig-runtime.jar` holds only the runtime classes your program uses, so a program without SQLite, an HTTP client or a web server links `java.base` alone: the tutorial's hello bundle goes from 63 MB to 57 MB;
- sprig-sqlite gains `sqlite.int(...)`, `sqlite.text(...)` and `sqlite.bool(...)`, the short way to write a parameter;
- when Java calls generated code from several threads, a call that arrives after a module's top-level statements have finished sees every top-level variable, whichever thread makes it;
- sprig-http's `Response.status` is an `Int`, as sprig-web's is. It was an `Int32`, so code that wrote `Int32` for it needs `Int`;
- sprig-web answers a request body over 1 MiB with a 413 and doesn't keep it. `web.App(..., max_body_bytes=...)` sets another limit, which a service that takes larger bodies now has to do;
- `==` and `!=` compare two numbers or two `Bool`s by value wherever they come from. When both sides came out of a list or a map, a `for` loop over one, a lambda parameter or a narrowed `T?`, they were compared as objects, so two equal numbers above 127 were unequal: with `xs` and `ys` both `[1000]`, `xs[0] == ys[0]` was `false`. Every release so far has this;
- an index can be an indexing itself, as in `names[order[i]]`, and an unknown name inside index brackets is reported as one. Both used to end in an internal compiler error;
- a built-in method rejects named arguments, which it used to accept and ignore: `text.replace(replacement="X", target="h")` ran with the two swapped. The callback of `map`, `filter` and `forEach` has to take the list's element type; `forEach` takes a callback that returns nothing and `map` one that returns a value. A local can't be read in its own initializer;
- `concurrent.scope` and `scope_run` end their tasks when the body fails with something other than an `Error`, such as an index out of range, and `math.isqrt` works for the largest `Int`.

## How it was verified

The release workflow passed the downloaded-SDK checks on Linux/macOS × JDK 21/26. A fresh local ZIP download on macOS/JDK 26.0.1 also passed SHA-256 verification and `init → resolve → run`, and `sprig upgrade` from v0.8.0-beta.1 worked in an isolated home directory. See the [release validation record](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md) for the source commit, digest, CI links and limits. The local smoke check does not imply manual Windows or complete editor-interaction coverage.

## Still planned

- Java arrays as indexable values, and full Java generics
- a compiler written in Sprig itself (self-hosting)

Type checking does not prove numerical stability or application correctness either.

## Earlier releases

v0.8 added `if` expressions, type arguments inferred from arguments, contract classes and `conform`, one-line classes, named function references, error classes, read-only views of mutable collections, structured scopes and virtual threads in `@std/concurrent` and `sprig build --bundle`, and raised the minimum JDK from 17 to 21. v0.7 let lambdas call functions that throw `Error`, added `throws Error` in function types and `rethrows`, Sprig functions as Java callbacks and Java varargs calls, the `@std/sets`, `@std/random`, `@std/regex` and `@std/dates` modules, a test runner in `@std/test`, `process.run`, and errors that give the Sprig spelling of habits from Python, Java or C. v0.6 added the language server, `requires T: Comparable`, the `@std/lists`, `@std/nulls`, `@std/math` and `@std/json_codec` modules, the Gradle plugin and Fabric template, and lock format version 5. v0.5 was the first Beta, with projects with local, Git and Maven dependencies, `sprig test`, `sprig wrap`, explicit Java interop, and the official command-line, HTTP, JSON, SQLite and Web libraries. v0.4 built on v0.3 with the code formatter, explicit module re-exports, expression `match`, Unicode code-point string semantics, module and project inspection through `sprig api`, and managed SDK upgrades, along with a round of correctness fixes. Notes for every release are in [`docs/releases/`](https://github.com/ColinHouse/Sprig/tree/main/docs/releases).
