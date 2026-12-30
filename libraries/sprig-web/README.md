# sprig-web 0.1 development library

A synchronous localhost HTTP library implemented in Sprig. JDK HTTP transport
and UTF-8 decoding live behind a small Java boundary. It is listed in the default
registry (`sprig add web`), but it is not a production framework.

## Install and run

Declare a local dependency and explicitly resolve it:

```toml
[[dependency]]
name = "web"
path = "../../libraries/sprig-web"
```

```sh
sprig resolve
sprig run
```

A relative local dependency stays valid when the checkout moves; re-resolve only
after changing an absolute path.
`app.run(port)` binds **127.0.0.1**; `app.run_on(host, port)` binds another
address, such as `"0.0.0.0"` for every interface of a container (no TLS: put a
reverse proxy in front). `0` asks the OS for an ephemeral port. `app.port()` reports the actual port. `app.stop()` stops
it and is idempotent; a stopped App can start again. The live server keeps the
JVM running. Use Ctrl+C in the terminal to end it.

## Canonical source API

```sprig
import "@web/app.spr" as web

let app = web.App(title="Example", cors_origin="http://localhost:5173")

func greet(req: web.Request) -> web.Response:
    let name = req.path_param("name")
    if name != null:
        return web.text("Hello, " + name, 200).with_header("X-Example", "Sprig")
    return web.text("Missing name", 400)

# Malformed JSON makes req.json() throw; escaping the handler, it becomes 400.
func echo(req: web.Request) -> web.Response throws Error:
    return web.json_response(req.json(), 200)

app.get("/hello/{name}", fn(req: web.Request) => greet(req))
app.post("/echo", fn(req: web.Request) => echo(req))
app.run(8080)
```

Functions use positional calls. Classes/variants use named constructors. Response
helpers are module functions: `web.text(body, status)` and
`web.json_response(value, status)`. To send a one-field error, return
`web.json_error("missing title", 400)`. It writes `{"error":"missing title"}`
with the same content type and escaping rules as `json_response`.

| Area | API / contract |
|---|---|
| App | `App(title=..., version="1.0.0", cors_origin="", max_body_bytes=1048576, serve_docs=true)`; fields shown with defaults are optional constructor fields |
| Routes | `get`, `post`, `put`, `patch`, `delete(path, handler)`, `route(Route(...))`; registration can throw `Error` |
| Handler | `fn(Request) -> Response throws Error`; synchronous. One rule: an answer the client should see, a 404 or a 400 that names the bad field included, is a `Response` you return; an `Error` you do not handle escapes and the server answers it (see Errors). Do not catch an `Error` only to return a generic 400 or 500 |
| Matching | Registration order wins, exact segments or one `{name}` per segment (a brace anywhere else in a segment, as in `{a}-{b}` or `pre-{id}`, is an `Error` at registration); decoded segment matching preserves encoded slashes inside a parameter; trailing slash is significant |
| Request | Read-only `method`, decoded `path`, UTF-8 `body`, `query_values` (each query name's first decoded value); `path_param(name)`, `query(name)`, `header(name)` return `String?` |
| Form | `request.form()` reads a UTF-8 `application/x-www-form-urlencoded` body into a `Map[String, String]` with the same decoding rules as a query. It never mixes in URL parameters. A different media type or invalid encoding raises `BadRequest` (HTTP 400). |
| Query | UTF-8 form decoding (`+` is space); first occurrence wins; absent is null, present empty is `""`; an empty part (no query, `&&`, a trailing `&`) names nothing; embedded `=` preserved; an escape is `%` and two ASCII hex digits; decoded once, before routing, so `query(name)` cannot fail |
| Header | Case-insensitive request lookup via JDK; response `Header(name=..., value=...)` list or `with_header(name,value)` |
| JSON | `req.json() -> json.Value throws Error`; `web.json_response(value,status) -> Response throws Error` uses existing closed `@std/json` data and exact number lexemes; `@std/json_codec` reads fields with paths and kind checks, as in `codec.required_string(codec.root(req.json()), "name")` |
| Errors | Malformed URI/UTF-8 becomes 400, and so does the `BadRequest` that `req.json()` throws for a malformed body when it escapes the handler; missing route 404; a request body longer than `max_body_bytes` 413, before routing; any other `Error` or unchecked exception that escapes a handler becomes a generic 500 without exception details |
| CORS | Explicit `cors_origin` adds allow-origin, GET/POST/PUT/PATCH/DELETE/OPTIONS, Content-Type and Vary headers; OPTIONS 204; no credential mode |
| Response | `Response(status=..., body=..., content_type="text/plain; charset=utf-8", headers=[])`; status 200..599; transport owns framing; 204/304 omit body |

Set `serve_docs=false` if you don't need `/docs` and `/openapi.json`. Both paths remain reserved and return 404.

A request body may be at most `max_body_bytes` bytes, 1 MiB unless the `App`
says otherwise: `web.App(title="Uploads", max_body_bytes=8 * 1048576)`. A longer
body is answered with 413 `Request body too large`, and no handler is called.
Such a body is never held in memory. The server answers before it reads any of
it: a `Content-Length` over the limit is enough to refuse, and a body sent in
chunks is read one byte past the limit. It then reads and throws away what the
client is still sending, up to 8 MiB past the limit, so that a client which
sends its whole body before it reads still gets the 413. A body longer than
that is not read at all, and such a client may see the connection close
instead of the answer. The connection closes after the answer in both cases.

The server decodes the query once, before routing, so a malformed query is a 400
even on a route whose handler never reads it. A handler test can build a `Request`
itself and pass the decoded values, as in
`web.Request(method="GET", path="/search", body="", raw=raw, query_values={"q": "sprig"})`;
`query(name)` reads only `query_values`, never `raw`'s query. `raw` is the transport
request, a `sprig.runtime.web.HostRequest(method, raw_path, raw_query, body, headers)`
whose headers are a `com.sun.net.httpserver.Headers`.

`json_response` turns a value that stringify rejects into an `Error` ("cannot write
the response as JSON: ..."), which becomes a controlled 500 when it escapes the
handler. Metadata describes schemas; it does **not** validate request bodies. The
application still inspects closed JSON variants and validates its own domain input.
A handler catches the errors it answers deliberately, such as a database constraint
as 400. A checked Java exception never crosses a function value, so a named helper
catches it.

## Explicit OpenAPI and Swagger UI

```sprig
let payload = web.Schema(kind=web.SchemaType.OBJECT, fields=[
    web.FieldSchema(name="name", schema=web.Schema(kind=web.SchemaType.STRING))
])
app.route(web.Route(
    method=web.Method.POST,
    path="/api/accounts",
    handler=fn(req: web.Request) => create_account(req),
    summary="Create account",
    request_schema=payload,
    response_schema=payload,
    response_status=201
))
```

`SchemaType` is STRING, INTEGER (int64), BOOLEAN, OBJECT or ARRAY. ARRAY requires
`items=Schema(...)`; OBJECT uses `fields=List[FieldSchema]`, whose `required` field
defaults true. `QueryParameter(name=..., schema=..., required=false)` values in
`Route.query_parameters` describe query inputs; `{name}` segments automatically
produce required string path metadata. `Route.summary` defaults empty;
request/response schemas default null and `response_status` defaults 200.

Registration rejects duplicate query parameter names and duplicate object-schema
field names. Equivalent templated paths must use the same parameter names across
methods: GET `/items/{id}` and POST `/items/{id}` share one OpenAPI path; a separate
`/items/{name}` registration is rejected. The same path can still have distinct
GET, POST and DELETE operations.

`app.openapi()` returns an ordinary `json.Value`. GET `/openapi.json` renders
OpenAPI 3.0.3; GET `/docs` serves Swagger UI HTML configured for that document.
The two paths are reserved. Swagger UI uses pinned `swagger-ui-dist@5.17.14` CDN
assets and **requires network access** to render the interactive UI. API routes
and OpenAPI tests run locally without fetching those assets. No annotation,
reflection or automatic class serialization is involved.

## Binary uploads and live events

```sprig
func echo(request: web.Request) -> web.Response:
    return web.binary(request.body_bytes())

func news(writer: web.EventWriter) -> Unit throws Error:
    writer.send("Started", "progress", "1")
    writer.send("Finished", "progress", "2")

app.route(web.Route(method=web.Method.POST, path="/echo", handler=echo, binary_body=true, response_content_type="application/octet-stream"))
app.get("/news", fn(r: web.Request) => web.sse(news))
```

A binary route skips UTF-8 decoding and leaves `request.body` empty. The
byte limit still applies. For text routes, malformed UTF-8 gives a 400.
Use `response_content_type` on a `Route` to describe the media type in
OpenAPI, for example `"text/event-stream"`.

Each `send(data, event, id)` flushes one event. You can omit the name and
ID. Use the writer only inside the callback, on its thread. If the client
disconnects, a write can raise `Error`. Once the headers have gone out, an
uncaught error ends the stream. A separate virtual thread runs each writer,
so protect any mutable state shared with handlers. `App.max_streams`
defaults to 64. The next stream gets HTTP 503 while every slot is busy.

## Evidence and examples

- `examples/mini_web/src/host_probe.spr`: raw typed Fn1/JDK host experiment.
- `examples/mini_web/src/main.spr`: Sprig routing, JSON, parameters and OpenAPI.
- `examples/ledger`: SQLite application with explicit SQL and schema metadata.
- `python3 tests/web/check_web.py`: real HTTP on ephemeral ports, cleanup, lifecycle,
  negative registration checks and structural OpenAPI assertions.
- `python3 tests/http/check_streams.py`: binary uploads, event boundaries, early stop, timeouts and simultaneous connections.
- `policy.json`: behavior and routing policy index (not a signature list).
- Resolved signatures are compiler-owned: `sprig api @web/app.spr --json`
  (and `sprig api . --json` inside a depending project) after `sprig resolve`.

Routing and handlers run serially. Only event writers run concurrently. Authentication, sessions, middleware,
async, multipart, TLS and production limits are outside this small experiment.

## Stable facade

New clients may import `@web/web.spr`: explicit declaration reexports expose
App, Request, Response, routing/schema types and response constructors. Their
types and initialization remain those of app.spr. Existing `@web/app.spr`
imports remain supported. `sprig api @web/web.spr --json` shows signatures and
origin metadata without executing server code.
