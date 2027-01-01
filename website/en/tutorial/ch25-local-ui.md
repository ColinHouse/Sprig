# 25. Give a program a local web page

Suppose you're testing an app by hand. After each check you click **Pass** or **Fail** to update a tally. At the start of the next round you click **Clear**.

You'll build those three buttons. First you'll test the counting rules in your terminal. Then you'll connect a browser and see how the same approach works in a tool that reads real test logs.

## 25.1 Create a project

Open a terminal in the directory where you keep your projects. Set `SDK` to the directory that contains `bin` and `libraries`. If you used the installer in [chapter 1](/en/tutorial/ch01-tools), run this command.

```bash
SDK="$HOME/.sprig/current"
```

If you unpacked v0.11.0-beta.1 by hand, use the extracted directory instead. For example, if you unpacked it here, set `SDK="$PWD/sprig-v0.11.0-beta.1-jdk"`.

```bash
export PATH="$SDK/bin:$PATH"
sprig version
sprig init tally
cd tally
sprig add ui --path "$SDK/libraries/sprig-ui" --offline
```

Look for `sprig-compiler 0.11.0-beta.1` in the version output. The last command names the local library `ui`. You'll use that name in an import. The SDK includes `sprig-ui`, so you can add it by path.

## 25.2 Write the counting rules

Create `src/tally.spr`.

<<< @/snippets/book/ch25_tally/src/tally.spr

`Tally` holds two numbers. `Action` lists the three things a user can do. `update` takes the previous tally and the latest action and returns the next tally.

Look at the `Pass` branch. `.with(passed=...)` changes the number of passes and keeps the number of failures. `Clear` calls `Tally()` to start both fields at their defaults. If you add a fourth action later, the compiler will point to any `match` that hasn't handled it.

## 25.3 Try the rules in a terminal

Create `src/check.spr` to simulate a click on **Pass** followed by a click on **Fail**. Run it with `sprig run src/check.spr --offline`.

<<< @/snippets/book/ch25_tally/src/check.spr

```text
Passed 1, failed 1
```

The first `assert` checks that the initial tally hasn't changed. The second checks the combined result. The last checks that clearing the tally returns a value equal to the starting value. A mistake in any of these steps shows up before you open the browser.

## 25.4 Connect the buttons

Replace the contents of `src/main.spr` with this program.

<<< @/snippets/book/ch25_tally/src/main.spr

`ui.heading` displays the current counts. `ui.row` puts the buttons side by side. Read the two arguments of the first `events.button` as “write Pass on the button and send `Action.Pass` when someone clicks it.”

The two type arguments to `ui.app` are the state and the message. The three arguments after the title tell it how to start, how to handle an action and how to draw the next page. `app.start()` chooses an available port and returns its number.

```bash
sprig check --offline
sprig run --offline
```

Open the `http://127.0.0.1:PORT/` address printed in the terminal. Click **Pass** twice, then **Fail** once. You'll see `Passed 2, failed 1`. Click **Clear** to set both counts back to zero. Press Ctrl+C in the terminal to stop the server.

Sprig builds the page on your computer and keeps the counts in memory. Reloading the page keeps your session's counts. Stopping the program loses them. If you open two tabs in the same browser and change one, submitting the older page returns 409. Open the root address printed in the terminal again to see the current counts.

## 25.5 Try Gateboard

The SDK includes a test log viewer. Run these commands in the same terminal, including the parentheses. When you press Ctrl+C to stop Gateboard, you’ll be back in `tally` for the exercise.

```bash
(
  cd "$SDK/examples/gateboard" || exit 1
  sprig resolve --offline && sprig run --offline
)
```

Open the address it prints. Click **Failed**. The one remaining row shows its output by default. The screenshot shows the built-in sample data.

![A sample Gateboard run with 17 passes, one failure and the error output expanded](/gateboard.png)

Click **Open log**, paste these three lines, then click **Open log** in the dialog.

```log
== Parser == ok (1.2s)
summary: 1 gates/cases passed, 0 failed
wall time: 1.2s with --jobs 1
```

Click **Compare** and paste the same log with both instances of `1.2s` changed to `0.8s`. Confirm, then click **Slower**. You should see `Parser` with a change of `+0.4s`. Gateboard subtracts the previous duration from the current one.

For real data, load the output of `python3 scripts/test.py` from a Sprig checkout. Parallel checks overlap, so their durations often add up to more than the elapsed time. Checks that only contribute to the pass count have no individual timing and get no row.

Open [Gateboard's update function](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/examples/gateboard/src/model.spr). Sorting, searching, filtering and loading a file are all messages. Its `update` works just like the one in your tally.

## 25.6 Use the same inventory check in a script and a page

This section uses `main`. You can run the counter and Gateboard above with
v0.11.0-beta.1. Follow the [example setup](/en/examples) to build Sprig from
source. In `examples/rowcheck`, run `../../bin/sprig run src/inventory.spr --offline`.

<<< @/../examples/rowcheck/src/inventory.spr

The store calls its key `SKU` and the shelf count calls it `Code`. Pair them
and compare `Stock` with `Count` as decimals. For `A1`, `12` and `12.0` match.
You’re three units short on `B2`, and `C3` appears only on the shelf. The
program prints `B2 — Changed` and `C3 — Only B`. You can write `fn(item)`
because `filter` already knows the element type.

Append two lines to that file and run it again. Open the address it prints.
The `sprig-ui` page gets the same `audit` you just computed.
[`sprig-reconcile`](https://github.com/ColinHouse/Sprig/tree/main/libraries/sprig-reconcile)
handles imports, filtering, notes and downloads.

```sprig
let app = rec.app("Inventory", audit)
print("http://127.0.0.1:" + app.start() + "/")
```

Click **Save rules** to keep the column names and matching rules. Next time you import two CSVs, choose the JSON under **Saved rules (optional)**. Check the mapping before you apply it. In a script, pass the `Plan` you get from `rec.read_plan("rowcheck-rules.json")` to `rec.compare`.

## 25.7 Keep both files when one needs fixing

Try importing two CSVs into Rowcheck on `main`. Give the second file a row
with a missing cell. When the form reopens, both texts are still there.
Fix the second one and submit again.

Here’s the part of [the import form](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-reconcile/src/forms.spr)
that restores the fields.

```sprig
let csv = ui.FilePicker(accept=".csv,text/csv,text/plain", placeholder="Choose a CSV or paste it here")
let values = ui.Fields(values=model.upload)
let pair = ui.box([csv.input("a", "File A", values), csv.input("b", "File B", values)], "file-pair")
```

Both inputs share the same picker settings. Their names, `"a"` and `"b"`,
keep the two texts separate. Read `fields.get("a")` for the first text and
`fields.file_name("a", "file-a.csv")` for a display label. Treat the label
as untrusted text. Check `bytes.utf8_length(fields.get("a"))` on the server
even if you set a byte limit on the picker.

If validation fails, [save the submitted fields](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-reconcile/src/review.spr)
in `model.upload` and leave the active comparison alone. In the column
form, `values.select("key_a", "Key for A", columns)` restores the submitted
column the same way. Check it against the actual column names before using it.

## Summary

- Write and test `update` first, then connect the buttons to messages.
- Use `.with(...)` to keep the other fields. Use the constructor to restore defaults.
- `sprig-ui` is for local tools. It listens only on the loopback address and holds up to eight sessions.

## Exercise

Add an **Undo pass** button. Start by adding a case to `Action` and run `sprig check`. Where does the compiler point? Implement that case so the number of passes can never become negative. Then verify in `src/check.spr` that undoing at zero keeps the count at zero and leaves the number of failures alone.

::: details Answer
Adding `UndoPass` alone gives you `SPR-MATCH-NONEXHAUSTIVE` at the `match` in `update`. Add the marked lines in `src/tally.spr`. Leave out the leading `+` when copying.

```diff
     Fail
     Clear
+    UndoPass

         case Action.Clear:
             return Tally()
+        case Action.UndoPass:
+            if state.passed == 0:
+                return state
+            return state.with(passed=state.passed - 1)
```

In `src/main.spr`, insert `events.button("Undo pass", tally.Action.UndoPass),` before the **Clear** button. Keep the trailing comma between the two buttons.

Append these assertions to `src/check.spr` and run `sprig run src/check.spr --offline`. The second assertion starts with one pass and one failure in `two`. Only the failure should remain.

```diff
+assert(tally.update(start, tally.Action.UndoPass) == start)
+assert(tally.update(two, tally.Action.UndoPass) == tally.Tally(failed=1))
```
:::

The previous chapter is [the expense tracker](/en/tutorial/ch24-project-ledger). Keep the [standard library](/en/reference/projects/standard-library) and [diagnostic codes](/en/tutorial/appendix-b-error-codes) handy as you build your own project.
