#!/usr/bin/env python3
"""json_output reads a command's standard output as JSON and, when it is not JSON, says what it was.

A suite that only called json.loads reported the position of the failure and
nothing else (#267: "Expecting ',' delimiter: line 1 column 7 (char 6)"), so
the line that broke the output was lost. These checks use finished commands
made by hand; no compiler is started."""
import json
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from json_output import json_output  # noqa: E402

FAILURES = []
COUNT = 0


def check(name, ok, detail=""):
    global COUNT
    COUNT += 1
    print(("pass " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(f"{name}: {detail}")


def finished(stdout, stderr="", returncode=0, args=("sprig", "check", "case.spr", "--json")):
    return subprocess.CompletedProcess(list(args), returncode, stdout, stderr)


def failure_of(result):
    try:
        json_output(result)
    except json.JSONDecodeError as error:
        return error
    return None


def main():
    check("json-is-returned", json_output(finished('{"diagnostics": [1, 2]}\n')) == {"diagnostics": [1, 2]})
    check("bytes-are-read", json_output(finished(b'{"ok": true}')) == {"ok": True})

    # The output #267 inferred: a line of the JVM's own logging before the JSON.
    warning = "[0.004s][warning][perf,memops] Cannot use file /tmp/hsperfdata_runner/1234 because it is locked by another process (errno = 11)"
    error = failure_of(finished(warning + '\n{"diagnostics": []}\n', "note on standard error\n", 1))
    text = str(error)
    check("not-json-raises-the-decoder-error", isinstance(error, json.JSONDecodeError), repr(error))
    check("report-keeps-the-decoder-message", text.startswith("Expecting ',' delimiter: line 1 column 7 (char 6)"), text)
    check("report-names-the-command-and-exit", "sprig check case.spr --json" in text and "exit status 1" in text, text)
    check("report-shows-standard-output", warning in text and '{"diagnostics": []}' in text, text)
    check("report-shows-standard-error", "note on standard error" in text, text)
    check("report-shows-the-line-that-stopped-the-decoder", "line 1: " + repr(warning) in text, text)
    # The decoder's own fields stay usable by a caller that catches the error.
    check("error-keeps-position", error is not None and (error.pos, error.lineno, error.colno) == (6, 1, 7), repr(error))

    empty = str(failure_of(finished("", "sprig: i/o error\n", 2)))
    check("empty-output-is-said", "standard output: empty" in empty and "sprig: i/o error" in empty, empty)
    check("empty-standard-error-is-said", "standard error: empty" in str(failure_of(finished("oops\n"))), "")

    # A long stream keeps its beginning and its end, and says how much is left out.
    long = str(failure_of(finished("x" * 50_000 + "\nEND OF OUTPUT\n")))
    check("long-output-is-shortened", len(long) < 30_000 and "characters omitted" in long and "END OF OUTPUT" in long,
          str(len(long)))
    # Bytes that are not UTF-8 are reported, not a second failure.
    check("undecodable-bytes-are-reported", "caf" in str(failure_of(finished(b"caf\xe9 \xff\n", b"\xfe\n"))), "")

    print(f"json output: {COUNT - len(FAILURES)} passed, {len(FAILURES)} failed")
    for failure in FAILURES:
        print("  " + failure)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
