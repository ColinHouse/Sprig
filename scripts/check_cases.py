#!/usr/bin/env python3
"""Semantic expectation runner: asserts the expected diagnostic code is
reported (and that --json output is valid schema-shaped JSON)."""
import json
import os
import sys
import tempfile
from pathlib import Path

SCHEMA_KEYS = {"code", "phase", "uri", "range", "message", "related", "suggestedEdits"}


def check_reference_positions(check_many):
    """A discarded inference pass must never swallow the receiver's diagnostic."""
    prefix = """generic T:
    class Box:
        let x: T
        func get() -> T:
            return x

generic T:
    func identity(x: T) -> T:
        return x

"""
    positions = {
        "module": "let read = EXPR",
        "function": "func f() -> Unit:\n    let read = EXPR",
        "field": "class Holder:\n    let read: fn() -> Int = EXPR",
        "method": "class Holder:\n    func f() -> Unit:\n        let read = EXPR",
        "lambda": "let read = fn() => EXPR",
        "inference": "let read = identity(EXPR)",
        "branch": "let read = if true:\n    EXPR\nelse:\n    fn() => 1",
    }
    failed = 0
    with tempfile.TemporaryDirectory(prefix="sprig-positions-") as folder:
        paths = []
        for name, template in positions.items():
            path = Path(folder) / (name + ".spr")
            path.write_text(prefix + template.replace("EXPR", 'Box[Int](x="bad").get') + "\n",
                            encoding="utf-8")
            paths.append(path)
        for name, result in zip(positions, check_many(paths, timeout=30), strict=True):
            data = json.loads(result.stdout)
            codes = [d["code"] for d in data["diagnostics"]]
            if result.returncode != 1 or codes != ["SPR-TYPE-MISMATCH"]:
                print(f"FAIL method reference in {name}: {result.returncode} {codes}")
                failed += 1
    print(f"method reference positions: {len(positions) - failed} passed, {failed} failed")
    return failed


def main():
    root = sys.argv[1]
    cases_path = os.path.join(root, "tests", "semantics", "cases.json")
    with open(cases_path, encoding="utf-8") as handle:
        cases = json.load(handle)
    sys.path.insert(0, os.path.join(root, "tests", "support"))
    from check_batch import check_many
    paths = [os.path.join(root, "tests", "semantics", case["file"]) for case in cases]
    passed = failed = 0
    for case, proc in zip(cases, check_many(paths, timeout=60), strict=True):
        try:
            data = json.loads(proc.stdout)
        except json.JSONDecodeError:
            print(f"FAIL {case['file']}: --json output is not valid JSON")
            failed += 1
            continue
        diagnostics = data.get("diagnostics", [])
        if proc.returncode != 1 or data.get("exitCode") != proc.returncode:
            print(f"FAIL {case['file']}: expected check failure, got {proc.returncode}")
            failed += 1
            continue
        codes = {d.get("code") for d in diagnostics}
        schema_ok = True
        for diagnostic in diagnostics:
            if not SCHEMA_KEYS.issubset(diagnostic.keys()):
                schema_ok = False
                print(f"FAIL {case['file']}: diagnostic missing keys: "
                      f"{SCHEMA_KEYS - set(diagnostic.keys())}")
                break
            rng = diagnostic.get("range")
            if rng is not None:
                start = rng.get("start", {})
                if "line" not in start or "character" not in start:
                    schema_ok = False
                    print(f"FAIL {case['file']}: range is not zero-based start/end")
                    break
        if case["expected_diagnostic"] in codes and schema_ok:
            passed += 1
            print(f"pass {case['file']}: {case['expected_diagnostic']}")
        elif schema_ok:
            failed += 1
            print(f"FAIL {case['file']}: expected {case['expected_diagnostic']}, "
                  f"got {sorted(codes)}")
        else:
            failed += 1
    print(f"semantic cases: {passed} passed, {failed} failed")
    failed += check_reference_positions(check_many)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
