# sprig-reconcile

```sprig
import "@reconcile/reconcile.spr" as rec

let plan = rec.Plan(key="SKU", other_key="Code", fields=[
    rec.field("Product", rec.Rule.Trim, "Item"),
    rec.field("Stock", rec.Rule.Number, "Count")
])
let report = rec.compare(rec.read("store.csv"), rec.read("shelf.csv"), plan)
for issue in report.items.filter(fn(row) => row.status != rec.Status.Matched):
    print(issue.key + " — " + rec.label(issue.status))
```

Use the same comparison for a scheduled check or a local review. Add two
lines to open a review queue with a detail pane, notes, import and export.

```sprig
let app = rec.app("Inventory", report)
print("http://127.0.0.1:" + app.start() + "/")
```

Open the printed address. Press Ctrl+C to stop the program. The inputs stay
unchanged. See [Rowcheck](../../examples/rowcheck/README.md) for a complete
order review and [inventory.spr](../../examples/rowcheck/src/inventory.spr)
for a check you can run without a browser or input files.

## Use the checkout

Build the compiler with `python3 scripts/build.py` at the repository root.
The v0.11.0-beta.1 ZIP predates this library and the shorter callback syntax.
In a project under `examples/`, add this to `sprig.toml`. Adjust the path if you
keep your project elsewhere.

```toml
[[dependency]]
name = "reconcile"
path = "../../libraries/sprig-reconcile"
```

Keep `sprig-csv`, `sprig-ui` and `sprig-web` alongside `sprig-reconcile`.
Run `../../bin/sprig resolve` once to fetch the locked CSV dependencies.
You can then run `../../bin/sprig run --offline`. The package is available by
path in this checkout. It has no registry entry.

## Set the matching rules

- `rec.parse(text, name)` reads comma-separated CSV with a header. `name` is a
  display label. Only `rec.read(path)` opens a file. Each file can have up to
  1 MiB of UTF-8 text, 10,000 data records and 32 columns. A quoted field can
  contain newlines. A blank header, repeated name, missing cell, extra cell
  or NUL character stops the import. An empty table still needs its header.
- If you already have rows, use `rec.Source(name="store", columns=["SKU",
  "Stock"], rows=[["001", "12"]])`. The same row and column limits apply.
  Use a nonblank single-line name of up to 255 characters and headers of up
  to 96 characters.
- Each side needs one nonblank, single-line key of up to 200 characters.
  Keys use exact text. `001`, `1` and `1 ` are three keys. Leave out `other_key`
  when the names agree. Map at least one non-key field and use each column
  once. The optional `preview` is a field name from A.
- `rec.field("Currency")` compares the original strings. `Rule.Trim` removes
  outer whitespace for the comparison. `Rule.Number` (Decimal in the UI)
  compares decimal values, so `12` and `12.00` match. Empty cells, exponents
  and malformed numbers fail with a file, record and field. Use at most 256
  characters after trimming. There is no rounding, currency conversion or
  automatic tolerance.

## Run the same rules on another pair of files

```sprig
let plan = rec.read_plan("rowcheck-rules.json")
let next = rec.compare(rec.read("store.csv"), rec.read("shelf.csv"), plan)
print(next.issues)
```

Click **Save rules** next to **Match settings** to download your applied
plan. Use `rec.export_plan(plan)` to produce the same JSON from a script.
`rec.parse_plan(text)` reads JSON you already have in memory. Both readers
accept UTF-8 text up to 64 KiB, including an optional leading byte-order mark.

The file contains column names, pairings, comparison rules and the preview
selection. Check the column names before sharing it. It leaves out file
names, data rows and notes. Each field keeps its place in the saved order,
even if the input columns move. A new column stays skipped until you add it.
If a required column disappears, the comparison stops and names the column.

Version 1 requires `version`, `key`, `other_key`, `fields` and `preview`. An
empty `other_key` uses `key` on both sides. An empty `preview` picks the first
field. Each of the 1–31 fields has a `name`, `other` and `rule` (`Exact`,
`Trim` or `Decimal`). Unknown properties, repeated columns and unsupported
versions raise `Error`. To recover review notes for the same pair of inputs,
use **Export CSV** and **Resume review**.

## Read a result

`report.issues` counts keys that need a decision. `report.items` puts those
keys first, then matches. Each group is sorted by the text key.

| Status | What you can inspect |
|---|---|
| `Changed` | One record on each side. `item.differences` lists the fields from A that differ. |
| `OnlyA` or `OnlyB` | A single record without a partner. |
| `Duplicate` | More than one record on either side, even when the other side is empty. You get all occurrences in source order. |
| `Matched` | One record on each side and all selected fields agree. |

`item.a` and `item.b` hold lists of records. `record.number` counts logical CSV
records starting with header 1. `record.values` keeps original strings in
**plan order**. Use `report.preview` to pick the preview value by index.
Comparison groups by key and never pairs up repeated rows arbitrarily.

## Save and restore

```sprig
let saved = rec.export_csv(report, {"B2": "Check delivery note", "C3": ""})
let notes = rec.restore_csv(report, saved)
assert(notes["B2"] == "Check delivery note")
```

This example uses the two issue keys in `inventory.spr`. Map entries mark
issues as reviewed, even with an empty note. Use a single line of up to 500
characters. An unknown or matched key, a NUL or an invalid note is an error.

The CSV has one row per input record, including matches and every duplicate.
It lists the key, result, review state, note, changed fields, side, filename,
record number and selected values. Values that look like spreadsheet formulas
get an initial apostrophe. An existing initial apostrophe is doubled. Import
identifiers as text to keep leading zeros. Keep the original export to resume.

`restore_csv` accepts up to 8 MiB. Export size can exceed that if long notes or
filenames repeat many times. The first row carries a comparison ID derived
from both tables, including unselected cells, and the ordered column mappings
and rules. Restore checks the exported columns, records, names and ID. A new
preview or search has no effect. This check catches a mix-up. Anyone who can
edit a report can change its notes, so use exports you trust.

## Embed the review

`rec.app` binds to `127.0.0.1`. It keeps up to eight sessions in memory. Tabs
in the same browser share one session. A restart or eviction drops the notes.
Export before leaving and keep both inputs. The form limit is 12 MiB to allow
for the encoded upload.

You can also use `rec.Review` as part of your model. Pass its messages to
`rec.update`, render `rec.view` with `ui.map_messages` and include `rec.css`.
See [the session tests](tests/review_test.spr) for examples of imports,
review actions and downloads without a browser. After resolving this project, run
`../../bin/sprig test --offline` here.
