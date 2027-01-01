# sprig-ui

Write a page, describe the messages its controls send and return a new model
for each message. This counter needs only Sprig.

```sprig
import "@ui/ui.spr" as ui

func view(count: Int, events: ui.View[Int]) -> ui.Node:
    return ui.row([events.button("Subtract", -1), ui.heading("Count " + count), events.button("Add", 1)])

let counter = ui.app("Counter", fn() => 0, fn(n, delta) => n + delta, view)
print("http://127.0.0.1:" + counter.start() + "/")
```

Add a path dependency to your project's `sprig.toml`. Adjust the path to your
checkout. Keep `sprig-web` next to `sprig-ui`. Use the compiler built from this checkout. The published v0.11.0-beta.1 SDK needs explicit lambda parameter types and ships an older copy of this library.
The UI library has no registry release yet.

```toml
[[dependency]]
name = "ui"
path = "../../libraries/sprig-ui"
```

Run `sprig resolve --offline`, then `sprig run`. Open the printed address.
For a larger example, [Gateboard](../../examples/gateboard/README.md) reads,
filters and compares real Sprig test logs.

## Inputs and events

- `App[Model, Message]` calls `initial` for each browser. Return a fresh
  value or share an immutable one. Build a new model in `update`. Use a
  `variant` for messages with different payloads so `match` checks every case.
- `view(model, events)` builds a tree of `ui.Node` values. Compose ordinary
  functions. `events.button` connects a click to a typed message.
  `events.form` and `events.dialog` receive a function from `ui.Fields` to
  that message type. The fields come from the browser. Validate them before
  use. `Fields.get("name")` returns an empty string if the field is absent.
- `ui.heading`, `ui.text`, `ui.box`, `ui.row` and `ui.stack` handle layout.
  `ui.details` opens in the browser. `ui.meter` takes a percentage and an
  accessible label. `ui.code` preserves whitespace and offers a copy button.
  Text and quoted attributes are escaped. Pass trusted CSS through `App.css`
  and CSS class names through `style`. There is no raw HTML node.
- `ui.upload("log", "Log output")` accepts pasted text. A small script can
  read a local UTF-8 file into the same field and supply `log.file`. The
  browser limit defaults to 1 MiB. The server's `max_body_bytes` defaults to
  1 MiB **after form encoding**. A file can grow in transit. Choose a body
  limit and validate the decoded text in your application. Reserve `log.file`
  for the file label and `log.encoding` for the upload transport. A picker
  preserves CR, LF and CRLF inside the file by encoding multiline UTF-8 as
  URL-safe Base64, which adds about a third. A paste goes through the
  browser's normal textarea line ending conversion. Type hints only filter
  the picker. Treat the submitted name as display text and check the data.
- Use `sprig api @ui/ui.spr --json` to see signatures. Call `app.stop()`
  when a program needs to stop serving without exiting.

## Keep both files after a validation error

```sprig
let csv = ui.FilePicker(accept=".csv,text/csv", placeholder="Choose a CSV or paste it here")
let fields = ui.Fields(values=model.upload)
let inputs = [csv.input("a", "File A", fields), csv.input("b", "File B", fields)]
```

On `main`, use the same picker for both inputs. Save the submitted
`fields.values` in your model when validation fails. On the next render
each input gets its own text and display name. For a blank form, omit the
last argument to `input`. The picker accepts a `limit` in bytes, with the
same 1 MiB default as `ui.upload`.

Read `fields.get("a")` for the text and `fields.file_name("a", "Pasted CSV")`
for its label. The fallback covers a missing or empty name. Treat that
label as untrusted text. Check `bytes.utf8_length(fields.get("a"))` against
the decoded limit on the server too. The file picker preserves a leading
U+FEFF. Let the parser for your file format decide whether to consume it.

`fields.select("unit", "Unit", ["kg", "lb"], "Skip")` shows the submitted
choice again. Keep `ui.select` when you want to set the selection yourself.

## Build a table and offer a download

```sprig
let rows = ui.nodes([ui.heading("Stock")])
rows.append(ui.table([ui.text("SKU"), ui.text("On hand")],
    [[ui.text("P-12"), ui.text("6")]]))
rows.append(ui.download("Save CSV", "stock.csv", fn() => "SKU,On hand\r\nP-12,6\r\n"))
return ui.stack(rows)
```

Use `ui.nodes()` for a list you build in a loop. `ui.table` renders column
headers and uses each row's first cell as its row header. Cells can hold
buttons and forms. `ui.disabled("Next")` renders a button without an action.

Inside a form, `ui.select("unit", "Unit", ["kg", "lb"], "kg", "Skip")`
submits the chosen string or an empty value for Skip. Validate the result
against the choices on the server. You can pass a placeholder as the fourth
argument to `ui.field`. For a file picker, `ui.upload` also accepts a file
type hint, initial text and a display name to keep a failed submission
editable. Use the last argument of `events.dialog` to give its submit
button a separate label.

`ui.download` keeps the generator on the server. The link works only in
the current session and page revision. Use a read-only callback, which
can throw `Error`. A failed download returns HTTP 500 without exposing
the error text. Names start with an ASCII letter or digit, can contain
letters, digits, periods, hyphens and underscores, and end with `.csv`,
`.json` or `.txt`. Other names and names over 100 characters become `download.txt`.
The server sends UTF-8 text. Use `csv.encode` for CSV records and
`json.stringify` for a `.json` attachment served as `application/json`.

Try [Rowcheck](../../examples/rowcheck/README.md) to see these controls together.
In a test, `session.download("Save CSV")` returns the generated text and
`session.click("Apply")` submits a form by its confirmation label. Both
require a unique visible control.

## Test a page without a browser

Use the library from this checkout for this section. The copy in the
v0.11.0-beta.1 ZIP predates these helpers. Save this as `tests/counter_test.spr`
and run `sprig test --offline`.

```sprig
import "@ui/ui.spr" as ui

func step(events: ui.View[Int]) -> ui.Node:
    return events.button("Add", 1)

variant Message:
    Move(by: Int)
    Reset

func update(count: Int, message: Message) -> Int:
    match message:
        case Message.Move as change:
            return count + change.by
        case Message.Reset:
            return 0

func view(count: Int, events: ui.View[Message]) -> ui.Node:
    let child = ui.map_messages(events, fn(n: Int) => Message.Move(by=n))
    return ui.row([step(child), ui.heading("Count " + count), events.button("Reset", Message.Reset)])

func exercise() -> Unit throws Error:
    let app = ui.app("Counter", fn() => 0, update, view)
    let session = ui.test_session(app)
    session.click("Add")
    assert(session.model() == 1)
    assert(session.html().contains("Count 1"))
    session.dispatch(Message.Reset)
    assert(session.model() == 0)

exercise()
```

The child sends an `Int`. The parent decides what it means. You can nest
`map_messages` or interleave actions from several children. For optional
children, return an empty list or a list of nodes and join the sections
with `lists.flatten[ui.Node]([[header], rows, [footer]])` from `@std/lists.spr`.
This adds no wrapper to the HTML. For several options, pass a class with
field defaults. See [the component tests](https://github.com/ColinHouse/Sprig/blob/main/tests/ui/controls_test.spr).

Each test session starts with a fresh call to `initial`. It uses the same
page renderer, form decoders and update function as the server. It never
starts the HTTP listener.

- `click` looks for exactly one submit button with that label on the current
  page. A missing or duplicate label throws an error before the update.
  Use the dialog title for its submit button and `"Search"` for a search form.
- For a form, supply the submitted values yourself, for example
  `session.click("Save", {"name": "Ada"})`. The map is the entire submission.
  The test does not type into fields, run browser scripts or check cookies.
- `dispatch` sends a typed message directly. After either operation, inspect
  `model()` or `html()`. The page revision is fixed so you can compare output.
  For a standalone escaped fragment, call `ui.render_html(ui.text("<hello>"))`.
  A fragment has no live handlers.

## Updating a view

Existing calls to `ui.field`, `ui.upload` and `events.dialog` still work.
If you construct `Node` variants directly, supply the new `placeholder` in
`Field`, `accept`, `value` and `file` in `Upload`, and `confirm` in `Dialog`.
If you match on `Node`, add cases for `Select`, `Table`, `Disabled` and
`Download`. Using the component functions avoids depending on the payloads.

## Where this works

Use this for a local tool you run yourself. The app binds IPv4 loopback only.
It serves HTML, CSS and the optional file and clipboard script locally. A
form posts to the current page's handler and redirects to a fresh document.
The browser needs native popover support for dialogs. Basic forms and
disclosures work with scripts disabled. Each action
renders a complete page. Live updates, DOM patches and a JavaScript
compiler backend are deferred.

The process keeps the latest page and model for up to eight browser sessions,
evicting the oldest on the next visit. Tabs in a browser share a session.
A stale or repeated action returns 409. Reopen the root URL to get the latest
page. A process restart drops the state. UI updates run one at a time, so
keep handlers short. There is no user authentication or persistent storage.
Don't put this server behind a public proxy or include secrets in its pages.
