# Example programs

Once you've done the [tutorial](/en/tutorial/), these fuller programs are a good next step. They all live in the repository's `examples/` directory, and each one's README explains how to run it, what it depends on and what its limits are.

## Reconcile two CSVs

![Rowcheck shows an order alongside its payout with a ten dollar difference](/rowcheck.png)

Run these commands from the repository root on `main`. The v0.11.0-beta.1
download predates Rowcheck. The first resolve needs network access.

```sh
python3 scripts/build.py
cd examples/rowcheck
../../bin/sprig resolve
../../bin/sprig run --offline
```

Open the local address printed in the terminal. Order `ORD-1048` is for
`128.00` and the payout is `118.00`. Enter a note, click **Mark reviewed**,
then open `ORD-1051` to see two orders under one ID. Click **Export CSV**
to save all records and your progress.

Click **Import CSVs** to try your own UTF-8 files with headers. Click
**Choose columns** to choose a key on each side and pair up the fields.
You can also [check inventory from a short program](/en/tutorial/ch25-local-ui).
See [the Rowcheck source and guide](https://github.com/ColinHouse/Sprig/tree/main/examples/rowcheck)
to resume a review.

Apply the settings and click **Save rules**. Next week, select this JSON along with the new files in **Import CSVs**. Or run the check from `examples/rowcheck`.

```sh
../../bin/sprig run --offline -- --check rowcheck-rules.json orders.csv payouts.csv
```

You get the number of keys and how many need review. Exit status `0` means the inputs match, `1` means they differ and `2` means you need to check the arguments, rules or input files. The JSON includes column names and rules. It leaves out data rows and notes.

## Compare two test runs

![Gateboard sample showing 17 passes and one failure](/gateboard.png)

Open a terminal at the SDK root and run these commands. Open the URL the terminal prints. Choose **Failed**, then open the row to read the test output. The page identifies the sample data.

```sh
cd examples/gateboard
../../bin/sprig resolve --offline
../../bin/sprig run
```

If you have logs from `python3 scripts/test.py`, load today's output with **Open log** and an earlier run with **Compare**. Read the [Gateboard source](https://github.com/ColinHouse/Sprig/tree/v0.11.0-beta.1/examples/gateboard) or start with the smaller example in [Chapter 25](/en/tutorial/ch25-local-ui).

## More local tools

- [Task Tracker](https://github.com/ColinHouse/Sprig/tree/main/examples/task-tracker): a command-line task list that keeps its data in a local JSON file. It shows file I/O, a typed data model and reading JSON fields with `@std/json_codec`, with no network access.
- [json_select](https://github.com/ColinHouse/Sprig/tree/main/examples/json_select): a command-line tool for picking fields out of JSON, split across several files, using the `sprig-cli` library for options.
- [tasks](https://github.com/ColinHouse/Sprig/tree/main/examples/tasks): a todo CLI with subcommands over a JSON file (`sprig-cli`, `@std/json_codec`).
- [csv](https://github.com/ColinHouse/Sprig/tree/main/examples/csv): writes a UTF-8 CSV file and reads it back with `sprig-csv`, with commas, a line break and non-ASCII text inside cells, and reads its columns by header. The library ships in the SDK from v0.9.0-beta.1.
- [config_summary](https://github.com/ColinHouse/Sprig/tree/main/examples/config_summary): reads a small JSON configuration file and prints a summary in a fixed format, with clear errors for bad input.
- [blog](https://github.com/ColinHouse/Sprig/tree/main/examples/blog): a static blog generator that turns posts with front matter into HTML pages and an index, with exit codes for bad input (`@std/files`, `@std/text`, `@std/lists`).
- [agent_tools](https://github.com/ColinHouse/Sprig/tree/main/examples/agent_tools): three small tools written in Sprig that read the compiler's JSON output to query Java and Sprig APIs, summarize errors and compare APIs.

## Applications that use Java libraries

- [application_foundation](https://github.com/ColinHouse/Sprig/tree/main/examples/application_foundation): HTTP, JSON encoding and decoding, UTC time and file handling.
- [sqlite](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite) and [sqlite_migrations](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite_migrations): JDBC through Maven, with transactions, persistence and database migrations.
- [parallel_words](https://github.com/ColinHouse/Sprig/tree/main/examples/parallel_words): counts words in parallel with `@std/concurrent`, using a scope, tasks, a pool, a channel, a counter and a lock once each; see [Concurrency](/en/guide/concurrency).
- [crawler](https://github.com/ColinHouse/Sprig/tree/main/examples/crawler): a concurrent crawler over local pages with scopes, tasks, a channel, a counter and a lock (`@std/concurrent`).
- [ledger](https://github.com/ColinHouse/Sprig/tree/main/examples/ledger): a compact bookkeeping HTTP backend whose data survives a restart. See [Web and SQLite](/en/guide/web-sqlite).
- [todo](https://github.com/ColinHouse/Sprig/tree/main/examples/todo): a todo list stored in SQLite behind a small HTTP API (`sprig-sqlite`, `sprig-web`); its test drives the live server over HTTP.
- [mini_web](https://github.com/ColinHouse/Sprig/tree/main/examples/mini_web): typed routes, JSON and OpenAPI documentation.

Third-party Java libraries are added with ordinary Maven coordinates and pinned by the lock file; see [projects](/en/guide/projects) and [JVM interop](/en/guide/jvm-interop). The libraries Sprig maintains itself are in the [`libraries/`](https://github.com/ColinHouse/Sprig/tree/main/libraries) directory.

## Bigger programs

- [repository_audit](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/repository_audit): walks a code repository and writes a JSON report.
- [maven_slug](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/maven_slug): locks a Maven library, queries its API and reuses the cache offline.
- [source_analyzer](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/source_analyzer): a source analysis tool written in Sprig that walks a syntax tree and lists functions, variables and references. It covers part of the language only and isn't a full compiler API.
- [test_runner](https://github.com/ColinHouse/Sprig/tree/main/examples/test_runner): all kinds of tests in an ordinary Sprig project, including runtime tests, table tests, temporary files, subprocesses and tests that are expected to fail compilation.

[Fabric mods](/en/guide/fabric) is a separate case study: game logic in a Minecraft mod written in Sprig, with Gradle and Loom handling the build and only a thin layer of Java.

These examples cover the scenarios that have been tested. They don't mean every library API or production workload is supported.
