# sprig-http

Small synchronous HTTP/HTTPS client for ordinary Sprig applications. It uses
the JDK `java.net.http.HttpClient`; the Sprig API keeps requests, headers and
responses in ordinary typed values.

```sprig
import "@http/http.spr" as http

let headers = [http.Header(name="Accept", value="application/json")]
let response = http.get("https://example.com/data", headers, 5000)
if response.status >= 200 and response.status < 300:
    print(response.body)
```

Declare the package as a local dependency while developing from this checkout:

```toml
[[dependency]]
name = "http"
path = "../libraries/sprig-http"
```

Run `sprig resolve`, then `sprig build`, `sprig run` or `sprig test` as usual.
Requests block the calling thread. `get` and `post_text` are small conveniences;
`send(Request(...))` supports other method names and an optional UTF-8 `body` or binary `body_bytes`. Supply at most one.

```sprig
let url = http.with_query("https://example.com/find", [http.Query(name="q", value="tea & milk")])
let page = http.send(http.Request(method="GET", url=url, headers=[], body=null, timeout_ms=5000, max_redirects=3))
print(page.header("Content-Type"))
```

`header` returns the first value in any letter case, or `null`. Pass
unencoded names and values to `with_query`. It keeps repeated names in
order, an existing query and any fragment. `encode_component("tea & milk")`
returns `tea%20%26%20milk`.

## Read a feed

```sprig
func first(item: http.SseEvent) -> http.Next:
    print(item.data)
    return http.Next.Stop

let request = http.Request(method="GET", url="http://127.0.0.1:8000/news", headers=[], timeout_ms=5000)
let meta = http.stream_events(request, first)
print(meta.status)
```

Return `http.Next.More` to read another item. `stream_lines` delivers each
UTF-8 line without its ending. `stream_events` joins the data lines of one
event with LF and remembers the last `id`. It skips comments and drops an
unfinished event at EOF. Neither call reconnects. With either call you can
pass a third function that reads `ResponseMeta` and can stop before the first
item, for example to reject an HTTP error. Even an early stop returns the
status and headers. An error in your callback closes the stream and propagates.

`timeout_ms` covers the wait through the final headers. Between reads the
stream waits up to `idle_timeout_ms`, which defaults to the same time. Time
in your callback does not count. `max_line_bytes` or `max_event_bytes`
defaults to 1 MiB. An event counts each non-comment field line plus one
byte for its ending. The same limit applies to any single line.

## Contract

- HTTP and HTTPS URLs must be absolute and have a host. Invalid URI/method/header,
  network, timeout, invalid UTF-8 response and interruption failures raise
  Sprig `Error`. Interruption restores the JVM thread interrupt flag.
- The positive `timeout_ms` is shared across hops. For buffered requests
  it includes reading the body. To limit connection setup separately,
  set `connect_timeout_ms` above zero. That request owns its own client. By default `max_redirects=0`
  returns 3xx responses. A positive limit follows 301, 302, 303, 307 and 308
  with a Location. A negative or exceeded limit raises `Error`. There are no
  library retries.
- 301/302 after POST, and 303 except after HEAD, switch to GET and drop
  the body and content headers. Other hops keep the method and body.
  HTTPS to HTTP is refused. On a change of origin, caller headers are
  dropped for all subsequent hops and resending a body is refused. Only
  follow redirects when you trust the server to choose the destination.
- The JDK client keeps HTTP/1.1 connections open and reuses them. When the
  server has closed a connection the client reuses and no byte of the response
  arrives, the JDK sends a `GET` or `HEAD` again by itself. It does not send any
  other method again, because the server may have received the request: that
  call raises `Error`.
- Non-2xx status codes are ordinary `Response` values. Callers choose how to
  handle them. `Response.status` is an `Int`, as the status of a sprig-web
  response is.
- `send_bytes(request)` gives you a `BinaryResponse` whose `body` is a
  `Bytes` value. `send(request)` decodes the body as strict UTF-8. For JSON,
  pass the text to `@std/json` or a JSON codec.
- Request headers are passed to the JDK in caller order; the JDK controls their
  wire casing. Response header names are lowercase; rows are sorted by name and
  repeated values become repeated `Header` rows in the order supplied by the JDK.
- The API does not provide async calls, WebSockets, multipart, cookies,
  authentication, retry/backoff, proxy configuration or client certificates.

The package integration test uses a local loopback server and never contacts the
public internet.
