# Release status

The current published SDK is [v0.10.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.10.0-beta.1).

| Item | Current status |
|---|---|
| SDK / compiler | `0.10.0-beta.1` |
| Language | `0.8-dev`, not frozen yet |
| Runtime requirement | Separate JDK 21+; the SDK does not bundle a JDK |
| VS Code extension | `ColinHouse.sprig-language` on the Marketplace, version `0.3.1`; install the SDK separately |
| License | Apache-2.0 |
| Platforms | Linux and macOS are release-supported; Windows is an experimental preview |

This is an experimental Beta for trying Sprig and reporting problems, not for migrating production projects. The published SDK can run the current tutorial; building from source is optional. See [installation](/en/guide/getting-started) and the [extension guide](/en/guide/editor).

## What this release adds

These changes from v0.9.0-beta.1 are included in the v0.10.0-beta.1 SDK:

- Fixes: `==` and `!=` compare two numbers or two `Bool`s by value wherever they come from. When both sides came out of a list or a map, a `for` loop over one, a lambda parameter or a narrowed `T?`, every earlier release compared them as objects: with `xs` and `ys` both `[1000]`, `xs[0] == ys[0]` was `false`. A module's top-level statements run first when Java calls a generated function or makes a generated class with `new`, which is how a Fabric mod's entry point calls Sprig; see [Gradle integration](/en/guide/gradle#calling-from-java). The JVM's own warnings go to standard error, so `--json` output holds nothing else. An index can be an indexing itself, as in `names[order[i]]`.
- Language: numbers can be written `1_000_000` and `0xFF`, a string can name a character by its code point with `\u{1F600}`, and compound assignment gains `%=`. One `match` branch can name several cases: `case Day.Sat, Day.Sun:`. A null check narrows a `var` in a function until its next assignment. Text becomes a number by one rule, and `toFloatOrNull`, `Decimal.parseOrNull` and `BigInt.parseOrNull` are new.
- Standard library: the new `@std/maps` has `entries`, `get_or`, `get_or_put` and `add_int`; `@std/lists` gains `flat_map`, `flatten`, `filter_map` and `compact`; `@std/nulls` gains `or_else_with` and `or_throw`.
- Libraries: sprig-web answers a request body over 1 MiB with a 413 unless you set `max_body_bytes`; the status of a sprig-http response is an `Int`; sprig-sqlite gains `sqlite.int(...)`, `sqlite.text(...)` and `sqlite.bool(...)`.
- Tools: a bundle carries only the runtime classes your program uses, and more habits from other languages get an error that says how Sprig writes it.

See the [v0.10.0-beta.1 notes](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.10.0-beta.1.md) for the complete changes and limits. Query `sprig capabilities --json` for your installed SDK's actual features.

## Upgrade from v0.9.0

For a managed Linux/macOS installation, run `sprig upgrade`. Manually extracted SDKs, including Windows, need a new verified ZIP. Run `sprig resolve` inside projects after upgrading to update the lock's compiler identity.

Most Sprig source needs no change. What this MINOR upgrade can ask for:

- sprig-http: code that wrote `Int32` for the status of a response writes `Int`.
- sprig-web: a service that takes request bodies over 1 MiB sets `max_body_bytes` on its `App`.
- The compiler rejects a few programs it used to let through: named arguments on a built-in method, a `map`, `filter` or `forEach` callback whose parameter isn't the list's element type, and a local read in its own initializer.
- Text that isn't a plain number, such as `"1.5f"` or `"NaN"`, no longer converts.
- See the release notes' [upgrade section](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.10.0-beta.1.md#upgrade-from-v090-beta1) for the diagnostic codes, the rewrites and the changes in tool output.

## Website, source and released SDK

The site follows `main`. To use `Data`, `.with(...)`, `priv`, local functions, parameter defaults, text blocks, `Bytes` or HTTP streams in the tutorial, build the v0.11.0-beta.1 source. Those features are absent from v0.10.0-beta.1. See the [upgrade notes](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.11.0-beta.1.md).

`sprig version` identifies the SDK/compiler release, and `sprig capabilities --json` reports its language version and features. `languageVersion: 0.8-dev` does not mean that the SDK is unpublished.

## How it was verified

The release workflow passed the downloaded-SDK checks on Linux/macOS × JDK 21/26. A fresh local ZIP download on macOS/JDK 26.0.1 also passed SHA-256 verification and `init → resolve → run`, and `sprig upgrade` from v0.9.0-beta.1 worked in an isolated home directory. See the [release validation record](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md) for the source commit, digest, CI links and limits. The local smoke check does not imply manual Windows or complete editor-interaction coverage.

## Still planned

- Java arrays as indexable values, and full Java generics
- a compiler written in Sprig itself (self-hosting)

Type checking does not prove numerical stability or application correctness either.

## Earlier releases

v0.9 gave each project a package of its own for its generated classes, so two Sprig mods work in one game, made building a long text with `text += part` take time in proportion to the text, and added scoped transactions in sprig-sqlite, the sprig-csv library and a warning for deprecated Java APIs. v0.8 added `if` expressions, type arguments inferred from arguments, contract classes and `conform`, one-line classes, named function references, error classes, read-only views of mutable collections, structured scopes and virtual threads in `@std/concurrent` and `sprig build --bundle`, and raised the minimum JDK from 17 to 21. v0.7 let lambdas call functions that throw `Error`, added `throws Error` in function types and `rethrows`, Sprig functions as Java callbacks and Java varargs calls, the `@std/sets`, `@std/random`, `@std/regex` and `@std/dates` modules, a test runner in `@std/test`, `process.run`, and errors that give the Sprig spelling of habits from Python, Java or C. v0.6 added the language server, `requires T: Comparable`, the `@std/lists`, `@std/nulls`, `@std/math` and `@std/json_codec` modules, the Gradle plugin and Fabric template, and lock format version 5. v0.5 was the first Beta, with projects with local, Git and Maven dependencies, `sprig test`, `sprig wrap`, explicit Java interop, and the official command-line, HTTP, JSON, SQLite and Web libraries. v0.4 built on v0.3 with the code formatter, explicit module re-exports, expression `match`, Unicode code-point string semantics, module and project inspection through `sprig api`, and managed SDK upgrades, along with a round of correctness fixes. Notes for every release are in [`docs/releases/`](https://github.com/ColinHouse/Sprig/tree/main/docs/releases).
