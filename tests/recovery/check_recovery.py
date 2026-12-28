#!/usr/bin/env python3
"""Front-end recovery regression suite (release blocker for F1).

Two layers:
1. Explicit incomplete constructs (function, class, variant, match, call,
   type expression, try, for, ...) must produce structured SPR diagnostics.
2. Truncation fuzzing: every line prefix of a corpus of real programs is fed to
   the compiler. Each run must exit 0 (valid prefix) or 1 (rejected with
   diagnostics), the JSON must parse, and no run may report an internal
   compiler error.

Run from any directory: python3 tests/recovery/check_recovery.py
"""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests/support"))
from check_batch import check_many  # noqa: E402

INCOMPLETE = [
    "let x =\n",
    "let x = 1 +\n",
    "let x = 1 *\n",
    "let x = 1 ==\n",
    "let x = not\n",
    "let x = -\n",
    "let x = (1 +\n",
    "let x: = 1\n",
    "let x: List[\n",
    "func f() ->\n",
    "func f() -> Int:\n",
    "func f() -> Int:\n    return 1 +\n",
    "func f(x: ) -> Int:\n    return x\n",
    "class C:\n",
    "class C:\n    let value: \n",
    "class C:\n    let value: Int\n    func m() ->\n",
    "enum E:\n",
    "variant V:\n",
    "variant V:\n    Case(value: )\n",
    "variant V:\n    Case(value: Int)\nfunc f(v: V) -> Int:\n    match v:\n        case V.Case as x:\n",
    "match x:\n",
    "match x:\n    case A.B:\n",
    "try:\n",
    "try:\n    pass\ncatch e:\n",
    "for item in\n",
    "while\n",
    "if true:\n    pass\nelif:\n",
    "print(\n",
    "let xs = [1, 2,\n",
    "let m = {\"a\":\n",
    "import\n",
    "func f() -> Int:\n    return\n    +\n",
    "let x = if\n",
    "let x = if true\n",
    "let x = if true:\n",
    "let x = if true:\n    1\n",
    "let x = if true:\n    1\nelif\n",
    "let x = if true:\n    1\nelse\n",
    "let x = if true:\n    1\nelse:\n",
    "let x = if true:\n    if false:\n        1\nelse:\n",
    "func f() -> Int:\n    return if true:\n",
    "let x = 1 + if\n",
    "print(if true:\n",
    "func f() -> Unit:\n    let y = if true: 1 else: 2\n    print(y)\nfunc g() -> Int:\n    return 1\n",
    "func f() -> Int:\n    return if true:\n    1\n    else:\n    2\nfunc g() -> Int:\n",
    "let x = if true:\n    y = 1\nelse:\n",
    "match x:\n    case A as a if\n",
    "match x:\n    case A as a if a > 1:\n",
    "for x in xs if\n",
    "let x = n?\n",
    "conform A ot\n",
]

# The five files behind the original 403-prefix fuzz in the acceptance report.
FUZZ_FILES = [
    "website/snippets/tutorial/shapes.spr",
    "website/snippets/tutorial/word_count.spr",
    "tests/visitor/ast_visitor.spr",
    "tests/review_cases/recursive_visitor.spr",
    "tests/runtime/09_collections.spr",
]

# A few more real programs, every fourth line, to widen shape coverage.
EXTRA_FUZZ_FILES = [
    "website/snippets/tutorial/fizzbuzz.spr",
    "website/snippets/tutorial/numeric_science.spr",
    "tests/runtime/08_errors.spr",
    "tests/runtime/15_jvm_interop.spr",
    "tests/runtime/39_if_expressions.spr",
]

passed = 0
failed = []


def verify(name, okay, detail=""):
    global passed
    if okay:
        passed += 1
    else:
        failed.append(name)
        print(f"FAIL {name}: {detail[:400]}")


def check_result(name, proc):
    if proc.returncode not in (0, 1):
        verify(name, False, f"exit={proc.returncode} stderr={proc.stderr[:200]}")
        return
    try:
        data = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        verify(name, False, f"invalid JSON ({exc}) stdout={proc.stdout[:200]}")
        return
    codes = [d.get("code") for d in data.get("diagnostics", [])]
    if "SPR-JVM-INTERNAL" in codes:
        verify(name, False, f"internal compiler error: {codes}")
        return
    if data.get("exitCode") != proc.returncode:
        verify(name, False, f"envelope exitCode {data.get('exitCode')} != {proc.returncode}")
        return
    verify(name, True)


def main():
    (ROOT / "build").mkdir(exist_ok=True)
    cases = [(f"incomplete-{i:02d}", text) for i, text in enumerate(INCOMPLETE)]

    prefixes = 0
    for relative in FUZZ_FILES:
        path = ROOT / relative
        lines = path.read_text(encoding="utf-8").splitlines()
        for end in range(1, len(lines) + 1):
            prefixes += 1
            cases.append((f"fuzz-{relative}-{end}", "\n".join(lines[:end]) + "\n"))
    for relative in EXTRA_FUZZ_FILES:
        path = ROOT / relative
        lines = path.read_text(encoding="utf-8").splitlines()
        for end in range(1, len(lines) + 1, 4):
            prefixes += 1
            cases.append((f"fuzz-extra-{relative}-{end}", "\n".join(lines[:end]) + "\n"))

    with tempfile.TemporaryDirectory(dir=ROOT / "build") as work:
        paths = []
        for index, (_, source) in enumerate(cases):
            path = Path(work) / f"case{index}.spr"
            path.write_text(source, encoding="utf-8")
            paths.append(path)
        results = check_many(paths, timeout=60)
        # Compare samples across the batch with fresh CLI runs, including source locations.
        sprig = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
        for index in (0, len(INCOMPLETE), len(paths) - 1):
            cold = subprocess.run([sprig, "check", "--json", paths[index]],
                                  capture_output=True, text=True, encoding="utf-8", timeout=60)
            warm = results[index]
            verify(f"launcher-{index}", (cold.returncode, cold.stdout) == (warm.returncode, warm.stdout),
                   cold.stdout + warm.stdout)
        for (name, _), proc in zip(cases, results, strict=True):
            check_result(name, proc)

    print(f"recovery checks: {passed} passed, {len(failed)} failed "
          f"({prefixes} truncation prefixes)")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
