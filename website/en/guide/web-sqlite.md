# Web and SQLite

To see two programs talk to each other, try the progress stream below. For a complete application, the SDK includes `examples/ledger`, which accepts requests over HTTP and stores entries in SQLite.

Unpack the SDK and open a terminal in its root directory. Projects under `examples/` use the libraries in the same SDK.

## Build a local interface in Sprig

```bash
cd examples/gateboard
../../bin/sprig resolve --offline
../../bin/sprig run
```

Open the address in your terminal. Click **Failed** and expand a row to copy the error. **Open log** takes a file or pasted output from `python3 scripts/test.py`. Choose the previous run with **Compare**, then click **Slower** to see which checks took longer.

Gateboard uses [sprig-ui](https://github.com/ColinHouse/Sprig/tree/v0.11.0-beta.1/libraries/sprig-ui) from the SDK. Build the counter in [Chapter 25](/en/tutorial/ch25-local-ui) to see how a button sends a message and `update` changes the model. Stop Gateboard with Ctrl+C and return to the SDK root.

## Run the ledger backend

`examples/ledger` includes an HTTP API, SQLite storage and generated API documentation. Start in the SDK root.

```bash
cd examples/ledger
../../bin/sprig resolve
../../bin/sprig check --offline
../../bin/sprig run --offline -- ledger.sqlite 8080
```

When you see `LEDGER_READY 8080`, the server is up. Open `http://localhost:8080/docs` to try the API in Swagger UI; `/openapi.json` is the machine-readable description. The Swagger page loads its assets from a CDN, so it needs a network connection. The backend itself only listens on your machine and runs fully offline once dependencies are resolved and cached. Press Ctrl+C to stop it.

In VS Code, run long-running programs like this one with **Sprig: Run in Terminal**.

| Method | Path | What it does |
|---|---|---|
| GET, POST | `/api/accounts` | Lists or creates accounts |
| GET, POST | `/api/categories` | Lists or creates categories |
| GET, POST | `/api/transactions` | Lists or creates transactions |
| DELETE | `/api/transactions/{id}` | Deletes a transaction: 204 if deleted, 404 if it doesn't exist |
| GET | `/api/statistics/monthly?month=2026-09` | Number of transactions and totals for a month |

Amounts are integers in the smallest currency unit (cents, for example) and can be negative. The [ledger README](https://github.com/ColinHouse/Sprig/blob/main/examples/ledger/README.md) lists the request fields, storage and validation rules.

## Handlers are ordinary Sprig functions

A route handler has the type `fn(web.Request) -> web.Response throws Error`, with one rule: an answer the client should see, whether it's a 404 or a 400 that says which field is wrong, is a `Response` you return, and an error you don't handle escapes for the server to answer. These excerpts are from `examples/mini_web/src/main.spr`:

```sprig
import "@web/web.spr" as web

let app = web.App(title="Mini Web", cors_origin="http://localhost:5173")

func root(req: web.Request) -> web.Response:
    return web.text("Hello, Sprig!", 200).with_header("X-Sprig", "mini-web")

func hello(req: web.Request) -> web.Response:
    let name = req.path_param("name")
    let greeting = req.query("greeting")
    if name != null:
        if greeting != null:
            return web.text(greeting + ", " + name + "!", 200)
        return web.text("Hello, " + name + "!", 200)
    return web.text("Missing name", 400)

func echo(req: web.Request) -> web.Response throws Error:
    return web.json_response(req.json(), 200)

app.get("/", fn(req: web.Request) => root(req))
```

- Register handlers with `app.get`, `app.post`, `app.put`, `app.patch` and `app.delete`. `app.run(port)` listens on 127.0.0.1 only; to be reachable from other machines or outside a container, use `app.run_on("0.0.0.0", port)` (no TLS: put a reverse proxy in front). To document the route as well, pass a `web.Route` to `app.route`, with a summary and the shapes of the parameters, request and response. There are no decorators and no Java annotations.
- Build responses with module functions: `web.text(body, status)` and `web.json_response(value, status)`. There's no static `Response.text` form.
- `req.path_param`, `req.query` and `req.header` return `String?`, so "no such parameter" and "an empty parameter" stay distinct.
- `req.body` is UTF-8 text, and `req.json()` parses the body into a JSON value. To find a field in it, use `json.find_member`, which tells apart a missing key, a JSON `null` value and a value that isn't an object; see the [language quick reference](/en/guide/language-tour).
- A request body can be at most 1 MiB. A longer one gets a 413: the server doesn't keep it, and your handler isn't called. To take more, say so when you make the app: `web.App(title="Uploads", max_body_bytes=8 * 1048576)`.
- If the body isn't valid JSON, `req.json()` throws an `Error`, and `web.json_response` throws one for a value it can't write as JSON. When the client needs no more than "bad request", declare `throws Error` like `echo` above and let it escape; when you want to say what's wrong, return a 400 `Response` yourself. Don't catch an error only to return a generic 400 or 500: the server does that.
- Malformed requests get a 400 (so does a body `req.json()` can't parse, when the handler lets that error escape), unknown routes a 404, and any other error that escapes a handler a controlled 500.

For an ordinary browser form, `req.form()` reads URL-encoded fields. It keeps the first value for each name and treats query parameters separately. For binary uploads, set `binary_body=true` on the `web.Route` and read `Bytes` with `req.body_bytes()`. The same size limit applies.

## Receive progress one event at a time

In a new terminal, go to the directory where you keep your projects. Try server-sent events (SSE) with two short programs. The first `sprig add` needs network access to download the dependencies.

```sh
sprig init events
cd events
sprig add web
sprig add http
```

Save the sender as `src/server.spr`. Each call to `send` flushes an event. Port `0` lets the system pick a free port.

<<< @/snippets/guide/events/src/server.spr

Run `sprig run src/server.spr`. Copy the entire URL it prints, including `/events`. Leave the sender running. Open a second terminal in the same project and save the receiver as `src/client.spr`.

<<< @/snippets/guide/events/src/client.spr

Replace the example URL with the address you copied.

```sh
sprig run src/client.spr -- http://127.0.0.1:8080/events
```

```text
Started
Finished
200
```

The callback returns `http.Next.More` after the first message. On `Finished`, `http.Next.Stop` ends the read and the program prints the response status. Change the condition to test for `"Started"` and run the client again. One line disappears. The client does not reconnect automatically. Press Ctrl+C in the first terminal when you're done.

## API documentation

The OpenAPI document comes from `Schema`, `FieldSchema` and `QueryParameter` values that you write out explicitly; the library never reflects over arbitrary classes. These descriptions are documentation only, so handlers still validate the values they receive. Duplicate query parameters and conflicting path templates are rejected when you register a route.

Set `serve_docs=false` on `web.App` to turn off `/docs` and `/openapi.json`. In a project that depends on `web`, run `sprig api @web/web.spr --json` for the public API. See the [sprig-web guide](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/libraries/sprig-web/README.md) for details.

## SQL stays in plain sight

The SQLite library gets a pinned `org.xerial:sqlite-jdbc:3.46.1.0` from Maven, recorded in the lock file.

Run `sprig add sqlite` in the `events` project and save this as `src/blob.spr`.

```sprig
import "@sqlite/sqlite.spr" as sqlite
import "@std/bytes.spr" as bytes

let db = sqlite.open("parcels.sqlite")
let sql = "SELECT ? AS content"
print(db.check(sql))
let data = bytes.from_hex("00ff")
let rows = db.query(sql, [sqlite.blob(data)])
print(bytes.to_hex(rows.blob(0, "content")))
```

Run `sprig run src/blob.spr`. The first line is `1` because `check` prepares the statement and counts its parameters without running it. Then `query` runs it. The bytes come back as `00ff` with no text decoding.

- Write the SQL yourself and bind external values to `?` placeholders. Use `sqlite.int(id)`, `sqlite.text(name)`, `sqlite.bool(done)`, `sqlite.blob(data)` or `sqlite.Parameter.Null`. An empty BLOB has zero bytes and is distinct from SQL `NULL`.
- Each SQL string holds one statement. A trailing semicolon or comment is fine; a second statement is an error instead of being silently skipped, so a multi-statement script belongs in a migration file.
- A query returns a typed snapshot of the results, already disconnected from the database. Connections, statements and result sets are closed when they're done. A single query can return at most 10,000 rows (more is an error), and the whole result is held in memory.
- `Database.batch` runs a list of statements in one transaction; if any of them fails, all of them are rolled back. When a query (including `INSERT ... RETURNING`) fails, anything it wrote is rolled back too.
- `sqlite.transaction(database, callback)` supports read-check-write workflows: the callback receives a `Transaction` with `query` and `execute` methods that share one connection and see earlier writes. Success commits and returns the callback result; an escaping `Error` or SQL failure rolls back. JDBC causes and primary failures survive cleanup. Even a caught SQL-operation error prevents commit.
- A transaction is valid only during its synchronous callback and on that thread; use after return throws `Error`. Nested scoped transactions and savepoints are unsupported. Inside the callback, use the supplied `Transaction` throughout: a call on the database itself (`database.query`, `execute`, `batch`) throws `Error` right away, because it would open a second connection that can't see the transaction's writes. For a callback that returns nothing, call `sqlite.transaction_run(database, callback)`. Detached `Rows` may be returned and used later.
- You can't write transaction statements such as `BEGIN` or `COMMIT` yourself; the library manages transactions. See the runnable [account transfer](https://github.com/ColinHouse/Sprig/blob/main/examples/sqlite/src/transfer.spr) example.
- A REAL value in a result fails the whole query. For amounts you can store integer cents, as the ledger does. There is no Decimal parameter. Use an ordinary database file. `:memory:` is unsupported.

### Database migrations (experimental)

Import `@sqlite/migrations.spr` and call `Migrations(database=database, directory="migrations").apply()`:

- Migration files are named `NNN_description.sql`, and the three-digit numbers must be unique.
- Files run in filename order, and the names of applied files are recorded in the `sprig_schema_migrations` table. Before running anything, `apply()` checks the whole directory against that table: if a name doesn't fit the pattern, two files share a number, or an applied file sorts after one that hasn't been applied, it stops and nothing runs.
- Each file's SQL and its record are committed in the same transaction. If something fails, both are rolled back, and you can run again after fixing the file.
- Don't edit a file that has already been applied: file contents aren't checksummed yet, so the change would go unnoticed. The migrations directory counts as trusted project code.

See [`examples/sqlite_migrations`](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite_migrations) for a complete example, and the [`libraries/sprig-sqlite` README](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-sqlite/README.md) for the full API.

## Limitations

The ledger is a local, single-user example. It has no authentication or connection pool. Request bodies and query results must fit in memory. The compiler checks argument types. You still decide whether an account can go overdrawn.

## How it's tested

The repository's tests start a real local HTTP server, work with temporary SQLite files, check that data survives a restart and verify the structure of the OpenAPI document:

```bash
python3 tests/callables/check_callables.py
python3 tests/web/check_web.py
python3 tests/sqlite/check_sqlite.py
./scripts/verify.sh
```

The development record is in `docs/history/milestones/WEB_SQLITE_ENGINEERING_REPORT.md`. For a command-line tool made of several files, with option parsing, see [`examples/json_select`](https://github.com/ColinHouse/Sprig/tree/main/examples/json_select).
