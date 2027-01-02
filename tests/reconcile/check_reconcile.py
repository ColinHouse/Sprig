"""Exercise the public package from a clean project and read its CSV with Python."""
from base64 import urlsafe_b64encode
import csv
from io import StringIO
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests" / "ui"))
from check_ui import action_for, fetch, page
from http_support import SPRIG, command, server


def report(base, cookie, html):
    link = re.search(r'href="(/download/[^"]+)"', html)[1]
    status, headers, body = fetch(base, link, cookie)
    assert status == 200 and headers.get_content_type() == "text/csv"
    assert headers["Content-Disposition"] == 'attachment; filename="rowcheck.csv"'
    return list(csv.DictReader(StringIO(body, newline="")))


def check_rules(project, rules):
    assert json.loads(rules) == {
        "version": 1, "key": "SKU", "other_key": "SKU", "preview": "Units",
        "fields": [{"name": "Units", "other": "Count", "rule": "Decimal"},
                   {"name": "Label", "other": "Name", "rule": "Exact"}]}
    inputs = {"saved rules.json": rules, "left.csv": "Label,Units,SKU\nTea,1.00,001\n",
              "right.csv": "Name,SKU,Count\nTea,001,1\n"}
    for name, value in inputs.items():
        (project / name).write_text(value, encoding="utf-8")

    def batch(status):
        result = subprocess.run(
            [str(SPRIG), "run", "--offline", "--", "--check", *inputs], cwd=project,
            text=True, capture_output=True, encoding="utf-8", timeout=90)
        assert result.returncode == status, (result.returncode, result.stdout, result.stderr)
        if status == 2:
            assert not result.stdout and "Count" in result.stderr, (result.stdout, result.stderr)
        else:
            return json.loads(result.stdout)

    assert batch(0) == {"keys": 1, "issues": 0}
    (project / "saved rules.json").write_text(rules, encoding="utf-8-sig")
    (project / "right.csv").write_text("Name,SKU,Count\nTea,1,1\n", encoding="utf-8")
    assert batch(1) == {"keys": 2, "issues": 2}
    (project / "right.csv").write_text("Name,SKU,n\nTea,1,1\n", encoding="utf-8")
    batch(2)


def exercise(project):
    with server(project) as base:
        cookie, html, _ = page(base)
        other, original, _ = page(base)
        assert "Order reconciliation" in html and "0 of 6 reviewed" in html
        assert "1–8 of 12" in html and "ORD-1048" in html
        assert len(report(base, cookie, html)) == 22

        def tap(label, **fields):
            nonlocal html
            status, headers, body = fetch(base, action_for(html, label), cookie, fields)
            assert status == 303 and headers["Location"] == "/", (status, body[:400])
            html = page(base, cookie)[1]

        tap("Next")
        assert "9–12 of 12" in html and "ORD-1059" in html
        tap("Previous")
        tap("Mark reviewed", note="check <b>1</b>")
        assert "1 of 6 reviewed" in html and "check &lt;b&gt;1&lt;/b&gt;" in html
        marked = report(base, cookie, html)
        assert [r["Review note"] for r in marked[:2]] == ["check <b>1</b>"] * 2
        assert all(not r["Review note"] for r in report(base, other, original))
        export = re.search(r'href="(/download/[^"]+)"', html)[1]
        saved = fetch(base, export, cookie)[2]
        status = fetch(base, action_for(original, "Restore notes"), other, {"report": saved})[0]
        assert status == 303
        assert report(base, other, page(base, other)[1]) == marked
        tap("Choose columns", a="key,v\nbad", b="key,v\n1,ok")
        assert "record 2" in html and report(base, cookie, html) == marked

        # Identical text keys only. Both rows for 001 must survive. In the
        # second file the key is not in the same position as in the first.
        tap("Choose columns", a='SKU,Units,Label\n001,1,Tea\n001,2,Tea\n1,4,Milk\n2,5,"茶, green"\n',
            b='Count,SKU,Name\n2,001,Tea\n4.0,1,Milk\n6,2,"茶, green"\n7,3,Jam\n',
            **{"a.file": "stock.csv", "b.file": "count.csv"})
        assert html.count('<option value="Exact" selected>Exact</option>') == 2
        tap("Apply settings", key_a="SKU", key_b="SKU", other1="Count", rule1="Decimal",
            other2="Name", rule2="Exact", preview="Units")
        assert "0 of 3 reviewed" in html and "Sample data" not in html
        tap("2")
        tap("Mark reviewed", note="=SUM(1,2)")
        tap("search", q="green")
        assert "1–1 of 1" in html
        result = report(base, cookie, html)
        assert len(result) == 8
        assert [row["Record"] for row in result if row["Key"] == "001"] == ["2", "3", "2"]
        assert {row["Key"]: row["Result"] for row in result} == {
            "001": "Duplicate", "1": "Matched", "2": "Changed", "3": "Only B"}
        changed = [row for row in result if row["Key"] == "2"]
        assert [row["Value / Units"] for row in changed] == ["5", "6"]
        assert all(row["Value / Label"] == "茶, green" and row["Differences"] == "Units"
                   and row["Review note"] == "'=SUM(1,2)" for row in changed)

        link = re.search(r'href="(/download/[^"]+)"[^>]*>Save rules</a>', html)
        assert link, "missing reusable rules"
        code, headers, rules = fetch(base, link[1], cookie)
        assert code == 200 and headers.get_content_type() == "application/json"
        assert headers["Content-Disposition"] == 'attachment; filename="rowcheck-rules.json"'
        assert headers["Cache-Control"] == "no-store"
        assert fetch(base, link[1], other)[0] in (403, 409)
        assert "Saved rules (optional)" in html

        # The picker sends all UTF-8 bytes. Only the CSV parser may consume
        # a file marker. A second one belongs to the first column name.
        marked = "\ufeff\ufeffSKU,Units,Label\n001,1,Tea\n".encode()
        tap("Choose columns", a=urlsafe_b64encode(marked).decode(), b="Count,SKU,Name\n1,001,Tea\n",
            rules=rules, **{"a.file": "marked.csv", "a.encoding": "base64url"})
        assert "marked.csv has no column" in html and report(base, cookie, html) == result

        # A normal HTML form rewrites every newline to CRLF. The file picker
        # uses a UTF-8 transport to preserve the contents of quoted cells.
        parts = {}
        for key, sep in (("a", "\n"), ("b", "\r\n")):
            raw = f'id,text\nk,"line one{sep}line two"\n'.encode()
            parts.update({key: urlsafe_b64encode(raw).decode(), key + ".file": key + ".csv",
                          key + ".encoding": "base64url"})
        action = action_for(html, "Choose columns")
        for invalid in ("%??", urlsafe_b64encode(bytes([255])).decode()):
            assert fetch(base, action, cookie, {**parts, "a": invalid})[0] == 400
        assert fetch(base, action, cookie, {k: v for k, v in parts.items() if k != "a"})[0] == 400
        tap("Choose columns", **parts)
        tap("Apply settings", key_a="id", key_b="id", other1="text", rule1="Exact")
        output = report(base, cookie, html)
        assert [r["Value / text"] for r in output] == ["line one\nline two", "line one\r\nline two"]
        assert output[0]["Result"] == "Changed"
        assert fetch(base, link[1], cookie)[0] == 409
    check_rules(project, rules)


def verify_group_status(package):
    args = ("prove", "src/compare.spr", "--filter", "group_status", "--json", "--offline")
    row, = json.loads(command(package, *args))["proofs"]
    assert row["status"] == "proved", row
    # Change the real decision in the isolated package. A duplicate on A
    # still takes priority when B has no row for the key.
    path = package / "src" / "compare.spr"
    original = path.read_text(encoding="utf-8")
    guard = "    if a > 1 or b > 1:"
    assert original.count(guard) == 1
    try:
        path.write_text(original.replace(guard, "    if b == 0:\n        return Status.OnlyA\n" + guard),
                        encoding="utf-8")
        test = "tests/duplicate.spr"
        result = subprocess.run([str(SPRIG), *args, "--save", test], cwd=package, text=True,
                                capture_output=True, timeout=60)
        assert result.returncode == 1, result
        row, = json.loads(result.stdout)["proofs"]
        assert row["status"] == "counterexample" and int(row["inputs"]["a"]) >= 2 and row["inputs"]["b"] == "0", row
        replay = subprocess.run([str(SPRIG), "test", test, "--json", "--offline"], cwd=package, text=True,
                                capture_output=True, timeout=90)
        assert replay.returncode == 1 and "SPR-RUNTIME-CONTRACT" in replay.stdout, replay
    finally:
        path.write_text(original, encoding="utf-8")
    command(package, "test", test, "--offline")


def main():
    with tempfile.TemporaryDirectory(prefix="sprig review ") as temp:
        work = Path(temp)
        for path in ("libraries/sprig-reconcile", "libraries/sprig-ui", "libraries/sprig-web",
                     "libraries/sprig-csv", "examples/rowcheck"):
            shutil.copytree(ROOT / path, work / path, ignore=shutil.ignore_patterns("sprig.lock", "sprig-build"))
        package = work / "libraries/sprig-reconcile"
        project = work / "examples/rowcheck"
        command(package, "resolve")
        result = json.loads(command(package, "test", "--offline", "--json"))
        assert result["summary"] == {"passed": 2, "failed": 0, "total": 2}, result
        verify_group_status(package)
        command(project, "resolve", "--offline")
        audit = command(project, "run", "src/inventory.spr", "--offline")
        assert audit.splitlines() == ["B2 — Changed", "C3 — Only B"], audit
        exercise(project)
    print("Reconciliation passed: typed comparisons, inventory, review, real HTTP import and CSV round trip")


if __name__ == "__main__":
    main()
