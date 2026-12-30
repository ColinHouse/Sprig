# sprig-ui

Write a page, describe the messages its controls send and return a new model
for each message. This counter needs only Sprig.

```sprig
import "@ui/ui.spr" as ui

func view(count: Int, events: ui.View[Int]) -> ui.Node:
    return ui.row([events.button("Subtract", -1), ui.heading("Count " + count), events.button("Add", 1)])

let counter = ui.app[Int, Int]("Counter", fn() => 0, fn(n: Int, delta: Int) => n + delta, view)
print("http://127.0.0.1:" + counter.start() + "/")
```

Add a path dependency to your project's `sprig.toml`. Adjust the path to your
checkout. Keep `sprig-web` next to `sprig-ui`. Use the compiler in the same checkout or in the v0.11.0-beta.1 SDK.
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
  limit and validate the decoded text in your application.
- Use `sprig api @ui/ui.spr --json` to see signatures. Call `app.stop()`
  when a program needs to stop serving without exiting.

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
    let app = ui.app[Int, Message]("Counter", fn() => 0, update, view)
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
