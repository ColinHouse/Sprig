# Rowcheck

```sh
python3 scripts/build.py
cd examples/rowcheck
../../bin/sprig resolve
../../bin/sprig run --offline
```

Run these commands from the repository root. Use the checkout's compiler.
The published v0.11.0-beta.1 SDK predates Rowcheck. The first resolve needs
network access for the CSV library's Maven dependencies.

Open the printed `http://127.0.0.1:…/` address. With no arguments, you get
sample data. The first order, `ORD-1048`, shows `128.00` in orders and `118.00`
in payouts. Enter a note and click **Mark reviewed**. **Next issue** takes
you to a missing payout. Open `ORD-1051` to see both orders with the same ID.
You can inspect all three source records before deciding what to do.

## Check your own files

1. Click **Import CSVs**. Choose two UTF-8 CSVs, or paste them with their
   header rows. Each file can have up to 1 MiB, 10,000 data rows and 32
   columns. Use the picker when line endings inside quoted cells matter.
2. Click **Choose columns**. Select a key on each side. When you change a key,
   click **Apply settings** to refresh the column choices. Map the fields
   you want to compare. For example, map `Stock` to `Count` and choose
   **Decimal** to treat `12` and `12.00` as equal. Use **Exact** for text and
   **Trim** to ignore outer whitespace. **Skip** excludes a column.
3. Click **Apply settings** to replace the current review. **Cancel import**
   keeps the old one. A missing column or malformed decimal leaves the new
   comparison uncommitted. **Match settings** lets you change the preview
   later without losing progress. Changing the rules starts a fresh review.
4. Use **Needs review** to work through the differences. Search keys, compared
   values and saved notes with Enter. Use **Save note** to correct a note or
   **Reopen** to put the key back in the queue. No action writes to either file.
5. Click **Export CSV** before you switch inputs or stop the server with
   Ctrl+C. The download includes every source record, even when filtered.
   Import keys as text in a spreadsheet. Formula-like cells get a leading
   apostrophe. Keep an unedited copy of the export.

To resume, open the same two files with the same filenames, columns and
rules, click **Resume review**, choose the export and click **Restore notes**.
A conflicting note or a changed comparison stops the restore. Only exports
up to 8 MiB can be restored. Notes live in the local process until you
export. Tabs in the same browser share a session. Use a browser with native
popover support. The page makes no calls to an external service.

## Check next week's files

```sh
../../bin/sprig run --offline -- --check rowcheck-rules.json orders.csv payouts.csv
```

Apply your settings and click **Save rules**. Run the command from
`examples/rowcheck` with the paths to the downloaded JSON and two new CSVs.
The JSON contains column names and the applied settings. It leaves out file
names, data rows and notes. You can also choose the JSON under **Import CSVs**
→ **Saved rules (optional)**. Check the proposed matches before applying them.

The command writes one JSON summary to standard output. For example,
`{"keys":12,"issues":6}` counts each key once, even if it occurs several times.
A duplicate, a changed value or a key present on just one side counts as one
issue for that key. You can distinguish these outcomes in a script.

| Exit | Result |
| --- | --- |
| `0` | Every key matches. Two empty tables also give zero issues. |
| `1` | The comparison found at least one issue. |
| `2` | Check the arguments, rules or input files. Read the error on standard error. |

Keep the columns named in the rules. Extra columns stay skipped, and you
can reorder columns in either file. Rules use the same exact, trimmed and
decimal comparisons as the page. For a saved review of the original files,
keep the CSV export too.

## Start with a pair of paths

```sh
../../bin/sprig run --offline -- orders.csv payouts.csv
```

Both files need `Order ID`, `Customer`, `Amount` and `Currency`.
The [entry point](src/main.spr) sets those rules. Change the plan or use
the import dialog for different columns.

## Use the comparison without the page

```sh
../../bin/sprig run src/inventory.spr --offline
```

[The inventory check](src/inventory.spr) compares two small tables with
different headings. You get `B2 — Changed` and `C3 — Only B`. Read the
[sprig-reconcile guide](../../libraries/sprig-reconcile/README.md) to use
your own data or embed a review in a Sprig app.
