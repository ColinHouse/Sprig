# sprig-ui

Write a page, describe the messages its controls send and return a new model
for each message. This counter needs only Sprig.

```sprig
import "@ui/ui.spr" as ui

func view(count: Int, events: ui.View[Int]) -> ui.Node:
    return ui.row([events.button("Subtract", -1), ui.heading("Count " + count), events.button("Add", 1)])

let counter = ui.App[Int, Int](title="Counter", initial=fn() => 0, update=fn(n: Int, delta: Int) => n + delta, view=view)
print("http://127.0.0.1:" + counter.start() + "/")
```

Add a path dependency to your project's `sprig.toml`. Adjust the path to your
checkout. Keep `sprig-web` next to `sprig-ui`. This development version needs
the compiler on `main` and has no registry release yet.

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

## Where this works

Use this for a local tool you run yourself. The app binds IPv4 loopback only.
It serves HTML, CSS and the optional file and clipboard script locally. A
form posts to the current page's handler and redirects to a fresh document.
The browser needs native popover support for dialogs. Basic forms and
disclosures work with scripts disabled. There is no client-side Sprig compiler.

The process keeps the latest page and model for up to eight browser sessions,
evicting the oldest on the next visit. Tabs in a browser share a session.
A stale or repeated action returns 409. Reopen the root URL to get the latest
page. A process restart drops the state. UI updates run one at a time, so
keep handlers short. There is no user authentication or persistent storage.
Don't put this server behind a public proxy or include secrets in its pages.
