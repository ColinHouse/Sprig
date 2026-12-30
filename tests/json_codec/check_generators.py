#!/usr/bin/env python3
"""Generate deterministic source, then run it against values and errors on the JVM."""
import json
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")


def run(*args, data="", succeeds=True):
    proc = subprocess.run([str(SPRIG), *args], cwd=home, input=data, capture_output=True,
                          encoding="utf-8", timeout=90)
    assert (proc.returncode == 0) == succeeds, (args, proc.returncode, proc.stdout, proc.stderr)
    return proc


def write(file, text):
    (home / file).write_text(text, encoding="utf-8")


def sample_tests():
    first = {"id": 7, "full-name": "林", "full_name": "one", "class": False, "2nd": 9,
             "detail": {"score": 3, "absent": 0}, "items": [{"label": "a"}, {"label": None}],
             "tags": [], "raw": [1, "s", None], "maybe": None, "onlyNull": None,
             'a"b\n': "ok", "🌿": "leaf", "with": 5, "child": [None, 4]}
    second = {**first, "id": 8, "full-name": None, "detail": {"score": 1.25}, "maybe": "yes"}
    del second["full_name"]
    write("sample.json", json.dumps(first, ensure_ascii=False))
    stdin = json.dumps(second)
    args = ("from-json", "sample.json", "-", "--name", "Repo", "--out", "repo.spr")
    result = json.loads(run(*args, "--json", data=stdin).stdout)
    source = (home / "repo.spr").read_text(encoding="utf-8")
    for part in ["class Repo:", "conform Repo to Data", "class Detail:", "let score: Float",
                 "let full_name: String?", "let class_: Bool", "let tags: List[json.Value]",
                 "let child: List[Int?]", "let maybe: String?", "func decode_repo(", "func encode_repo("]:
        assert part in source, (part, source)
    for field in ["tags", "raw", "onlyNull"]:
        assert field in json.dumps(result["unresolved"]), result
    run("fmt", "--check", "repo.spr")
    run(*args, data=stdin, succeeds=False)
    assert (home / "repo.spr").read_text(encoding="utf-8") == source
    again = run(*args, "--force", data=stdin)
    assert (home / "repo.spr").read_text(encoding="utf-8") == source
    assert "onlyNull" in again.stderr
    write("round.spr", '''import "./repo.spr" as repo
import "@std/json_codec.spr" as codec
import "@std/json.spr" as json
import "@std/files.spr" as files

func test(file: String) -> Unit throws Error:
    let model = repo.decode_repo(codec.root(json.parse(files.read_utf8(file))))
    let value = repo.encode_repo(model)
    assert(repo.decode_repo(codec.root(value)) == model)
    print(json.stringify(value))

test("sample.json")
test("second.json")
''')
    write("second.json", stdin)
    values = [json.loads(line) for line in run("run", "round.spr").stdout.splitlines()]
    assert values == [first, second], values
    for invalid in ['{"x":1,"x":2}', '{"x":01}', '{"x":1.}', '{"x":1e}', '[1,2]',
                    '{"x":"\\ud800"}', '{"x":"a\nb"}', '{"x":' + '[' * 300 + '0' + ']' * 300 + '}']:
        proc = run("from-json", "-", "--out", "repo.spr", "--name", "Entry", "--json", "--force",
                   data=invalid, succeeds=False)
        assert json.loads(proc.stdout)["diagnostics"] and not proc.stderr, proc
        assert (home / "repo.spr").read_text(encoding="utf-8") == source
    run("from-json", "-", "--name", "class", "--out", "bad.spr", data='{}', succeeds=False)
    assert not (home / "bad.spr").exists()


def model_tests():
    write("model.spr", '''class Entry:
    let name: String
    let count: Int?

conform Entry to Data

class Group:
    let users: List[Entry]
    let scores: Map[String, List[Int?]]
    let parent: Group?
    let ratio: Float
    let total: Decimal
    let active: Bool

conform Group to Data
''')
    run("codec", "model.spr", "--out", "wires.spr")
    source = (home / "wires.spr").read_text(encoding="utf-8")
    assert "codec.reject_unknown_fields" in source and "codec.optional_int" in source, source
    run("fmt", "--check", "wires.spr")
    text = json.dumps({"users": [{"name": "Ada", "count": None}], "scores": {"a": [1, None]},
                       "ratio": 0.25, "active": True, "parent": None, "total": 2.5})
    write("group.json", text)
    write("paths.spr", '''import "./wires.spr" as wires
import "@std/json_codec.spr" as codec
import "@std/json.spr" as json
import "@std/files.spr" as files

func test(source: String) -> Unit:
    try:
        let group = wires.decode_group(codec.root(json.parse(source)))
        print(json.stringify(wires.encode_group(group)))
    catch problem: Error:
        print(problem.message)

let raw = files.read_utf8("group.json")
test(raw)
test(raw.replace("null", "false"))
test(raw.replace("name", "bad"))
test(raw.replace("[1,", "[true,"))
print(json.stringify(codec.single("error", codec.text("bad"))))
''')
    lines = run("run", "paths.spr").stdout.splitlines()
    assert json.loads(lines[0]) == json.loads(text), lines
    assert lines[1].startswith("$.users[0].count:"), lines
    assert lines[2].startswith("$.users[0]: unknown field 'bad'"), lines
    assert lines[3].startswith("$.scores.a[0]:"), lines
    assert json.loads(lines[4]) == {"error": "bad"}
    write("bad.spr", "class Node:\n    var field: Int\n")
    proc = run("codec", "bad.spr", "--out", "wires.spr", "--force", succeeds=False)
    assert "Node" in proc.stderr and (home / "wires.spr").read_text(encoding="utf-8") == source
    run("codec", "model.spr", "--out", "model.spr", "--force", succeeds=False)
    assert "class Group" in (home / "model.spr").read_text(encoding="utf-8")


with tempfile.TemporaryDirectory(prefix="sprig-codec-") as folder:
    home = Path(folder)
    for command in ("codec", "from-json"):
        help_page = json.loads(run("help", command, "--json").stdout)
        assert help_page["topic"] == command
        assert "--out" in " ".join(help_page["syntax"])
        assert "--force" in " ".join(help_page["rules"])
    sample_tests()
    model_tests()
    print("codec and from-json: deterministic source, safe output, inference, JVM round trips and paths passed")
