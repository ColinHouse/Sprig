# Release status

The current published SDK is [v0.11.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.11.0-beta.1).

| Item | Current status |
|---|---|
| SDK / compiler | `0.11.0-beta.1` |
| Language | `0.8-dev`, not frozen yet |
| Runtime requirement | Separate JDK 21+; the SDK does not bundle a JDK |
| VS Code extension | `ColinHouse.sprig-language` on the Marketplace, version `0.3.1`; install the SDK separately |
| License | Apache-2.0 |
| Platforms | Linux and macOS are supported. Windows is a local preview |

For the book, [install the SDK](/en/guide/getting-started) and optionally [set up the editor](/en/guide/editor). This is an experimental Beta. The language can still change.

## What this release adds

If you already write scripts, try [Chapter 25](/en/tutorial/ch25-local-ui). Put three buttons next to a pair of counters and update them from a browser. For a larger example, open [Gateboard](/en/examples) in the SDK and compare two test logs.

| What you want to do | Try this | Example |
|---|---|---|
| Copy a record and change one field | `conform Task to Data` and `task.with(done=true)` | [Chapter 11](/en/tutorial/ch11-classes) |
| Write a callback with several statements and read an outer parameter | Declare a local `func` and pass its name to `map` | [Chapter 15](/en/tutorial/ch15-functions-as-values) |
| Stop repeating the same arguments | Give trailing parameters defaults and omit them on direct calls | [Chapter 7](/en/tutorial/ch07-functions) |
| Keep a declaration inside one file | Write `priv` and offer a public function to work with the value | [Chapter 18](/en/tutorial/ch18-modules-projects) |
| Generate a model and readers and writers from JSON | Use `sprig from-json` for samples or `sprig codec` for existing classes | [Chapter 20](/en/tutorial/ch20-stdlib) |
| Send files, store binary data or receive events as they arrive | `Bytes`, `sqlite.blob` and `http.stream_events` | [Web and SQLite](/en/guide/web-sqlite) |
| Run independent test files together | `sprig test --jobs 4`. Keep tests that share a database sequential | [CLI tools](/en/guide/tooling) |

Version v0.11.0-beta.1 has a [parallel checking issue](https://github.com/ColinHouse/Sprig/pull/312). If several test files use Java generics at once, you can get a spurious `SPR-TYPE-RETURN` inside `@std/jvm.spr`. Run those tests serially with the default `sprig test` on this release.

Use triple quotes for [text blocks](/en/tutorial/ch04-text), handle [several errors](/en/tutorial/ch14-errors) with one `catch` and let a [generic call](/en/tutorial/ch16-generics-contracts) use its expected result to supply missing types. Your editor can rename declarations across a project, complete constructor fields or fill in missing `match` branches. Each new branch starts with a failing assertion so you can find the bodies still to write.

## Upgrade from v0.10.0

For a managed installation, run these three commands.

```sh
sprig upgrade --check
sprig upgrade
sprig version
```

For an SDK you unpacked by hand, [download and verify the new ZIP](/en/guide/getting-started). Check that `sprig version` prints `sprig-compiler 0.11.0-beta.1`. Keep `language = "0.8"` in `sprig.toml`.

Run `sprig resolve`, `sprig check` and `sprig test` in your project. A compiler upgrade leaves locked dependencies at their existing versions. Check the [package table](/en/guide/projects) for the ones you use. Review these changes first.

- `Data` and `Bytes` are reserved type names and `priv` is a keyword. Rename declarations using these names.
- A map key or set element compared by value cannot contain a floating-point type. For example, `List[Float]` no longer works as a key. See [integer coordinates](/en/tutorial/ch09-maps-sets).
- If a library field is now private, use the public methods. Inspect declarations available to other modules with `sprig api`.
- Add `Parameter.Blob` to a `match` on SQLite parameters. A result with a REAL value fails the whole query. Writes made through `RETURNING` roll back too.
- The list module’s `Pair`, `Group` and `Indexed` now compare by content, as do `maps.Entry` and `json.Member`. Review code that deduplicates these values or uses them as keys. Data classes and variants take snapshots of read-only collection fields at construction.

The [upgrade notes](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/docs/releases/v0.11.0-beta.1.md#upgrade-from-v0100-beta1) list diagnostic codes and examples of how to update your code.

## How it was verified

The release workflow tested the same ZIP on Linux and macOS with JDK 21 and 26. Local checks covered its SHA-256, a managed upgrade from the previous version in an isolated directory and tutorial examples run with the downloaded SDK. See the [validation record](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md).

## Where it fits

`sprig-ui` stores browser sessions in a local process. Restarting it clears their state. This release generates Java. There is no JavaScript target or built-in client-side state management. See [known limitations](/en/reference/language/known-limitations).

## On main since the release

To test buttons and forms without a browser, use [`sprig-ui` from main](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-ui/README.md#test-a-page-without-a-browser). Use `ui.test_session` to submit a form by button label and `ui.map_messages` to route a child component’s messages to its parent. These helpers came after v0.11.0-beta.1. The counter in [Chapter 25](/en/tutorial/ch25-local-ui) still runs with the downloaded ZIP.

[Rowcheck](/en/examples) uses `sprig-reconcile` to compare CSV exports, review
differences and save progress. You can use the same rules in a script.
`sprig-ui` adds tables, selectors and session-bound downloads. You can
[omit a lambda parameter type](/en/tutorial/ch15-functions-as-values) when
the context determines it uniquely. Build the compiler from the checkout
to use these additions.

Use [a short `if` expression](/en/tutorial/ch05-if) inside a call or lambda.
[`lists.map_indexed`](/en/tutorial/ch15-functions-as-values) gives you the index
as well as the item. A table's row type can guide a fresh list or map in the
callback. [`ui.FilePicker` and `ui.Fields`](/en/tutorial/ch25-local-ui) help
you redisplay submitted files and choices. Use `bytes.utf8_length` to check
a text limit without encoding the whole string first.

When you [use a list or map as a key](/en/tutorial/ch09-maps-sets), the map
keeps its contents at insertion. You can write `table[null] = value` for a
nullable key type. `sprig-csv` preserves a leading `U+FEFF` in the first
field. `@std/json` escapes unpaired UTF-16 surrogates so they survive a UTF-8
round trip.

Click **Save rules** in [Rowcheck](/en/examples) to reuse your settings on another pair of CSVs or run an offline comparison with `--check`.

In [chapter 19](/en/tutorial/ch19-testing), write `requires` and `ensures` on a function. Use `sprig test --contracts` to find a failing input, save a regression and check earlier rules on the current code. Use `@std/property` to bring your own inputs. Use the experimental `sprig prove` command to check all admissible inputs in a small pure model. Add `--against HEAD` to check whether the function still accepts the previous version’s callers.

## Earlier releases

[v0.10.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.10.0-beta.1) introduced `@std/maps`, changed HTTP status codes to `Int` and added a default request body limit. See the [release history](https://github.com/ColinHouse/Sprig/releases) for older versions.
