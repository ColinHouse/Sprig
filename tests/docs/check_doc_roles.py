#!/usr/bin/env python3
"""Failure modes for the explicit documentation-snippet manifest."""
from pathlib import Path
import json
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if sys.platform == "win32" else "sprig")
VERIFY = ROOT / "scripts" / "internal" / "verify-doc-snippets.py"

FAILURES = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(f"{name}: {detail}")


def inventory(root, executable=("a.spr",), import_only=("mod.spr",),
              compile_fail=(), files=None):
    """Write a tiny disposable inventory and its manifest."""
    root.mkdir(parents=True, exist_ok=True)
    (root / "a.spr").write_text("print(1)\n", encoding="utf-8")
    (root / "a.out").write_text("1\n", encoding="utf-8")
    (root / "mod.spr").write_text("func answer() -> Int:\n    return 42\n", encoding="utf-8")
    manifest = {"schemaVersion": 1,
                "executable": list(executable),
                "import-only": list(import_only),
                "compile-fail": list(compile_fail)}
    for name, content in (files or {}).items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    (root / "snippets.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")


def run(root, *args):
    result = subprocess.run(
        [sys.executable, str(VERIFY), "--snippets", str(root),
         "--manifest", str(root / "snippets.json"), *args],
        cwd=ROOT, capture_output=True, text=True, timeout=120)
    return result.returncode, result.stdout + result.stderr


def main():
    assert SPRIG.is_file(), "build Sprig before running the documentation checks"
    with tempfile.TemporaryDirectory(prefix="sprig-doc-roles-") as temp:
        base = Path(temp)

        sys.path.insert(0, str(ROOT / "tests/support"))
        from check_batch import dispatch_many
        raw = base / "raw.spr"
        raw.write_text('print("snow \\u{96ea}\\u{0}tail")\n', encoding="utf-8")
        bad = base / "bad.spr"
        bad.write_text('print(missing)\n', encoding="utf-8")
        commands = [["run", raw], ["check", bad], ["check", bad, "--json"], ["run", raw]]
        direct = [subprocess.run([SPRIG, *args], cwd=ROOT, capture_output=True,
                                 text=True, encoding="utf-8", timeout=60) for args in commands]
        for jobs in (1, 2):
            batch = dispatch_many(commands, timeout=60, jobs=jobs)
            compare = lambda p: (p.returncode, p.stdout, p.stderr)
            check(f"batch-keeps-status-and-both-streams-{jobs}",
                  list(map(compare, direct)) == list(map(compare, batch)), batch)

        good = base / "good"
        inventory(good)
        code, output = run(good)
        check("explicit-roles-pass", code == 0 and "2 passed, 0 failed" in output and "pass build " in output, output)

        # The CLI resolves @imports from the working project, even with an absolute input path.
        dep = base / "helper"
        (dep / "src").mkdir(parents=True)
        (dep / "sprig.toml").write_text('[project]\nname="helper"\nsource="src"\nexports=["value.spr"]\n')
        (dep / "src/value.spr").write_text('func value() -> Int:\n    return 7\n')
        project = base / "project docs"
        inventory(project, executable=("a.spr", "example/src/show.spr"),
                  import_only=("mod.spr", "example/src/main.spr"), files={
            "example/sprig.toml": '[project]\nname="demo"\nsource="src"\nentry="src/main.spr"\n'
                                  '[[dependency]]\nname="helper"\npath="../../helper"\n',
            "example/src/main.spr": 'import "@helper/value.spr" as lib\nprint(lib.value())\n',
            "example/src/show.spr": 'import "@helper/value.spr" as lib\nprint(lib.value() + 1)\n',
            "example/src/show.out": "8\n",
        })
        subprocess.run([SPRIG, "resolve", "--offline"], cwd=project / "example", capture_output=True,
                       text=True, check=True, timeout=60)
        code, output = run(project)
        check("project-roles-use-their-own-manifest", code == 0 and "4 passed, 0 failed" in output, output)

        parallel = base / "parallel"
        inventory(parallel, executable=("b.spr", "a.spr"), files={
            "b.spr": "print(2)\n", "b.out": "3\n",
        })
        serial = run(parallel, "--jobs", "1")
        concurrent = run(parallel, "--jobs", "3")
        check("parallel-preserves-order-and-failure",
              concurrent == serial and serial[0] == 1 and "2 passed, 1 failed" in serial[1], concurrent)

        missing = base / "missing-golden"
        inventory(missing)
        (missing / "a.out").unlink()
        code, output = run(missing)
        check("deleted-oracle-fails", code == 1 and "missing oracle" in output, output)

        unclassified = base / "unclassified"
        inventory(unclassified, files={"extra.spr": "print(2)\n"})
        code, output = run(unclassified)
        check("unclassified-snippet-fails", code == 1 and "unclassified snippet: extra.spr" in output, output)

        stale = base / "stale"
        inventory(stale)
        (stale / "mod.spr").unlink()
        code, output = run(stale)
        check("stale-manifest-entry-fails", code == 1 and "stale manifest entry: mod.spr" in output, output)

        stray_oracle = base / "stray-oracle"
        inventory(stray_oracle, files={"mod.out": "42\n"})
        code, output = run(stray_oracle)
        check("import-only-oracle-fails", code == 1 and "import-only snippet has an oracle" in output, output)

        orphan = base / "orphan-oracle"
        inventory(orphan, files={"lonely.out": "1\n"})
        code, output = run(orphan)
        check("orphan-oracle-fails", code == 1 and "oracle without an executable snippet" in output, output)

        duplicate = base / "duplicate"
        inventory(duplicate, executable=("a.spr",), import_only=("a.spr",))
        code, output = run(duplicate)
        check("duplicate-role-fails", code == 2 and "classified twice" in output, output)

        expected_failure = base / "expected-failure"
        inventory(expected_failure, compile_fail=("bad.spr",), files={
            "bad.spr": "let value: Int = \"wrong\"\n",
            "bad.expect.json": '{"diagnostics": ["SPR-TYPE-ASSIGN"]}\n',
        })
        code, output = run(expected_failure)
        check("compile-fail-role-passes-with-matching-diagnostic",
              code == 0 and "3 passed, 0 failed" in output, output)

        unexpected_success = base / "unexpected-success"
        inventory(unexpected_success, compile_fail=("good.spr",), files={
            "good.spr": "print(2)\n",
            "good.expect.json": '{"diagnostics": ["SPR-TYPE-ASSIGN"]}\n',
        })
        code, output = run(unexpected_success)
        check("compile-fail-role-rejects-unexpected-success",
              code == 1 and "expected compilation failure" in output, output)

        wrong_diagnostic = base / "wrong-diagnostic"
        inventory(wrong_diagnostic, compile_fail=("bad.spr",), files={
            "bad.spr": "let value: Int = \"wrong\"\n",
            "bad.expect.json": '{"diagnostics": ["SPR-NAME-UNKNOWN"]}\n',
        })
        code, output = run(wrong_diagnostic)
        check("compile-fail-role-checks-stable-diagnostic-codes",
              code == 1 and "diagnostic codes" in output, output)

    if FAILURES:
        for failure in FAILURES:
            print(f"FAIL {failure}")
        return 1
    print("documentation roles: 11 checks passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
