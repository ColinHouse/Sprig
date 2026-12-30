#!/usr/bin/env python3
"""Runtime failure UX: stable codes, wrapped messages, source ranges, stack opt-in."""
import json
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
passed = 0
failed = []


def call(*args):
    return subprocess.run([str(SPRIG), *map(str, args)], text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)


def verify(name, ok, detail=""):
    global passed
    if ok:
        passed += 1
    else:
        failed.append(name)
        print(f"FAIL {name}: {detail[:800]}")


CASES = {
    "assert-compare": (
        'let it = 1\nlet want = 4\nassert(it + 2 == want)\n',
        "SPR-RUNTIME-ERROR", "Uncaught Error: assertion failed: it + 2 == want\n  it + 2 = 3\n  want = 4",
        "sprig-error", 3),
    "overflow": (
        "let big: Int = 9223372036854775807\nprint(big + 1)\n",
        "SPR-RUNTIME-EXCEPTION", "Numeric error: Int addition overflow", "checked-arithmetic", 2),
    "bytes-index": (
        'import "@std/bytes.spr"\nprint(bytes.from_utf8("ab").byte_at(4294967296))\n',
        "SPR-RUNTIME-EXCEPTION", "Bytes index 4294967296 is out of bounds for length 2", "bytes-bounds", 2),
    "bytes-slice": (
        'import "@std/bytes.spr"\nprint(bytes.from_utf8("ab").slice(-1, 1))\n',
        "SPR-RUNTIME-EXCEPTION", "Bytes slice [-1, 1) is out of bounds for length 2", "bytes-bounds", 2),
    "string-index": (
        'print("abc"[10])\n',
        "SPR-RUNTIME-EXCEPTION", "String index 10 is out of bounds; the string has 3 code points",
        "string-bounds", 1),
    "string-slice": (
        'print("abc".substring(1, 9))\n',
        "SPR-RUNTIME-EXCEPTION", "String slice [1, 9) is out of bounds; the string has 3 code points",
        "string-bounds", 1),
    "list-index": (
        "let xs: List[Int] = [1, 2]\nprint(xs[5])\n",
        "SPR-RUNTIME-EXCEPTION", "List index 5 is out of bounds; size is 2", "list-bounds", 2),
    "uncaught-error": (
        'func fail() -> Int throws Error:\n    throw Error("bad input")\nprint(fail())\n',
        "SPR-RUNTIME-ERROR", "Uncaught Error: bad input", "sprig-error", 2),
    "program-exit": (
        "import java.lang.System\nSystem.exit(3)\n",
        "SPR-PROGRAM-EXIT", "Program exited with status 3", None, None),
    # A following statement must not take over the failing statement's range:
    # every case above fails in the last statement, which hid an off-by-one.
    "overflow-before-next-statement": (
        "let big: Int = 9223372036854775807\nlet next = big + 1\nprint(next)\n",
        "SPR-RUNTIME-EXCEPTION", "Numeric error: Int addition overflow", "checked-arithmetic", 2),
    "list-index-before-next-statement": (
        "let xs: List[Int] = [1, 2]\nlet value = xs[5]\nprint(value)\n",
        "SPR-RUNTIME-EXCEPTION", "List index 5 is out of bounds; size is 2", "list-bounds", 2),
    # A function, method default or lambda can run before a later top-level
    # binding is initialized; that use must fail instead of seeing 0 or null.
    "init-order-int": (
        "func double_limit() -> Int:\n    return limit * 2\n\nlet early = double_limit()\n"
        "let limit: Int = 21\nprint(early)\n",
        "SPR-RUNTIME-EXCEPTION", "Top-level 'limit' was used before its initializer ran", "init-order", 2),
    "init-order-string": (
        'func greet() -> Int:\n    return name.length()\n\nlet n = greet()\nlet name: String = "sprig"\nprint(n)\n',
        "SPR-RUNTIME-EXCEPTION", "Top-level 'name' was used before its initializer ran", "init-order", 2),
    "init-order-write": (
        "func bump() -> Unit:\n    counter += 1\n\nbump()\nvar counter: Int = 0\nprint(counter)\n",
        "SPR-RUNTIME-EXCEPTION", "Top-level 'counter' was used before its initializer ran", "init-order", 2),
    "init-order-field-default": (
        "class Config:\n    let limit: Int = max_limit\n\nlet config = Config()\nlet max_limit: Int = 10\n"
        "print(config.limit)\n",
        "SPR-RUNTIME-EXCEPTION", "Top-level 'max_limit' was used before its initializer ran", "init-order", 4),
    "overflow-mid-function": (
        "func bump(x: Int) -> Int:\n    let y = x + 1\n    return y\n\nprint(bump(9223372036854775807))\n",
        "SPR-RUNTIME-EXCEPTION", "Numeric error: Int addition overflow", "checked-arithmetic", 2),
    # Top-level statements that cannot end normally. The generated start writes its
    # state after them, and javac rejects a statement it can prove is never reached:
    # after a throw, after a loop without an exit, after branches that all throw.
    "throw-as-last-statement": (
        'print("a")\nthrow Error("stop")\n',
        "SPR-RUNTIME-ERROR", "Uncaught Error: stop", "sprig-error", 2),
    "throw-in-endless-loop": (
        'var n = 0\nwhile true:\n    n += 1\n    if n > 3:\n        throw Error("done " + n)\n',
        "SPR-RUNTIME-ERROR", "Uncaught Error: done 4", "sprig-error", 5),
    "every-branch-throws": (
        'let flag = true\nif flag:\n    throw Error("yes")\nelse:\n    throw Error("no")\n',
        "SPR-RUNTIME-ERROR", "Uncaught Error: yes", "sprig-error", 3),
}

with tempfile.TemporaryDirectory(prefix="sprig-runtime-diag-") as work:
    directory = Path(work)
    for name, (source, code, message, origin, line) in CASES.items():
        path = directory / f"{name}.spr"
        path.write_text(source, encoding="utf-8")

        text = call("run", path)
        combined = text.stdout + text.stderr
        if code == "SPR-PROGRAM-EXIT":
            ok = text.returncode == 3 and code not in combined and "error(s)" not in combined \
                    and "status 3" not in combined
        else:
            ok = text.returncode != 0 and code in combined and message in combined
            ok = ok and "\tat " not in combined
            ok = ok and "sprig-runtime-failure" not in combined
            ok = ok and "sprig-runtime-frame" not in combined
        verify(f"text {name}", ok, f"exit={text.returncode} {combined!r}")

        envelope = call("run", path, "--json")
        try:
            diagnostic = json.loads(envelope.stdout)["diagnostics"][0]
        except (ValueError, KeyError, IndexError) as error:
            verify(f"json {name}", False, f"{error}: {envelope.stdout!r} {envelope.stderr!r}")
            continue
        details = f"exit={envelope.returncode} {diagnostic}"
        ok = envelope.returncode == text.returncode != 0 and diagnostic["code"] == code \
            and diagnostic["message"] == message
        if origin is not None:
            ok = ok and diagnostic.get("range") is not None
            ok = ok and diagnostic.get("data", {}).get("origin") == origin
            ok = ok and diagnostic["range"]["start"]["line"] == line - 1
        if name == "program-exit":
            ok = ok and diagnostic.get("data", {}).get("programExitCode") == 3
        verify(f"json {name}", ok, details)

        if code != "SPR-PROGRAM-EXIT":
            assert "Run with --stacktrace" in diagnostic["hint"], diagnostic["hint"]

    # Issue #22 acceptance: local and imported Int/Int32 failures must report the
    # actual .spr file and the failing statement line, with stable codes. The
    # padding keeps failures away from line 1 so the mapping cannot pass by luck.
    def local_source(type_name):
        literal = "9223372036854775807" if type_name == "Int" else "2147483647"
        lines = [f"# local {type_name} overflow on a later line", "",
                 f"let big: {type_name} = {literal}",
                 f"let one: {type_name} = 1",
                 "print(big + one)"]
        return "\n".join(lines) + "\n", len(lines) - 1

    def module_source(type_name):
        literal = "9223372036854775807" if type_name == "Int" else "2147483647"
        lines = [f"# imported {type_name} failure far from the module first line",
                 "", "", "", "", "",
                 f"func overflow() -> {type_name}:",
                 f"    let big: {type_name} = {literal}",
                 f"    let one: {type_name} = 1",
                 "    return big + one"]
        return "\n".join(lines) + "\n", len(lines) - 1

    for type_name in ("Int", "Int32"):
        message = f"Numeric error: {type_name} addition overflow"

        local = directory / f"local-{type_name.lower()}.spr"
        local_source_text, local_line = local_source(type_name)
        local.write_text(local_source_text, encoding="utf-8")
        result = call("run", local, "--json")
        try:
            diagnostic = json.loads(result.stdout)["diagnostics"][0]
        except (ValueError, KeyError, IndexError):
            diagnostic = None
        verify(f"numeric span local {type_name}",
               result.returncode == 1 and diagnostic is not None
               and local_line >= 4
               and diagnostic["code"] == "SPR-RUNTIME-EXCEPTION"
               and diagnostic["message"] == message
               and diagnostic.get("data", {}).get("origin") == "checked-arithmetic"
               and diagnostic.get("uri", "").endswith("/" + local.name)
               and diagnostic.get("range") is not None
               and diagnostic["range"]["start"]["line"] == local_line,
               f"exit={result.returncode} line={local_line} {diagnostic}")

        module = directory / f"numeric-{type_name.lower()}.spr"
        module_source_text, module_line = module_source(type_name)
        module.write_text(module_source_text, encoding="utf-8")
        caller = directory / f"imported-{type_name.lower()}.spr"
        caller.write_text(f'import "./{module.name}" as numeric\nprint("before")\n'
                          "print(numeric.overflow())\n", encoding="utf-8")
        result = call("run", caller, "--json")
        try:
            diagnostic = json.loads(result.stdout)["diagnostics"][0]
        except (ValueError, KeyError, IndexError):
            diagnostic = None
        verify(f"numeric span imported {type_name}",
               result.returncode == 1 and diagnostic is not None
               and module_line >= 4
               and diagnostic["code"] == "SPR-RUNTIME-EXCEPTION"
               and diagnostic["message"] == message
               and diagnostic.get("data", {}).get("origin") == "checked-arithmetic"
               and diagnostic.get("uri", "").endswith("/" + module.name)
               and not diagnostic.get("uri", "").endswith("/" + caller.name)
               and diagnostic.get("range") is not None
               and diagnostic["range"]["start"]["line"] == module_line,
               f"exit={result.returncode} line={module_line} {diagnostic}")

    # A failure inside an @std function is reported at the program's own line
    # that called it, not inside the bundled module: the innermost frame in the
    # program's own modules wins. A lambda the std function calls keeps its own
    # line, and so does an imported module of the program, as dependency code
    # does. --stacktrace and JSON point at the same line; the stack stays whole.
    padding = ["# padding keeps the failing line away from line 1", "", ""]
    helper = directory / "std-helper.spr"
    helper.write_text("\n".join(['import "@std/lists.spr" as lists', "", "",
                                 "func add_all(values: List[Int]) -> Int:",
                                 "    let copied = values",
                                 "    return lists.sum(copied)"]) + "\n", encoding="utf-8")
    std_cases = {
        "std-counter": (['import "@std/concurrent.spr" as concurrent', *padding,
                         "let counter = concurrent.counter(9223372036854775806)",
                         "print(counter.add(1))", "print(counter.add(1))"], None, 7),
        "std-sum": (['import "@std/lists.spr" as lists', *padding,
                     "let big: Int = 9223372036854775807", "print(lists.sum([big, 1]))"], None, 6),
        "std-lambda": (['import "@std/lists.spr" as lists', *padding,
                        "let big: Int = 9223372036854775807",
                        "let add = fn(sum: Int, x: Int) => sum + x",
                        "let total = lists.fold([big, 1], 0, add)", "print(total)"], None, 6),
        "std-imported": ([f'import "./{helper.name}" as helper', *padding,
                          "print(helper.add_all([9223372036854775807, 1]))"], helper, 6),
    }
    for name, (lines, reported_file, line) in std_cases.items():
        program = directory / f"{name}.spr"
        program.write_text("\n".join(lines) + "\n", encoding="utf-8")
        expected = (reported_file or program).name
        text = call("run", program)
        combined = text.stdout + text.stderr
        verify(f"std frame text {name}", text.returncode == 1
               and f"{expected}:{line}:" in combined and "Numeric error: Int addition overflow" in combined
               and "lists.spr" not in combined and "concurrent.spr" not in combined
               and "sprig-runtime-frame" not in combined, f"exit={text.returncode} {combined!r}")
        for flags in ((), ("--stacktrace",)):
            envelope = call("run", program, "--json", *flags)
            try:
                diagnostic = json.loads(envelope.stdout)["diagnostics"][0]
            except (ValueError, KeyError, IndexError):
                diagnostic = {}
            verify(f"std frame json {name} {' '.join(flags)}".strip(), envelope.returncode == 1
                   and diagnostic.get("code") == "SPR-RUNTIME-EXCEPTION"
                   and diagnostic.get("uri", "").endswith("/" + expected)
                   and (diagnostic.get("range") or {}).get("start", {}).get("line") == line - 1,
                   f"exit={envelope.returncode} {diagnostic}")
    counter_stack = call("run", directory / "std-counter.spr", "--stacktrace")
    combined = counter_stack.stdout + counter_stack.stderr
    verify("std frame stacktrace whole", counter_stack.returncode == 1
           and "at sprig.runtime.NumericOps.add" in combined and "at sprig.user.$Counter.add" in combined
           and "at sprig.user.$M_std_counter" in combined and "std-counter.spr:7:" in combined,
           f"exit={counter_stack.returncode} {combined!r}")

    # --stacktrace restores the raw JVM frames for debugging without losing the wrapper.
    overflow = directory / "overflow.spr"
    stack = call("run", overflow, "--stacktrace")
    combined = stack.stdout + stack.stderr
    verify("stacktrace frames", stack.returncode == 1 and "at sprig.user." in combined
           and "SPR-RUNTIME-EXCEPTION" in combined and "Numeric error:" in combined,
           f"exit={stack.returncode} {combined!r}")
    verify("stacktrace hides marker", "sprig-runtime-failure" not in combined
           and "sprig-runtime-frame" not in combined, combined)

    # JSON debugging keeps the same diagnostic and carries the captured stack as data.
    stack_json = call("run", overflow, "--json", "--stacktrace")
    try:
        stack_diagnostic = json.loads(stack_json.stdout)["diagnostics"][0]
    except (ValueError, KeyError, IndexError) as error:
        stack_diagnostic = {}
        verify("stacktrace json", False, f"{error}: {stack_json.stdout!r} {stack_json.stderr!r}")
    else:
        stack = stack_diagnostic.get("data", {}).get("jvmStack", "")
        verify("stacktrace json", stack_json.returncode == 1
               and stack_diagnostic.get("code") == "SPR-RUNTIME-EXCEPTION"
               and "at sprig.user." in stack and stack_diagnostic.get("range") is not None,
               f"exit={stack_json.returncode} {stack_diagnostic}")

    # An uncaught Error is classified from Java's "sprig.runtime.SprigError: message"
    # stack header, so SprigError keeps Java's toString(); Sprig's toString() on an
    # Error is lowered to SprigRuntime.str instead.
    error_stack = call("run", directory / "uncaught-error.spr", "--json", "--stacktrace")
    try:
        error_diagnostic = json.loads(error_stack.stdout)["diagnostics"][0]
    except (ValueError, KeyError, IndexError):
        error_diagnostic = {}
    verify("stacktrace uncaught error", error_stack.returncode == 1
           and error_diagnostic.get("code") == "SPR-RUNTIME-ERROR"
           and "Uncaught Error: bad input" in error_diagnostic.get("message", ""),
           f"exit={error_stack.returncode} {error_diagnostic} {error_stack.stderr!r}")

    # The flag is run-only, like --keep.
    foreign = call("check", directory / "string-index.spr", "--stacktrace", "--json")
    try:
        foreign_code = json.loads(foreign.stdout)["diagnostics"][0]["code"]
    except (ValueError, KeyError, IndexError):
        foreign_code = None
    verify("stacktrace run-only", foreign.returncode == 2 and foreign_code == "SPR-CLI-OPTION",
           f"exit={foreign.returncode} {foreign.stdout}{foreign.stderr}")

    # A passing program keeps plain output and never mentions the transport marker.
    clean = directory / "clean.spr"
    clean.write_text('print("ok")\n', encoding="utf-8")
    run = call("run", clean)
    verify("success output", run.returncode == 0 and run.stdout == "ok\n"
           and "sprig-runtime-failure" not in run.stdout + run.stderr,
           f"exit={run.returncode} {run.stdout!r} {run.stderr!r}")

print(f"runtime diagnostics: {passed} checks passed, {len(failed)} failed")
for name in failed:
    print(f"failed: {name}")
raise SystemExit(1 if failed else 0)
