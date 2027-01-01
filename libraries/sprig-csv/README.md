# sprig-csv

Run `sprig add csv` in your project. This text-only CSV library uses
Apache Commons CSV 1.14.1. You can also use the source in the SDK, as
the bundled example does.

```toml
[[dependency]]
name = "csv"
path = "../../libraries/sprig-csv"
```

Run `sprig resolve` once to resolve Commons CSV and its transitive JVM
libraries. The generated lock pins their hashes; subsequent runs can use
`--offline` after the dependencies have been cached.

```sprig
import "@csv/csv.spr" as csv

let table = csv.parse("name,note\r\n世界,\"tea, cake\"\r\n")
print(table.cell(0, "note"))
let note = table.column_index("note")
for row in table.rows:
    print(row[note])
let output = csv.encode(table)
```

In v0.11.0-beta.1, `parse`, `read`, `encode` and `write` default to `csv.Format()`
(comma separator, first row as headers). Pass an explicit format to change
the delimiter or read a table without headers.

The complete [runnable example](../../examples/csv/README.md) creates a table,
writes UTF-8 CSV, reads it back and accesses cells by header without Java imports.

## API

| Value or function | Contract |
|---|---|
| `Format(delimiter=",", header=true, max_rows=0, max_columns=0)` | Delimiter is exactly one Unicode code point except quote, CR, LF or NUL. Tabs and semicolons work. `header` explicitly controls reading/writing the header record. |
| `Table(headers, rows)` | `headers: List[String]`, `rows: List[List[String]]`. Values remain text; numbers, dates, booleans and `null` text are never inferred. |
| `table.cell(row, column)` | Zero-based data row and exact case-sensitive header name. Unknown names and invalid row indices throw `CsvError`. |
| `table.column_index(column)` | The position of that header's cells in each row, for reading a column in a loop: `row[index]`. An unknown name throws `CsvError`. |
| `parse(source, format)` | Materializes a CSV string into a table. |
| `encode(table, format)` | Returns a CSV string with CRLF record terminators, including the last record. |
| `read(path, format)` | Reads the entire file as strict UTF-8 and parses it. |
| `write(path, table, format)` | Validates and encodes before replacing the UTF-8 file. |

All operations that can fail declare `throws Error`. `CsvError` conforms to
`Error`; it has `message: String` and `cause: java.lang.Throwable?`. Catch it as
`csv.CsvError` when the original Java exception or nested CSV error is needed.
The cause is an explicit API field, not Java's `Throwable.getCause()` chain.
Validation failures have no cause; read/write wrappers retain their inner error.
Parse failures include the attempted record and current physical line plus the
upstream parser explanation. A message gives the reason in words, such as
`CSV read orders.csv: no such file`; the Java exception and its class name are
in `cause`, not in the text. Header and width failures identify the column or
record; file failures also identify the path. No partial table is returned.

## CSV behavior

- With `header=true`, the first record supplies the headers and is excluded
  from `rows`. Missing headers (including an empty file), names empty after
  ASCII whitespace trimming, and duplicate exact names are errors. Names are
  otherwise preserved, including surrounding spaces; `Name` and `name` differ.
- Each data record must have exactly as many cells as the header. Missing and
  extra cells are errors, rather than silently padded or discarded.
- With `header=false`, every record is data and `headers` is empty. Ragged
  records are allowed. Encoding omits `table.headers` in this mode.
- A blank line is one record with one empty cell. Blank lines are retained;
  consequently they fail the width check under a multi-column header. An
  empty input without headers has zero records. A final line terminator does
  not create an extra blank record. A zero-cell row cannot be encoded; use
  `[""]` for a record containing an empty cell.
- Double quotes enclose cells containing delimiters or newlines; doubled
  quotes represent a literal quote. LF, CRLF and CR separate input records.
  Embedded newlines and unquoted whitespace are preserved. Commons CSV also
  accepts a quote inside an unquoted cell as literal text, and whitespace
  between a closing quote and delimiter/record ending. Unterminated quoted
  cells and other trailing characters after a closing quote are errors.
- One leading U+FEFF (UTF-8 BOM) is removed on input. Output has no BOM.
  On `main`, if your first header or headerless cell starts with U+FEFF,
  `encode` quotes the field so the character survives a round trip.
  Invalid UTF-8 file input is an error. Quotes, comments and null markers have
  no additional configurable dialect rules; backslash does not escape quotes.

## Memory, resources and limits

```sprig
let table = csv.parse(source, csv.Format(max_rows=10000, max_columns=32))
```

On `main`, use `max_rows` and `max_columns` to reject an oversized input.
The first limit counts data records, including quoted multiline records
as one each. The second includes the header. Both default to zero for
unlimited input. Negative values are errors. These limits apply to `parse`
and `read` only. The published v0.11.0-beta.1 SDK predates these fields.

The parser checks records one at a time and stops at the first excess.
Your text, each record being parsed and the returned table still need to
fit in memory. Limit input bytes separately before reading a file or
accepting an upload. `encode` builds the complete output string in memory.

The package closes its parser/printer and file resources before returning or
throwing. Returned tables hold no reader or file handle. `write` follows the
same file policy as `@std/files.atomic_write_utf8`: it follows a destination
symlink, writes a temporary sibling, then replaces the target, using an atomic
rename where supported with a non-atomic fallback and no fsync guarantee.
Validation never touches the destination. An I/O failure is reported, and the
underlying helper cleans up temporary files. Existing parent directories are
required.

Commons CSV, Commons IO and Commons Codec are Apache-2.0 dependencies resolved
from Maven; no third-party source or JAR is vendored. See
[third-party notices](../../THIRD_PARTY_NOTICES.md).

Run the package contract from the repository root after building:

```sh
python3 tests/csv/check_csv.py
# After its first successful resolution:
python3 tests/csv/check_csv.py --offline
```
