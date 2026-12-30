# Gateboard

From a built Sprig checkout, open a sample test run.

```sh
cd examples/gateboard
../../bin/sprig resolve --offline
../../bin/sprig run
```

Open the printed `http://127.0.0.1:…/` address. **Sample data** marks the
built-in example. Click **Failed** to see just the failures. Expand a row to
read its output and copy the part you need. Press Enter in **Find a gate** to
filter names. **Duration** reverses the sort.

Run `../../bin/sprig test --offline` here to exercise the search, comparison
dialog and sort controls without opening a browser. The test starts with
one SQLite row, filters for HTTP and checks that sorting keeps the row hidden.

To capture a real run, use `python3 scripts/test.py | tee current.log` in the
repository root. In a shell script enable `pipefail` so a failed test still
fails the script. **Open log** reads a UTF-8 file or pasted output and clears
the previous baseline. **Compare** sets an earlier log as the baseline. You
can also start with both logs, current first, from this directory.

```sh
../../bin/sprig run -- ../../current.log ../../earlier.log
```

- The delta is the current duration minus the earlier duration for the same
  gate name. A dash means the comparison is missing. **Slower** shows positive
  deltas. The chart shows up to 18 of the slowest gates, or four on a narrow
  screen. The table below it includes every timed gate that matches your filter.
- The runner prints a time for each suite and each failed per-file check.
  Passing per-file checks count toward **Passed**, but have no individual
  timing, so they do not get a row. Parallel tasks overlap. The wall time
  comes from the runner and can differ from the sum of the rows.
- A log that stops before the final timing is labeled **Incomplete log**.
  Use one run per file, up to 1 MiB and 1,000 timed gates, with unique names.
  Input can include GitHub Actions UTC timestamps. The input format is the
  output of `scripts/test.py` or `scripts/test-affected.py`, including the
  `== name == ok (1.2s)` and `FAIL: name (1.2s)` lines.
- Logs stay in the local process and your browser. Stop the server with
  Ctrl+C. Only the optional command-line arguments open paths on the server.

The application is built with [sprig-ui](../../libraries/sprig-ui/README.md).
Read `src/main.spr` first, then `model.spr` for the messages and `view.spr` for
the components. The example has no application JavaScript, npm install or
external service.
