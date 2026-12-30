#!/usr/bin/env python3
"""The same declaring module boundary for names, calls, writes, types and API queries."""
import json
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
LIBRARY = '''priv var counter = 0
priv let initial = 2

priv class Secret:
    let text: String

priv enum State:
    Ready

priv variant Choice:
    Empty

priv generic T:
    func internal(value: T) -> T:
        return value

priv func next() -> Int:
    counter += initial
    return internal(counter)

class Account:
    let name: String
    priv let token: String
    priv var used: Int = 0

    priv func touch() -> Int:
        used += 1
        return used

    func visits() -> Int:
        return used

class Empty:
    priv let token: String = "secret"

func make() -> Account:
    return Account(name="sample", token=Secret(text="secret").text)

func opaque() -> Empty:
    return Empty()

func visit(a: Account) -> Int:
    return a.touch() + next()
'''


def run(*args):
    return subprocess.run([str(SPRIG), *args], cwd=home, encoding="utf-8", capture_output=True, timeout=40)


def write(file, text):
    (home / file).write_text(text, encoding="utf-8", newline="")


def rejects(body, code="SPR-NAME-PRIVATE", header='import "./accounts.spr" as accounts\n'):
    write("main.spr", header + body + "\n")
    answer = run("check", "main.spr", "--json")
    diagnostics = json.loads(answer.stdout)["diagnostics"]
    assert answer.returncode == 1 and any(d["code"] == code and (code != "SPR-NAME-PRIVATE"
                                           or "accounts" in d["message"] or "main.spr" in d["message"]) for d in diagnostics), (body, answer)


with tempfile.TemporaryDirectory(prefix="sprig-visibility-") as folder:
    home = Path(folder)
    write("accounts.spr", LIBRARY)
    write("facade.spr", 'import "./accounts.spr" as lib\nexport lib.Account\nexport lib.make\n')
    write("main.spr", '''import "./accounts.spr" as accounts
import "./facade.spr" as api
let a = api.make()
print(a)
print(accounts.opaque())
print(accounts.visit(a))
print(a.visits())
''')
    result = run("run", "main.spr")
    assert result.returncode == 0 and result.stdout == "Account(name=sample)\nEmpty\n3\n1\n", result
    for module in ("accounts.spr", "facade.spr"):
        proc = run("api", module, "--json")
        assert proc.returncode == 0, proc
        api = json.loads(proc.stdout)
        names = {item["name"] for item in api["declarations"]}
        assert {"Account", "make"} <= names and names.isdisjoint({"Secret", "internal", "State", "Choice", "next"})
        assert not api.get("variables")
        account = next(item for item in api["declarations"] if item["name"] == "Account")
        assert [f["name"] for f in account["fields"]] == ["name"] and account["privateConstructor"]
        assert [f["name"] for f in account["methods"]] == ["visits"]
    for source in ("print(accounts.initial)", "accounts.counter = 0", "print(accounts.next())",
                   "print(accounts.internal[Int](3))", "let f: fn() -> Int = accounts.next",
                   'print(accounts.Secret(text="x"))', "let secret: accounts.Secret? = null",
                   "let state: accounts.State? = null", "print(accounts.Choice.Empty)",
                   "print(accounts.make().token)", "let a = accounts.make()\na.used = 0",
                   "print(accounts.make().touch())", "let f: fn() -> Int = accounts.make().touch",
                   "print(accounts.Empty())"):
        rejects(source)
    for name in ("initial", "counter", "next", "internal", "Secret", "State", "Choice"):
        rejects("export accounts." + name, "SPR-MODULE-EXPORT")
    rejects('print(accounts.Account(name="a", token="b"))', header='import "./facade.spr" as accounts\n')
    rejects("class X:\n    priv let value: Int\nconform X to Data", "SPR-CONFORM-DATA")
    rejects("class X:\n    priv func run() -> Unit:\n        pass\nconform X to Runnable",
            "SPR-NAME-PRIVATE", header="import java.lang.Runnable as Runnable\n")
    rejects("func f() -> Unit:\n    priv let local = 0", "SPR-SYNTAX-ERROR")
    for name, action in (("test", "api.passed_cases = 7"), ("sets", "print(api.of([1]).members)"),
                         ("concurrent", "print(api.lock().inner)"), ("random", "print(api.fresh().source)")):
        write("main.spr", f'import "@std/{name}.spr" as api\n{action}\n')
        proc = run("check", "main.spr", "--json")
        assert any(d["code"] == "SPR-NAME-PRIVATE" for d in json.loads(proc.stdout)["diagnostics"]), proc
    write("main.spr", "let priv = 3\n")
    renamed = run("check", "main.spr")
    assert renamed.returncode == 1 and "reserved" in renamed.stderr and "rename" in renamed.stderr, renamed
    check = run("fmt", "--check", "accounts.spr")
    assert check.returncode == 0, check
    print("privacy: module, constructor, defaults, reexports, API and output passed")
