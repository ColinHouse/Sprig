#!/usr/bin/env python3
"""Real-process checks for `sprig lsp`: JSON-RPC over stdio against bin/sprig."""

import json
import os
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
COUNT = 0
TIMEOUT = 120

SHAPES = '''# A shape with a size.
variant Shape:
    Circle(radius: Float)
    Square(side: Float)

enum Color:
    Red
    Green

class Point:
    let x: Int
    var y: Int

    func moved(dx: Int) -> Point:
        return Point(x=x + dx, y=y)

# Area of a shape.
func area(shape: Shape) -> Float:
    return match shape:
        case Shape.Circle as circle:
            3.0 * circle.radius * circle.radius
        case Shape.Square as square:
            square.side * square.side
'''

MAIN = '''import "./shapes.spr" as shapes

func total(items: List[shapes.Shape]) -> Float:
    var sum = 0.0
    for item in items:
        sum += shapes.area(item)
    return sum

let p = shapes.Point(x=1, y=2)
let moved = p.moved(3)
let word = "abc"
let maybe: String? = "x"
if maybe != null:
    print(maybe.length())
print("😀😀" + word.toUpperCase())
print(moved.x)
print(total([shapes.Shape.Circle(radius=1.0)]))
try:
    throw Error("bad")
catch problem: Error:
    print(problem.toString() + problem.message)
'''

BAD = '''func broken() -> Int:
    return "text"
'''

USES_BAD = '''import "./bad.spr" as bad

print(bad.broken())
'''

# The compiler's mechanical rewrites, as in tests/agent_tooling/check_newcomer_hints.py:
# (name, source, code, whether the program checks cleanly once the fix is applied).
QUICK_FIXES = [
    ("unused-import", 'import "@std/text.spr" as text\r\nprint(1)\r\n', "SPR-NAME-UNUSED-IMPORT", True),
    ("match-all", 'enum Side:\n    Left\n    Right\nlet s = Side.Left\nmatch s:\n    case Side.Left:\n        pass\n',
     "SPR-MATCH-NONEXHAUSTIVE", True),
    ("std-import", 'let text = files.read_utf8("x.txt")\nprint(text.length())\n', "SPR-NAME-UNRESOLVED", False),
    ("throws-on-header", 'import "@std/process.spr" as process\nfunc count() -> Int:\n'
     '    return process.read_lines().size()\nprint(count())\n', "SPR-FLOW-THROWS", True),
    ("throws-added-to-list", 'import java.io.IOException as IOException\nfunc fail() -> Unit throws IOException:\n'
     '    throw IOException("x")\nfunc parse(text: String) -> Int throws Error:\n    throw Error(text)\n'
     'func wrap(text: String) -> Int throws IOException:\n    fail()\n    return parse(text)\nprint(wrap("1"))\n',
     "SPR-FLOW-THROWS", True),
    ("named-constructor", "class P:\n    let x: Int\n    let y: Int\nlet p = P(1, 2 + 3)\nprint(p.y)\n",
     "SPR-CALL-NAMED-REQUIRED", True),
    # After an emoji, compiler columns (code points) and LSP characters (UTF-16 units) differ.
    ("named-constructor-after-emoji", 'class P:\n    let x: Int\n    let y: Int\n'
     'let total = "😀😀".length() + P(1, 2).x\nprint(total)\n', "SPR-CALL-NAMED-REQUIRED", True),
    ("elif", "let x = 3\nif x > 5:\n    print(1)\nelse if x > 1:\n    print(2)\n", "SPR-SYNTAX-ERROR", True),
    # An Int has no toFloat(); the fix writes the one spelling, with the same behaviour.
    ("exact-int-to-float", "let n = 3\nprint(n.toFloat() / 2.0)\n", "SPR-NAME-UNRESOLVED", True),
]

# What the test client declares: prepared rename and CodeAction literals, as VS Code's client does.
CLIENT_CAPABILITIES = {"textDocument": {
    "rename": {"prepareSupport": True},
    "codeAction": {"codeActionLiteralSupport": {"codeActionKind": {"valueSet": ["quickfix"]}},
                   "isPreferredSupport": True}}}

IF_EXPRESSIONS = '''func describe(value: Int?, limit: Int) -> String:
    let doubled = limit * 2
    return if value == null:
        "none"
    elif value != null and value > doubled:
        "big " + (value - doubled)
    else:
        "small " + doubled

let total = 3
let label = if total > 2:
    describe(total, total)
else:
    "few"
print(label)
'''


def check(name, ok, detail=""):
    global COUNT
    if not ok:
        raise AssertionError(name + (": " + str(detail) if detail != "" else ""))
    COUNT += 1
    print("pass", name)


def uri(path):
    return Path(path).resolve().as_uri()


class Client:
    """A minimal LSP client: Content-Length framing over the server's stdio."""

    def __init__(self, cwd, env=None):
        self.proc = subprocess.Popen([str(SPRIG), "lsp", "--stdio"], cwd=cwd, stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
        self.incoming = queue.Queue()
        self.notifications = []
        self.stderr = []
        self.next_id = 0
        threading.Thread(target=self._read, daemon=True).start()
        threading.Thread(target=self._drain, daemon=True).start()

    def _drain(self):
        for line in self.proc.stderr:
            self.stderr.append(line.decode("utf-8", "replace"))

    def _read(self):
        while True:
            headers = {}
            while True:
                line = self.proc.stdout.readline()
                if not line:
                    self.incoming.put(None)
                    return
                line = line.decode("ascii").strip()
                if not line:
                    break
                key, value = line.split(":", 1)
                headers[key.strip().lower()] = value.strip()
            body = self.proc.stdout.read(int(headers["content-length"]))
            self.incoming.put(json.loads(body.decode("utf-8")))

    def _next(self, deadline):
        try:
            message = self.incoming.get(timeout=max(0.05, deadline - time.time()))
        except queue.Empty:
            return False
        if message is None:
            raise RuntimeError("server exited: " + "".join(self.stderr))
        self.notifications.append(message)
        return True

    def send(self, message):
        body = json.dumps(message).encode("utf-8")
        self.proc.stdin.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
        self.proc.stdin.flush()

    def notify(self, method, params):
        self.send({"jsonrpc": "2.0", "method": method, "params": params})

    def request(self, method, params):
        self.next_id += 1
        ident = self.next_id
        self.send({"jsonrpc": "2.0", "id": ident, "method": method, "params": params})
        deadline = time.time() + TIMEOUT
        while time.time() < deadline:
            for index, message in enumerate(self.notifications):
                if message.get("id") == ident and "method" not in message:
                    del self.notifications[index]
                    return message
            self._next(deadline)
        raise TimeoutError(method)

    def wait_diagnostics(self, path, predicate=lambda diagnostics: True):
        """The first diagnostics published for path, from now on, that satisfy predicate."""
        target = uri(path)
        deadline = time.time() + TIMEOUT
        seen = 0
        while time.time() < deadline:
            published = [m["params"] for m in self.notifications
                         if m.get("method") == "textDocument/publishDiagnostics"
                         and m["params"]["uri"] == target]
            for params in published[seen:]:
                if predicate(params["diagnostics"]):
                    self.notifications = [m for m in self.notifications
                                          if not (m.get("method") == "textDocument/publishDiagnostics"
                                                  and m["params"]["uri"] == target)]
                    return params["diagnostics"]
            seen = len(published)
            self._next(deadline)
        raise TimeoutError("diagnostics for " + str(path))

    def diagnostics_at(self, path, version):
        """The diagnostics published for one version of a document."""
        target = uri(path)
        deadline = time.time() + TIMEOUT
        while time.time() < deadline:
            for index, message in enumerate(self.notifications):
                params = message.get("params") or {}
                if (message.get("method") == "textDocument/publishDiagnostics" and params["uri"] == target
                        and params.get("version") == version):
                    self.notifications = [m for m in self.notifications[:index]
                                          if not (m.get("method") == "textDocument/publishDiagnostics"
                                                  and m["params"]["uri"] == target)] + self.notifications[index + 1:]
                    return params["diagnostics"]
            self._next(deadline)
        raise TimeoutError(f"diagnostics for {path} at version {version}")

    def open(self, path, text, version=1):
        self.notify("textDocument/didOpen", {"textDocument": {
            "uri": uri(path), "languageId": "sprig", "version": version, "text": text}})

    def change(self, path, text, version):
        self.notify("textDocument/didChange", {"textDocument": {"uri": uri(path), "version": version},
                                               "contentChanges": [{"text": text}]})

    def at(self, method, path, line, character, **extra):
        params = {"textDocument": {"uri": uri(path)}, "position": {"line": line, "character": character}}
        params.update(extra)
        return self.request(method, params)

    def stop(self, shutdown=True):
        if shutdown:
            self.request("shutdown", None)
        self.notify("exit", None)
        try:
            return self.proc.wait(timeout=30)
        finally:
            if self.proc.poll() is None:
                self.proc.kill()


def initialize(client, root, capabilities=CLIENT_CAPABILITIES):
    response = client.request("initialize", {"processId": None, "rootUri": uri(root), "capabilities": capabilities})
    client.notify("initialized", {})
    return response["result"]


def code_actions(client, path, range_, diagnostics, only=None):
    context = {"diagnostics": diagnostics}
    if only is not None:
        context["only"] = only
    response = client.request("textDocument/codeAction",
                              {"textDocument": {"uri": uri(path)}, "range": range_, "context": context})
    if "error" in response:
        raise AssertionError("textDocument/codeAction failed: " + json.dumps(response["error"]))
    return response["result"]


def utf16_range(text, compiler_range):
    """A compiler range, whose columns count code points, in LSP's UTF-16 characters."""
    lines = text.split("\n")

    def convert(point):
        prefix = lines[point["line"]][:point["character"]]
        return {"line": point["line"], "character": len(prefix.encode("utf-16-le")) // 2}
    return {"start": convert(compiler_range["start"]), "end": convert(compiler_range["end"])}


def apply_edits(text, edits):
    """The text after LSP edits (UTF-16 positions), applied last first as an editor does."""
    lines = text.split("\n")

    def index(point):
        content, units, column = lines[point["line"]], 0, 0
        while column < len(content) and units < point["character"]:
            units += len(content[column].encode("utf-16-le")) // 2
            column += 1
        return sum(len(line) + 1 for line in lines[:point["line"]]) + column
    for edit in sorted(edits, key=lambda e: (e["range"]["start"]["line"], e["range"]["start"]["character"]),
                       reverse=True):
        start, end = index(edit["range"]["start"]), index(edit["range"]["end"])
        text = text[:start] + edit["newText"] + text[end:]
    return text


def position(text, line, needle, occurrence=0, offset=0):
    """UTF-16 character of the n-th needle on a line, as LSP clients count it."""
    content = text.splitlines()[line]
    index = -1
    for _ in range(occurrence + 1):
        index = content.index(needle, index + 1)
    return len(content[:index].encode("utf-16-le")) // 2 + offset


def completion_labels(client, path, line, character):
    response = client.at("textDocument/completion", path, line, character)
    return [item["label"] for item in response["result"]["items"]]


def hover_text(client, path, line, character):
    result = client.at("textDocument/hover", path, line, character)["result"]
    return None if result is None else result["contents"]["value"]


def stop_quietly(client):
    """Ends a server that a failed check left running.

    A live server keeps its working directory locked on Windows, where
    sprig.cmd's JVM survives killing the launcher alone."""
    if client.proc.poll() is None:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(client.proc.pid), "/T", "/F"], capture_output=True)
        client.proc.kill()


def check_workspace(directory):
    shapes, main = directory / "shapes.spr", directory / "main.spr"
    bad, uses_bad = directory / "bad.spr", directory / "uses_bad.spr"
    shapes.write_text(SHAPES, encoding="utf-8")
    main.write_text(MAIN, encoding="utf-8")
    bad.write_text(BAD, encoding="utf-8")
    uses_bad.write_text(USES_BAD, encoding="utf-8")
    run = subprocess.run([str(SPRIG), "run", str(main)], capture_output=True, text=True, cwd=directory)
    check("fixture-runs", run.returncode == 0 and run.stdout.endswith("4\n3.0\nbadbad\n"), run.stdout + run.stderr)

    client = Client(directory)
    early = client.request("textDocument/hover", {"textDocument": {"uri": uri(main)},
                                                  "position": {"line": 0, "character": 0}})
    check("request-before-initialize", early.get("error", {}).get("code") == -32002, early)
    capabilities = initialize(client, directory)["capabilities"]
    check("capabilities", capabilities["hoverProvider"] and capabilities["definitionProvider"]
          and capabilities["referencesProvider"] and capabilities["documentSymbolProvider"]
          and capabilities["documentFormattingProvider"]
          and capabilities["completionProvider"]["triggerCharacters"] == ["."]
          and capabilities["renameProvider"] == {"prepareProvider": True}
          and capabilities["codeActionProvider"] == {"codeActionKinds": ["quickfix"]}
          and capabilities["textDocumentSync"]["change"] == 1, capabilities)
    unknown = client.request("workspace/symbol", {"query": "x"})
    check("unknown-method", unknown.get("error", {}).get("code") == -32601, unknown)

    # Diagnostics come from the same pipeline as `sprig check`.
    client.open(main, MAIN)
    check("diagnostics-clean", client.wait_diagnostics(main) == [])
    broken = MAIN.replace("print(moved.x)", "print(moved.z)")
    client.change(main, broken, 2)
    errors = client.wait_diagnostics(main, lambda d: d != [])
    line = broken.splitlines().index("print(moved.z)")
    check("diagnostics-error", len(errors) == 1 and errors[0]["code"] == "SPR-NAME-UNRESOLVED"
          and errors[0]["range"]["start"]["line"] == line and errors[0]["severity"] == 1
          and "no member 'z'" in errors[0]["message"], errors)
    client.change(main, MAIN, 3)
    check("diagnostics-fixed", client.wait_diagnostics(main, lambda d: d == []) == [])

    # An unsaved buffer of an imported module is what dependents see.
    client.open(shapes, SHAPES.replace("func area(", "func surface("))
    overlay = client.wait_diagnostics(main, lambda d: d != [])
    check("unsaved-import-buffer", any("no member 'area'" in d["message"] for d in overlay), overlay)
    client.change(shapes, SHAPES, 2)
    check("unsaved-import-buffer-restored", client.wait_diagnostics(main, lambda d: d == []) == [])

    # An error inside an imported module is shown on the import that reaches it.
    client.open(uses_bad, USES_BAD)
    imported = client.wait_diagnostics(uses_bad, lambda d: d != [])
    related = imported[0].get("relatedInformation", [{}])[0].get("location", {})
    check("imported-module-error", len(imported) == 1 and imported[0]["range"]["start"]["line"] == 0
          and imported[0]["message"].startswith("bad.spr:2:")
          and related.get("uri") == uri(bad) and related["range"]["start"]["line"] == 1, imported)
    # Each diagnostic names its `sprig help` topic, as `sprig check --json` does.
    cli = subprocess.run([str(SPRIG), "check", str(bad), "--json"], capture_output=True, text=True,
                         encoding="utf-8", cwd=directory)
    topic = json.loads(cli.stdout)["diagnostics"][0].get("relatedHelp")
    check("diagnostic-help-topic", topic is not None and imported[0].get("data") == {"relatedHelp": topic},
          (topic, imported))
    client.notify("textDocument/didClose", {"textDocument": {"uri": uri(uses_bad)}})
    check("close-clears-diagnostics", client.wait_diagnostics(uses_bad, lambda d: d == []) == [])

    # A use of a deprecated Java declaration is a warning, not an error, and a
    # diagnostic with a worked example carries that page as the link of its code.
    java_use = directory / "java_use.spr"
    client.open(java_use, 'import java.util.Collections as Collections\nimport java.util.Date as Date\n'
                          'let date = Date(126, 0, 15)\nCollections.sort(["b", "a"])\n')
    published = {d["code"]: d for d in client.wait_diagnostics(java_use, lambda d: len(d) == 2)}
    deprecated = published.get("SPR-JVM-DEPRECATED", {})
    check("deprecation-is-a-warning", deprecated.get("severity") == 2
          and deprecated.get("range", {}).get("start", {}).get("line") == 2
          and deprecated.get("message", "").startswith(
              "Calling deprecated Java constructor java.util.Date(int, int, int)\nhint: "),
          published)
    unmatched = published.get("SPR-JVM-MEMBER", {})
    check("diagnostic-example-link", unmatched.get("severity") == 1 and unmatched.get("codeDescription")
          == {"href": "https://colinhouse.github.io/Sprig/en/guide/java-interop-cookbook#collections"}, published)
    client.notify("textDocument/didClose", {"textDocument": {"uri": uri(java_use)}})
    client.wait_diagnostics(java_use, lambda d: d == [])

    # Hover shows declarations in Sprig syntax with their comments and types.
    sum_line = 5
    area_hover = hover_text(client, main, sum_line, position(MAIN, sum_line, "area", offset=1))
    check("hover-function-comment", "func area(shape: Shape) -> Float" in area_hover
          and "Area of a shape." in area_hover, area_hover)
    sum_hover = hover_text(client, main, sum_line, position(MAIN, sum_line, "sum"))
    check("hover-local-type", "var sum: Float" in sum_hover and "Local variable in `total`" in sum_hover, sum_hover)
    field_line = MAIN.splitlines().index("print(moved.x)")
    field_hover = hover_text(client, main, field_line, position(MAIN, field_line, "x"))
    check("hover-field", "let x: Int" in field_hover and "Field of `Point`" in field_hover, field_hover)
    length_line = MAIN.splitlines().index("    print(maybe.length())")
    length_hover = hover_text(client, main, length_line, position(MAIN, length_line, "length"))
    check("hover-builtin-method", "length(...) -> Int" in length_hover, length_hover)
    # Sprig's Error is shown by its Sprig name, and its toString() is the builtin.
    error_line = MAIN.splitlines().index("    print(problem.toString() + problem.message)")
    to_string_hover = hover_text(client, main, error_line, position(MAIN, error_line, "toString"))
    check("hover-error-tostring", "Built-in method of `Error`" in to_string_hover, to_string_hover)
    binder_hover = hover_text(client, main, error_line, position(MAIN, error_line, "problem"))
    check("hover-error-binder", "problem: Error" in binder_hover and "SprigError" not in binder_hover,
          binder_hover)
    message_hover = hover_text(client, main, error_line, position(MAIN, error_line, "message"))
    check("hover-error-message", "message: String" in message_hover and "String?" not in message_hover,
          message_hover)
    narrowed = hover_text(client, main, length_line, position(MAIN, length_line, "maybe"))
    check("hover-narrowed-type", "let maybe: String?" in narrowed and "Here: `String`" in narrowed, narrowed)
    emoji_line = MAIN.splitlines().index('print("😀😀" + word.toUpperCase())')
    character = position(MAIN, emoji_line, "word")
    emoji = client.at("textDocument/hover", main, emoji_line, character + 1)["result"]
    check("utf16-positions", emoji is not None and emoji["range"]["start"]["character"] == character
          and "let word: String" in emoji["contents"]["value"], emoji)
    check("hover-nothing", client.at("textDocument/hover", main, 1, 0)["result"] is None)

    # Definition across modules and to an import's file.
    definition = client.at("textDocument/definition", main, sum_line,
                           position(MAIN, sum_line, "area"))["result"]
    check("definition-other-module", definition["uri"] == uri(shapes)
          and definition["range"]["start"] == {"line": 17, "character": 5}, definition)
    module = client.at("textDocument/definition", main, 0, 9)["result"]
    check("definition-import", module["uri"] == uri(shapes)
          and module["range"]["start"] == {"line": 0, "character": 0}, module)
    local = client.at("textDocument/definition", main, sum_line, position(MAIN, sum_line, "item"))["result"]
    check("definition-local", local["uri"] == uri(main) and local["range"]["start"] == {"line": 4, "character": 8},
          local)

    # References: every use of Point, in both files.
    point_line = MAIN.splitlines().index("let p = shapes.Point(x=1, y=2)")
    point = position(MAIN, point_line, "Point")
    references = client.at("textDocument/references", main, point_line, point,
                           context={"includeDeclaration": True})["result"]
    places = sorted((Path(r["uri"]).name, r["range"]["start"]["line"]) for r in references)
    check("references-across-files", places == [("main.spr", point_line), ("shapes.spr", 9),
                                                ("shapes.spr", 13), ("shapes.spr", 14)], places)
    without = client.at("textDocument/references", main, point_line, point,
                        context={"includeDeclaration": False})["result"]
    check("references-without-declaration", len(without) == 3, without)

    # Outline of the imported module.
    symbols = client.request("textDocument/documentSymbol", {"textDocument": {"uri": uri(shapes)}})["result"]
    outline = {s["name"]: [c["name"] for c in s.get("children", [])] for s in symbols}
    check("document-symbols", outline == {"Shape": ["Circle", "Square"], "Color": ["Red", "Green"],
                                          "Point": ["x", "y", "moved"], "area": []}, outline)
    circle = symbols[0]["children"][0]
    check("document-symbol-ranges", circle["selectionRange"]["start"] == {"line": 2, "character": 4}
          and circle["children"][0]["name"] == "radius", circle)

    # Completion: members after a dot, names in scope, and types.
    def complete_on(text, line, character, version):
        client.change(main, text, version)
        return completion_labels(client, main, line, character)

    end = len(MAIN.splitlines())
    labels = complete_on(MAIN + "print(moved.)\n", end, 12, 4)
    check("completion-class-members", labels[:4] == ["x", "y", "moved", "toString"], labels)
    labels = complete_on(MAIN + "print(shapes.)\n", end, 13, 5)
    check("completion-module-members", set(labels) == {"Shape", "Color", "Point", "area"}, labels)
    labels = complete_on(MAIN + "print(shapes.Shape.)\n", end, 19, 6)
    check("completion-variant-cases", labels == ["Circle", "Square"], labels)
    labels = complete_on(MAIN + "print(word.)\n", end, 11, 7)
    check("completion-string-methods", "length" in labels and "substring" in labels and "append" not in labels,
          labels)
    labels = complete_on(MAIN + "var counts = [1].toMutableList()\ncounts.\n", end + 1, 7, 8)
    check("completion-mutable-list", "append" in labels and "sort" in labels and "size" in labels, labels)
    inner = MAIN.replace("        sum += shapes.area(item)\n", "        sum += shapes.area(item)\n        it\n")
    labels = complete_on(inner, 6, 10, 9)
    check("completion-scope", labels[:3] == ["item", "sum", "items"] and "total" in labels
          and "print" in labels and "while" in labels, labels[:12])
    labels = complete_on(MAIN + "let q: Sh\n", end, 9, 10)
    check("completion-type-position", "shapes" in labels and "Int" in labels and "List" in labels
          and "print" not in labels and "while" not in labels, labels)
    unresolved = inner.replace("        it\n", "        items.\n") + "print(nowhere)\n"
    labels = complete_on(unresolved, 6, 14, 11)
    check("completion-written-type-despite-name-error", "size" in labels and "map" in labels, labels)
    client.change(main, unresolved.replace("        items.\n", ""), 12)
    client.wait_diagnostics(main, lambda d: any("nowhere" in x["message"] for x in d))
    local = client.at("textDocument/definition", main, sum_line, position(MAIN, sum_line, "item"))["result"]
    check("definition-despite-name-error", local is not None
          and local["range"]["start"] == {"line": 4, "character": 8}, local)
    labels = complete_on(MAIN + "# shapes.\n", end, 9, 13)
    check("completion-not-in-comment", labels == [], labels)
    labels = complete_on(MAIN + "let \n", end, 4, 14)
    check("completion-not-for-new-name", labels == [], labels)

    # Formatting is `sprig fmt`, as one whole-document edit.
    client.change(main, MAIN.replace("var sum = 0.0", "var sum   =   0.0"), 15)
    edits = client.request("textDocument/formatting", {"textDocument": {"uri": uri(main)},
                                                       "options": {"tabSize": 4, "insertSpaces": True}})["result"]
    check("formatting-edit", len(edits) == 1 and edits[0]["newText"] == MAIN
          and edits[0]["range"]["start"] == {"line": 0, "character": 0}, edits)
    client.change(main, MAIN, 16)
    edits = client.request("textDocument/formatting", {"textDocument": {"uri": uri(main)},
                                                       "options": {"tabSize": 4, "insertSpaces": True}})["result"]
    check("formatting-canonical", edits == [], edits)
    client.change(main, MAIN + "let = \n", 17)
    edits = client.request("textDocument/formatting", {"textDocument": {"uri": uri(main)},
                                                       "options": {"tabSize": 4, "insertSpaces": True}})["result"]
    check("formatting-syntax-error", edits is None, edits)

    # Navigation can use a checked snapshot on untouched lines, never for edits.
    point = position(MAIN, sum_line, "sum")
    check("syntax-error-hover", hover_text(client, main, sum_line, point) == sum_hover)
    destination = client.at("textDocument/definition", main, sum_line, point)["result"]
    check("syntax-error-definition", destination and destination["range"]["start"]["line"] == 3, destination)
    refs = client.at("textDocument/references", main, sum_line, point,
                     context={"includeDeclaration": True})["result"]
    check("syntax-error-references", len(refs) == 3, refs)
    check("syntax-error-no-rename", not client.at("textDocument/prepareRename", main, sum_line, point).get("result"))
    symbols = client.request("textDocument/documentSymbol", {"textDocument": {"uri": uri(main)}})["result"]
    check("syntax-error-outline", [s["name"] for s in symbols][:3] == ["total", "p", "moved"], symbols)
    client.change(main, MAIN.replace("sum +=", "sum +") + "let = \n", 18)
    check("changed-line-no-old-hover", hover_text(client, main, sum_line, point) is None)
    client.change(main, MAIN.replace("var sum =", "var net =") + "let = \n", 19)
    check("changed-definition-no-old-target", client.at("textDocument/definition", main, sum_line, point)["result"] is None)
    client.notify("textDocument/didClose", {"textDocument": {"uri": uri(shapes)}})
    shapes.write_text(SHAPES.replace("func area(", "func surface("), encoding="utf-8")
    old_target = client.at("textDocument/definition", main, sum_line, position(MAIN, sum_line, "area"))["result"]
    check("no-stale-definition-on-disk", old_target is None, old_target)
    shapes.write_text(SHAPES, encoding="utf-8")
    labels = complete_on(MAIN + 'let s = """\nshapes.\n"""\n', end + 1, 7, 20)
    check("completion-not-in-block", labels == [], labels)
    labels = complete_on(MAIN + 'let s = """\nshapes.\n""" + shapes.\n', end + 2, 13, 21)
    check("completion-after-block", "area" in labels, labels)
    client.change(main, MAIN, 22)
    client.wait_diagnostics(main, lambda d: d == [])

    # Rename is limited to locals and parameters and verified before answering.
    prepared = client.at("textDocument/prepareRename", main, 3, 9)["result"]
    check("prepare-rename", prepared["placeholder"] == "sum"
          and prepared["range"]["start"] == {"line": 3, "character": 8}, prepared)
    renamed = client.at("textDocument/rename", main, 3, 9, newName="acc")["result"]["changes"][uri(main)]
    check("rename-local", sorted((e["range"]["start"]["line"], e["range"]["start"]["character"]) for e in renamed)
          == [(3, 8), (5, 8), (6, 11)] and all(e["newText"] == "acc" for e in renamed), renamed)
    renamed = client.at("textDocument/rename", main, 2, 11, newName="values")["result"]["changes"][uri(main)]
    check("rename-parameter", len(renamed) == 2, renamed)
    capture = client.at("textDocument/rename", main, 3, 9, newName="item")
    check("rename-refuses-capture", capture.get("error", {}).get("code") == -32803
          and "would change what other names refer to" in capture["error"]["message"], capture)
    keyword = client.at("textDocument/rename", main, 3, 9, newName="while")
    check("rename-refuses-keyword", keyword.get("error", {}).get("code") == -32602, keyword)
    function = client.at("textDocument/prepareRename", main, 2, 6)
    check("rename-refuses-shared-name", function.get("error", {}).get("code") == -32803
          and "Only local variables and parameters" in function["error"]["message"], function)

    inferred = directory / "inferred.spr"
    callback = 'let sizes = ["tea"].map(fn(word) => word.length())\n'
    client.open(inferred, callback)
    use = callback.index("word.")
    decl = callback.index("word")
    info = hover_text(client, inferred, 0, use + 1)
    check("hover-contextual-lambda", "word: String" in (info or ""), info)
    labels = completion_labels(client, inferred, 0, use + len("word."))
    check("completion-contextual-lambda", "length" in labels and "substring" in labels, labels)
    response = client.at("textDocument/rename", inferred, 0, decl, newName="drink")
    changes = response.get("result", {}).get("changes", {}).get(uri(inferred), [])
    check("rename-contextual-lambda",
          sorted(e["range"]["start"]["character"] for e in changes) == [decl, use], response)

    check("shutdown-exit", client.stop() == 0, "".join(client.stderr))
    unclean = Client(directory)
    initialize(unclean, directory)
    check("exit-without-shutdown", unclean.stop(shutdown=False) == 1)


def check_if_expressions(directory):
    """Names in if-expression conditions and branches: hover sees the if statement's narrowing, rename reaches them all."""
    path = directory / "choose.spr"
    path.write_text(IF_EXPRESSIONS, encoding="utf-8")
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, IF_EXPRESSIONS)
        check("if-expression-clean", client.wait_diagnostics(path) == [])
        narrowed = hover_text(client, path, 5, position(IF_EXPRESSIONS, 5, "value"))
        check("if-expression-hover-narrowed", "value: Int?" in narrowed and "Here: `Int`" in narrowed, narrowed)
        condition = hover_text(client, path, 2, position(IF_EXPRESSIONS, 2, "value"))
        check("if-expression-hover-condition", "value: Int?" in condition and "Here:" not in condition, condition)
        # An elif sees the earlier condition false (#125): the binding is narrowed in its condition.
        elif_condition = hover_text(client, path, 4, position(IF_EXPRESSIONS, 4, "value"))
        check("if-expression-hover-elif-condition", "Here: `Int`" in elif_condition, elif_condition)
        right_side = hover_text(client, path, 4, position(IF_EXPRESSIONS, 4, "value", 1))
        check("if-expression-hover-elif-and", "Here: `Int`" in right_side, right_side)
        references = client.at("textDocument/references", path, 1, position(IF_EXPRESSIONS, 1, "doubled"),
                               context={"includeDeclaration": True})["result"]
        places = sorted((r["range"]["start"]["line"], r["range"]["start"]["character"]) for r in references)
        check("if-expression-references", places == [(1, 8), (4, 35), (5, 26), (7, 19)], places)
        renamed = client.at("textDocument/rename", path, 0, position(IF_EXPRESSIONS, 0, "value"),
                            newName="amount")["result"]["changes"][uri(path)]
        places = sorted((e["range"]["start"]["line"], e["range"]["start"]["character"]) for e in renamed)
        check("if-expression-rename", places == [(0, 14), (2, 14), (4, 9), (4, 27), (5, 18)]
              and all(e["newText"] == "amount" for e in renamed), renamed)
        capture = client.at("textDocument/rename", path, 1, position(IF_EXPRESSIONS, 1, "doubled"), newName="value")
        check("if-expression-rename-refuses-capture", capture.get("error", {}).get("code") == -32803, capture)
        symbols = client.request("textDocument/documentSymbol", {"textDocument": {"uri": uri(path)}})["result"]
        check("if-expression-symbols", [s["name"] for s in symbols] == ["describe", "total", "label"], symbols)
        formatting = {"textDocument": {"uri": uri(path)}, "options": {"tabSize": 4, "insertSpaces": True}}
        check("if-expression-formatting-canonical", client.request("textDocument/formatting", formatting)["result"] == [])
        # A missing else shows in the editor as `sprig check` reports it.
        client.change(path, IF_EXPRESSIONS.replace('else:\n    "few"\n', ''), 2)
        errors = client.wait_diagnostics(path, lambda d: d != [])
        check("if-expression-missing-else", len(errors) == 1 and errors[0]["code"] == "SPR-SYNTAX-ERROR"
              and "needs an else branch" in errors[0]["message"]
              and errors[0]["range"]["start"] == {"line": 10, "character": 12}, errors)
        # The rest of the file keeps its features while the else is being written.
        still = hover_text(client, path, 11, position(IF_EXPRESSIONS, 11, "describe"))
        check("if-expression-missing-else-hover", "describe" in still and "String" in still, still)
        definition = client.at("textDocument/definition", path, 11, position(IF_EXPRESSIONS, 11, "describe"))["result"]
        check("if-expression-missing-else-definition", definition is not None
              and definition["range"]["start"] == {"line": 0, "character": 5}, definition)
        symbols = client.request("textDocument/documentSymbol", {"textDocument": {"uri": uri(path)}})["result"]
        check("if-expression-missing-else-symbols", [s["name"] for s in symbols] == ["describe", "total", "label"], symbols)
        short = 'let cells: List[Int?] = [null, 2]\nlet sizes = cells.map(fn(cell) => if cell != null: cell + 1 else: 0)\n'
        client.change(path, short, 3)
        check("short-if-clean", client.wait_diagnostics(path) == [])
        narrowed = hover_text(client, path, 1, position(short, 1, "cell +"))
        check("short-if-narrowing", "Here: `Int`" in narrowed, narrowed)
        client.change(path, short.replace(" else: 0", ""), 4)
        errors = client.wait_diagnostics(path, lambda d: d != [])
        check("short-if-missing-else", len(errors) == 1 and errors[0]["code"] == "SPR-SYNTAX-ERROR"
              and "needs an else branch" in errors[0]["message"], errors)
        still = hover_text(client, path, 1, position(short, 1, "cell +"))
        check("short-if-incomplete-hover", "Here: `Int`" in still, still)
        check("if-expression-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        if client.proc.poll() is None:
            client.proc.kill()


def check_line_endings(directory):
    """Editors on Windows keep CRLF documents and send VS Code's URI spelling."""
    client = Client(directory)
    try:
        initialize(client, directory)
        source = "func twice(x: Int) -> Int:\n    return x * 2\n\nprint(twice(21))\n"
        crlf = source.replace("\n", "\r\n")
        path = directory / "crlf.spr"
        client.open(path, crlf)
        check("crlf-clean", client.wait_diagnostics(path) == [])
        format_params = {"textDocument": {"uri": uri(path)}, "options": {"tabSize": 4, "insertSpaces": True}}
        edits = client.request("textDocument/formatting", format_params)["result"]
        check("crlf-formatting-canonical", edits == [], edits)
        client.change(path, crlf.replace("x * 2", "x  *  2"), 2)
        edits = client.request("textDocument/formatting", format_params)["result"]
        check("crlf-formatting-keeps-line-endings", len(edits) == 1 and edits[0]["newText"] == crlf, edits)
        client.change(path, 'let a = 1\r\nlet b: Int = "x"\r\n', 3)
        diagnostics = client.wait_diagnostics(path, lambda d: d != [])
        check("crlf-diagnostic-position", diagnostics[0]["range"]["start"] == {"line": 1, "character": 13},
              diagnostics)
        # A quick fix that inserts a line keeps the document's CRLF line endings.
        unimported = 'let text = files.read_utf8("x.txt")\r\nprint(text.length())\r\n'
        client.change(path, unimported, 4)
        unresolved = [d for d in client.diagnostics_at(path, 4) if d["code"] == "SPR-NAME-UNRESOLVED"]
        actions = code_actions(client, path, unresolved[0]["range"], unresolved) if unresolved else []
        edits = actions[0]["edit"]["changes"][uri(path)] if len(actions) == 1 else []
        check("crlf-quick-fix", len(edits) == 1 and edits[0]["newText"] == 'import "@std/files.spr" as files\r\n'
              and edits[0]["range"]["start"] == {"line": 0, "character": 0}, actions)
        client.change(path, apply_edits(unimported, edits), 5)
        remaining = client.diagnostics_at(path, 5)
        check("crlf-quick-fix-applied", all(d["code"] != "SPR-NAME-UNRESOLVED" for d in remaining), remaining)
        # A change given as a range. A position past the end of a line means the end of
        # its text, which in a CRLF document is before the "\r": the insertion once landed
        # between "\r" and "\n" and cut the line in two.
        def insert_at(line, character, text, version):
            point = {"line": line, "character": character}
            client.notify("textDocument/didChange", {"textDocument": {"uri": uri(path), "version": version},
                                                     "contentChanges": [{"range": {"start": point, "end": point}, "text": text}]})
        client.change(path, 'let a = 1\r\nprint(a)\r\n', 6)
        check("crlf-before-ranged-change", client.diagnostics_at(path, 6) == [])
        insert_at(0, 999, " + 1", 7)
        check("crlf-ranged-change-at-line-end", client.diagnostics_at(path, 7) == [])
        hovered = hover_text(client, path, 0, 4)
        check("crlf-ranged-change-text", hovered is not None and "Int" in hovered, hovered)
        # A column that does not fit 32 bits is past the end of the line too; it once wrapped to column 0.
        insert_at(0, 2147483648, " + 2", 8)
        check("ranged-change-at-a-column-past-32-bits", client.diagnostics_at(path, 8) == [])
        # A lone "\r" ends a line, as the compiler counts lines: a diagnostic on the second
        # line is reported there, not on the first.
        client.change(path, 'let a = 1\rlet b: Int = "x"\r', 9)
        lone = client.diagnostics_at(path, 9)
        check("lone-cr-diagnostic-position", len(lone) == 1 and lone[0]["range"]["start"] == {"line": 1, "character": 13}, lone)
        if os.name == "nt":
            # VS Code writes a lowercase drive and an escaped colon; diagnostics
            # must come back under that exact URI.
            other = directory / "vscode uri.spr"
            plain = uri(other)
            spelled = "file:///" + plain[8].lower() + "%3A" + plain[10:]
            client.notify("textDocument/didOpen", {"textDocument": {
                "uri": spelled, "languageId": "sprig", "version": 1, "text": 'let n: Int = "x"\r\n'}})
            deadline = time.time() + TIMEOUT
            published = None
            while published is None and time.time() < deadline:
                published = next((m["params"] for m in client.notifications
                                  if m.get("method") == "textDocument/publishDiagnostics"
                                  and m["params"]["uri"] == spelled and m["params"]["diagnostics"]), None)
                if published is None:
                    client._next(deadline)
            check("vscode-windows-uri", published is not None
                  and published["diagnostics"][0]["code"] == "SPR-TYPE-ASSIGN", published)
        check("crlf-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        stop_quietly(client)


def check_contracts(directory):
    path = directory / "contracts.spr"
    source = ("func clamp(n: Int) -> Int:\n"
              "    requires n >= 0\n"
              "    ensures result <= n\n"
              "    return n\n")
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, source)
        check("contract-clean", client.wait_diagnostics(path) == [])
        refs = client.at("textDocument/references", path, 0, position(source, 0, "n:"),
                         context={"includeDeclaration": True})["result"]
        check("contract-references", sorted(r["range"]["start"]["line"] for r in refs) == [0, 1, 2, 3], refs)
        labels = completion_labels(client, path, 2, 14)
        check("result-in-ensures", "result" in labels and "n" in labels, labels[:8])
        for line, column in [(1, 14), (3, 12)]:
            check(f"no-result-on-{line}", "result" not in completion_labels(client, path, line, column))
    finally:
        client.stop()


def check_local_function(directory):
    path = directory / "local.spr"
    source = ("func outer(offset: Int) -> Int:\n"
              "    let base = offset + 1\n"
              "    func add(x: Int) -> Int:\n"
              "        return base + x\n"
              "    return add(2)\n")
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, source)
        check("local-function-clean", client.wait_diagnostics(path) == [])
        hover = hover_text(client, path, 4, 12)
        check("local-function-hover", hover and "func add(x: Int)" in hover, hover)
        result = client.at("textDocument/definition", path, 3, 16)["result"]
        check("local-function-capture", result and result["range"]["start"]["line"] == 1, result)
        result = client.at("textDocument/references", path, 2, 10,
                           context={"includeDeclaration": True})["result"]
        check("local-function-references", sorted(r["range"]["start"]["line"] for r in result) == [2, 4], result)
        client.change(path, source.replace("add(2)", "ad"), 2)
        labels = completion_labels(client, path, 4, 13)
        check("local-function-complete", "add" in labels and "x" not in labels, labels)
        client.change(path, source.replace("base + x", "ba"), 3)
        labels = completion_labels(client, path, 3, 17)
        check("local-function-inside", "base" in labels and "offset" in labels and "add" in labels, labels)
    finally:
        stop_quietly(client)


def check_public_completions(directory):
    path = directory / "use_priv.spr"
    library = directory / "private_module.spr"
    library.write_text("priv let hidden = 1\npriv class Internal(value: Int)\n"
                       "priv func helper() -> Int:\n    return hidden\n"
                       "class Box:\n    priv let secret: Int\n    let name: String\n"
                       "    priv func reset() -> Unit:\n        pass\n"
                       "    func count() -> Int:\n        return secret\n"
                       "func make() -> Box:\n    return Box(secret=helper(), name=\"sample\")\n",
                       encoding="utf-8")
    client = Client(directory)
    try:
        initialize(client, directory)
        header = 'import "./private_module.spr" as m\nlet b = m.make()\n'
        client.open(path, header + "print(b.name)\n")
        check("private-module-clean", client.wait_diagnostics(path) == [])
        for version, receiver, public, hidden in [
                (2, "m.", {"Box", "make"}, {"Internal", "hidden", "helper"}),
                (3, "b.", {"name", "count"}, {"secret", "reset"})]:
            client.change(path, header + receiver, version)
            labels = set(completion_labels(client, path, 2, len(receiver)))
            check("private-completion-" + receiver, public <= labels and not hidden & labels, labels)
        client.change(path, header + "let x = m.Box(", 4)
        names = completion_labels(client, path, 2, len("let x = m.Box("))
        check("private-constructor-no-completion", "secret=" not in names and "name=" not in names, names)
        help_ = client.at("textDocument/signatureHelp", path, 2, len("let x = m.Box("))["result"]
        check("private-constructor-no-signature", not help_, help_)
    finally:
        stop_quietly(client)


def check_constructor_completion(directory):
    path = directory / "complete.spr"
    library = directory / "records.spr"
    library.write_text("class Edge:\n    let label: String = \"x\"\n    let left: Int\n    let right: Int\n"
                       "variant Value:\n    Some(value: Int)\n    None\n", encoding="utf-8")
    for snippets in (False, True):
        client = Client(directory)
        try:
            capabilities = {"textDocument": {"completion": {"completionItem": {"snippetSupport": snippets}}}}
            initialize(client, directory, capabilities)
            prefix = 'import "./records.spr" as records\nlet x = '
            client.open(path, prefix + "records.Edge()")

            def items(version, expression):
                left, right = expression.split("|")
                client.change(path, prefix + left + right, version)
                cursor = len(prefix.splitlines()[-1]) + len(left)
                return client.at("textDocument/completion", path, 1, cursor)["result"]["items"]

            for version, expression, names in [
                    (2, "records.Edge(|", ["left", "right", "label"]),
                    (3, "records.Edge(left=[1, 2][0], |)", ["right", "label"]),
                    (4, "records.Edge(ri|, label=\"a,b\")", ["left", "right"]),
                    (5, "records.Value.Some(|)", ["value"])]:
                got = items(version, expression)
                fields = [i["insertText"] for i in got if i.get("kind") == 5 and "insertText" in i]
                required = [n for n in names if n != "label"]
                all_fields = [i["insertText"] for i in got if i.get("insertTextFormat") == 2]
                check(f"constructor-fields-{snippets}-{version}", fields == [n + "=" for n in names]
                      and all_fields == ([", ".join(n + "=$" + "{" + str(i) + "}" for i, n in enumerate(required, 1))]
                                         if snippets else []), (fields, all_fields))
            got = items(6, "records.Edge(left=|)")
            check(f"constructor-expects-value-{snippets}", not any(i.get("label") == "right=" for i in got))
        finally:
            stop_quietly(client)


def check_quick_fixes(directory):
    """Code actions carry the compiler's suggested edits, and applying one removes its diagnostic."""
    client = Client(directory)
    plain = None
    try:
        capabilities = initialize(client, directory)["capabilities"]
        check("quick-fix-capability", capabilities.get("codeActionProvider") == {"codeActionKinds": ["quickfix"]},
              capabilities)
        fixes = {}
        for name, source, code, clean in QUICK_FIXES:
            path = directory / (name + ".spr")
            # The CLI must see exactly the document we pass to didOpen, including CRLF.
            path.write_text(source, encoding="utf-8", newline="")
            cli = subprocess.run([str(SPRIG), "check", str(path), "--json"], capture_output=True, text=True,
                                 encoding="utf-8", cwd=directory)
            reported = [d for d in json.loads(cli.stdout)["diagnostics"] if d["code"] == code]
            client.open(path, source)
            published = [d for d in client.diagnostics_at(path, 1) if d["code"] == code]
            check("quick-fix-diagnostic-" + name, len(reported) == 1 and len(reported[0]["suggestedEdits"]) == 1
                  and len(published) == 1, (reported, published))
            edit = reported[0]["suggestedEdits"][0]
            # The action is the CLI's edit in LSP positions, for the diagnostic as it was published.
            actions = code_actions(client, path, published[0]["range"], published)
            expected = {"title": edit["description"], "kind": "quickfix", "diagnostics": published,
                        "edit": {"changes": {uri(path): [{"range": utf16_range(source, edit["range"]),
                                                          "newText": edit["newText"]}]}},
                        "isPreferred": True}
            check("quick-fix-" + name, actions == [expected], actions)
            fixes[name] = actions[0]
            client.change(path, apply_edits(source, actions[0]["edit"]["changes"][uri(path)]), 2)
            after = client.diagnostics_at(path, 2)
            check("quick-fix-applied-" + name, after == [] if clean else all(d["code"] != code for d in after), after)
            client.notify("textDocument/didClose", {"textDocument": {"uri": uri(path)}})

        # The constructor arguments come after two emoji: UTF-16 characters, and the written text.
        name = "named-constructor-after-emoji"
        emoji = next(text for case, text, _, _ in QUICK_FIXES if case == name)
        edit = fixes[name]["edit"]["changes"][uri(directory / (name + ".spr"))]
        arguments = {"start": {"line": 3, "character": position(emoji, 3, "1")},
                     "end": {"line": 3, "character": position(emoji, 3, "2") + 1}}
        check("quick-fix-utf16-range", edit == [{"range": arguments, "newText": "x=1, y=2"}], edit)

        # The server answers from its own check: the client's diagnostics neither add nor remove fixes.
        source = next(text for case, text, _, _ in QUICK_FIXES if case == "elif")
        path = directory / "ranges.spr"
        client.open(path, source)
        diagnostic = client.diagnostics_at(path, 1)[0]
        cursor = diagnostic["range"]["start"]
        at_cursor = code_actions(client, path, {"start": cursor, "end": cursor}, [])
        check("quick-fix-at-cursor", [a["title"] for a in at_cursor] == [fixes["elif"]["title"]], at_cursor)
        first_line = {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 9}}
        forged = dict(diagnostic, range=first_line, message="forged",
                      data={"suggestedEdits": [{"range": first_line, "newText": "oops", "description": "forged"}]})
        check("quick-fix-none-without-diagnostic", code_actions(client, path, first_line, [forged]) == [])
        check("quick-fix-only-other-kinds",
              code_actions(client, path, diagnostic["range"], [diagnostic], only=["refactor", "source"]) == [])
        check("quick-fix-only-quickfix",
              len(code_actions(client, path, diagnostic["range"], [diagnostic], only=["quickfix"])) == 1)

        # An imported file's error shows on the import, but its fix would edit that file: none here.
        (directory / "broken.spr").write_text(source, encoding="utf-8")
        importer = directory / "importer.spr"
        client.open(importer, 'import "./broken.spr" as broken\n\nprint(1)\n')
        shown = client.diagnostics_at(importer, 1)
        check("quick-fix-not-for-imported-file", len(shown) == 1 and shown[0]["code"] == "SPR-SYNTAX-ERROR"
              and code_actions(client, importer, shown[0]["range"], shown) == [], shown)
        check("quick-fix-shutdown", client.stop() == 0, "".join(client.stderr))

        # A fix is an edit, which a client without CodeAction literals cannot take.
        plain = Client(directory)
        capabilities = initialize(plain, directory, capabilities={})["capabilities"]
        check("quick-fix-needs-literal-support", "codeActionProvider" not in capabilities, capabilities)
        plain.open(path, source)
        plain.diagnostics_at(path, 1)
        check("quick-fix-none-without-literal-support",
              code_actions(plain, path, diagnostic["range"], [diagnostic]) == [])
        check("quick-fix-plain-shutdown", plain.stop() == 0, "".join(plain.stderr))
    finally:
        for started in (client, plain):
            if started is not None:
                stop_quietly(started)


INFERRED = '''import "@std/lists.spr" as lists

generic T:
    func identity(value: T) -> T:
        return value

generic T:
    class Box:
        let value: T

generic T:
    variant Option:
        Some:
            value: T
        None:

let a = identity(42)
let b = Box(value="x")
let c = Option.Some(value=1.5)
let d = identity[Int](7)
let e = lists.first(["a"])
let f = lists.Pair(first=1, second="x")
'''


def check_inferred_hover(directory):
    """Hover on a generic call written without type arguments shows the ones inferred."""
    client = Client(directory)
    try:
        initialize(client, directory)
        path = directory / "inferred.spr"
        client.open(path, INFERRED)
        check("inferred-clean", client.wait_diagnostics(path) == [])
        lines = INFERRED.splitlines()
        cases = [("let a = identity(42)", "identity", "Here: `identity[Int](...) -> Int`"),
                 ("let b = Box(value=\"x\")", "Box", "Here: `Box[String](...)`"),
                 ("let c = Option.Some(value=1.5)", "Some", "Here: `Option[Float].Some(...)`"),
                 # Spelled as this module writes it: through the import alias.
                 ("let e = lists.first([\"a\"])", "first", "Here: `lists.first[String](...) -> String?`"),
                 ("let f = lists.Pair(first=1, second=\"x\")", "Pair", "Here: `lists.Pair[Int, String](...)`")]
        for text, needle, expected in cases:
            line = lines.index(text)
            hover = hover_text(client, path, line, position(INFERRED, line, needle))
            check("hover-inferred-" + needle, expected in hover, hover)
        line = lines.index("let d = identity[Int](7)")
        written = hover_text(client, path, line, position(INFERRED, line, "identity"))
        check("hover-written-type-arguments", "Here:" not in written and "func identity" in written, written)
        check("inferred-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        if client.proc.poll() is None:
            if os.name == "nt":
                subprocess.run(["taskkill", "/PID", str(client.proc.pid), "/T", "/F"], capture_output=True)
            client.proc.kill()


PARENT_VIEW = """import java.util.Random as Random

class CountingRandom:
    let seed: Int
    var calls: Int = 0

    func next(bits: Int32) -> Int32:
        calls += 1
        return parent.next(bits)

conform CountingRandom to Random(seed) as parent
"""


def check_parent_view_completion(directory):
    """After the parent view's dot, completion offers the inherited methods, protected ones included."""
    client = Client(directory)
    try:
        initialize(client, directory)
        path = directory / "dice.spr"
        client.open(path, PARENT_VIEW)
        check("parent-view-clean", client.wait_diagnostics(path) == [])
        line = PARENT_VIEW.splitlines().index("        return parent.next(bits)")
        client.change(path, PARENT_VIEW.replace("parent.next(bits)", "parent."), 2)
        response = client.at("textDocument/completion", path, line, len("        return parent."))
        items = {item["label"]: item for item in response["result"]["items"]}
        check("completion-parent-view-protected", items.get("next", {}).get("detail") == "protected Random.next(...)",
              items.get("next"))
        check("completion-parent-view-public", "nextInt" in items and "setSeed" in items
              and items["nextInt"]["detail"] == "Random.nextInt(...)", sorted(items))
        check("completion-parent-view-no-internals", "clone" not in items and "finalize" not in items
              and "wait" not in items and "toString" in items, sorted(items))
        check("parent-view-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        if client.proc.poll() is None:
            if os.name == "nt":
                subprocess.run(["taskkill", "/PID", str(client.proc.pid), "/T", "/F"], capture_output=True)
            client.proc.kill()


def check_project(directory):
    project = directory / "lspdemo"
    project.mkdir()
    created = subprocess.run([str(SPRIG), "init"], cwd=project, capture_output=True, text=True)
    check("project-init", created.returncode == 0, created.stdout + created.stderr)
    (project / "src/money.spr").write_text('func format_cents(cents: Int) -> String:\n'
                                           '    return cents.toString() + " cents"\n', encoding="utf-8")
    (project / "src/main.spr").write_text('import "./money.spr" as money\n\n'
                                          'print(money.format_cents(250))\n', encoding="utf-8")
    (project / "tests").mkdir()
    (project / "tests/money_test.spr").write_text('import "../src/money.spr" as money\n\n'
                                                  'assert(money.format_cents(1) == "1 cents")\n', encoding="utf-8")
    money = project / "src/money.spr"
    client = Client(project)
    initialize(client, project)
    client.open(money, money.read_text(encoding="utf-8"))
    missing = client.wait_diagnostics(money)
    check("project-lock-missing", len(missing) == 1 and missing[0]["code"] == "SPR-PROJECT-LOCK-MISSING"
          and "sprig resolve" in missing[0]["message"], missing)
    resolved = subprocess.run([str(SPRIG), "resolve", "--offline"], cwd=project, capture_output=True, text=True)
    check("project-resolve", resolved.returncode == 0, resolved.stdout + resolved.stderr)
    client.notify("textDocument/didSave", {"textDocument": {"uri": uri(money)}})
    check("project-checked-with-lock", client.wait_diagnostics(money, lambda d: d == []) == [])
    references = client.at("textDocument/references", money, 0, 7, context={"includeDeclaration": False})["result"]
    places = sorted("/".join(Path(r["uri"]).parts[-2:]) for r in references)
    check("project-references-in-unopened-files", places == ["src/main.spr", "tests/money_test.spr"], places)
    renamed = client.at("textDocument/rename", money, 0, 7, newName="format")
    changes = renamed.get("result", {}).get("changes", {})
    check("rename-unopened-files", set(changes) == {uri(money), uri(project / "src/main.spr"),
                                                    uri(project / "tests/money_test.spr")}
          and all(len(edits) == 1 for edits in changes.values()), renamed)

    source = ('import java.lang.Runnable as Runnable\n'
              'import "@std/text.spr" as text\n'
              'class Point:\n    let offset: Int\n    func moved(by: Int) -> Int:\n        return offset + by\n'
              'class Worker:\n    func run() -> Unit:\n        pass\nconform Worker to Runnable\n'
              'variant State:\n    On\n    Pending\n    Off\n'
              'enum Color:\n    Red\n    Blue\nlet start = 1\n'
              'func show(word: String) -> String:\n    return text.trim(word)\n'
              'func read(n: Int) -> Int:\n    return start + n\n')
    lib = project / "src/shapes.spr"
    lib.write_text(source, encoding="utf-8")
    client.open(lib, source)
    check("rename-library-clean", client.diagnostics_at(lib, 1) == [])
    view = project / "src/view.spr"
    view.write_text('import "./shapes.spr" as m\nexport m.Point\n', encoding="utf-8")
    user = project / "src/client.spr"
    original = ('import "./shapes.spr" as m\nimport "./view.spr" as facade\n'
                'let p = facade.Point(offset=m.start)\nprint(p.offset + p.moved(1))\n'
                'func pick(s: m.State) -> Unit:\n    match s:\n        case m.State.On, m.State.Pending:\n'
                '            print(m.Color.Red)\n        case m.State.Off:\n            pass\n')
    user.write_text(original, encoding="utf-8")
    overlay = original + 'print("🌱" + p.offset + p.offset)\n'
    client.open(user, overlay)
    check("rename-consumer-clean", client.diagnostics_at(user, 1) == [])
    for needle, old, new, lengths in [
            ("class Point:", "Point", "Dot", (1, 1, 1)),
            ("let offset", "offset", "x", (2, 0, 4)),
            ("func moved", "moved", "shift", (1, 0, 1)),
            ("let start", "start", "base", (2, 0, 1)),
            ("variant State:", "State", "Mode", (1, 0, 4)),
            ("Pending", "Pending", "Waiting", (1, 0, 1)),
            ("enum Color:", "Color", "Shade", (1, 0, 1)),
            ("Red", "Red", "Crimson", (1, 0, 1))]:
        line = next(i for i, s in enumerate(source.splitlines()) if needle in s)
        response = client.at("textDocument/rename", lib, line, position(source, line, old), newName=new)
        changes = response.get("result", {}).get("changes", {})
        counts = tuple(len(changes.get(uri(p), [])) for p in (lib, view, user))
        check("rename-project-" + old, counts == lengths and
              apply_edits(overlay, changes[uri(user)]) == overlay.replace(old, new), response)
    for needle, name, replacement in [("func run", "run", "go"), ("text.trim", "trim", "strip"),
                                      ("let start", "start", "n"), ("Red", "Red", "Blue")]:
        line = next(i for i, s in enumerate(source.splitlines()) if needle in s)
        result = client.at("textDocument/rename", lib, line, position(source, line, name), newName=replacement)
        check("rename-refused-" + name, result.get("error", {}).get("code") == -32803, result)
    check("project-shutdown", client.stop() == 0, "".join(client.stderr))


def check_path_dependency_manifest(directory):
    """The manifest of a path dependency is part of what a project is checked against.

    Changing it after sprig resolve makes the lock stale, and sprig check says so. The
    server once kept the project it had loaded, since only the root's sprig.toml and
    sprig.lock told it to look again, and went on reporting nothing."""
    library = directory / "dep-lib"
    (library / "src").mkdir(parents=True)
    manifest = library / "sprig.toml"
    manifest.write_text('[project]\nname = "dep-lib"\nversion = "0.1.0"\nlanguage = "0.8"\nexports = ["a.spr"]\n', encoding="utf-8")
    (library / "src/a.spr").write_text("func one() -> Int:\n    return 1\n", encoding="utf-8")
    app = directory / "dep-app"
    (app / "src").mkdir(parents=True)
    (app / "sprig.toml").write_text('[project]\nname = "dep-app"\nversion = "0.1.0"\nlanguage = "0.8"\n\n'
                                    '[[dependency]]\nname = "lib"\npath = "../dep-lib"\n', encoding="utf-8")
    main = app / "src/main.spr"
    main.write_text('import "@lib/a.spr" as a\nprint(a.one())\n', encoding="utf-8")
    resolved = subprocess.run([str(SPRIG), "resolve", "--offline"], cwd=app, capture_output=True, text=True)
    check("dependency-manifest-resolve", resolved.returncode == 0, resolved.stdout + resolved.stderr)
    client = Client(app)
    try:
        initialize(client, app)
        client.open(main, main.read_text(encoding="utf-8"))
        check("dependency-manifest-clean", client.wait_diagnostics(main) == [])
        denied = client.at("textDocument/rename", main, 1, 8, newName="two")
        check("rename-refuses-dependency", denied.get("error", {}).get("code") == -32803, denied)
        manifest.write_text(manifest.read_text(encoding="utf-8").replace('"0.1.0"', '"0.2.0"'), encoding="utf-8")
        client.notify("textDocument/didSave", {"textDocument": {"uri": uri(main)}})
        stale = client.wait_diagnostics(main, lambda found: found != [])
        check("dependency-manifest-change-noticed", [d["code"] for d in stale] == ["SPR-PROJECT-LOCK-STALE"]
              and "'lib'" in stale[0]["message"], stale)
        again = subprocess.run([str(SPRIG), "resolve", "--offline"], cwd=app, capture_output=True, text=True)
        client.notify("textDocument/didSave", {"textDocument": {"uri": uri(main)}})
        check("dependency-manifest-resolved-again", again.returncode == 0
              and client.wait_diagnostics(main, lambda found: found == []) == [], again.stdout + again.stderr)
        check("dependency-manifest-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        stop_quietly(client)


def check_signature_help(directory):
    """A live call, even without its closing paren, exposes its declaration and active argument."""
    source = '''import java.lang.Math as Math
import java.lang.StringBuilder as StringBuilder
import "./signature_helper.spr" as helper
func greet(name: String = "Ada") -> String:
    return name
func add(left: Int, right: Int) -> Int:
    return left + right
func echo(text: String) -> String:
    return text
func lengths(items: List[Int], extra: Int) -> Int:
    return items.size() + extra
func flags(flag: Bool, count: Int) -> Int:
    return count
generic T:
    func identity(value: T) -> T:
        return value
variant Choice:
    Value(item: Int)
class Box:
    let width: Int
    let label: String = "box"
    func grow(amount: Int, extra: Int) -> Int:
        return width + amount + extra
let box = Box(width=1)
let builder = StringBuilder()
'''
    path = directory / "signatures.spr"
    (directory / "signature_helper.spr").write_text("func imported(first: Int, second: String) -> Int:\n    return first\n", encoding="utf-8")
    path.write_text(source, encoding="utf-8")
    client = Client(directory)
    try:
        caps = initialize(client, directory)["capabilities"]
        check("signature-help-capability", caps.get("signatureHelpProvider", {}).get("triggerCharacters") == ["(", ","], caps)
        client.open(path, source)
        for version, (tail, expected, active) in enumerate([
            ("greet(", "func greet(name: String = ...) -> String", 0),
            ("add(", "func add(left: Int, right: Int) -> Int", 0),
            ("add(1, ", "func add(left: Int, right: Int) -> Int", 1),
            ('add(echo("""\n text"), (#\n """).length(), ', "func add(left: Int, right: Int) -> Int", 1),
            ('add(echo("a,b").length(), ', "func add(left: Int, right: Int) -> Int", 1),
            ("add(add(1, 2), ", "func add(left: Int, right: Int) -> Int", 1),
            ("print(add(1, ", "func add(left: Int, right: Int) -> Int", 1),
            ("box.grow(1, ", "func grow(amount: Int, extra: Int) -> Int", 1),
            ('Box(label="hello", width=', "Box(width: Int, label: String)", 0),
            ('add(echo("a\\\"b,c").length(), ', "func add(left: Int, right: Int) -> Int", 1),
            ("lengths([1, 2], ", "func lengths(items: List[Int], extra: Int) -> Int", 1),
            ("identity[Int](", "func identity(value: T) -> T", 0),
            ("Choice.Value(item=", "Value(item: Int)", 0),
            ("helper.imported(1, ", "func imported(first: Int, second: String) -> Int", 1),
            ("add(\n    1, ", "func add(left: Int, right: Int) -> Int", 1),
            ("flags(count == 1", "func flags(flag: Bool, count: Int) -> Int", 0),
            ("\nprint(\"😀\" + add(1, ", "func add(left: Int, right: Int) -> Int", 1),
        ], 2):
            client.change(path, source + tail + "\n", version)
            line = source.count("\n") + tail.count("\n")
            column = len(tail.rsplit("\n", 1)[-1].encode("utf-16-le")) // 2
            response = client.at("textDocument/signatureHelp", path, line, column)
            result = response.get("result")
            check("signature-help-" + str(version), result is not None and result["signatures"][0]["label"] == expected
                  and result["activeParameter"] == active, response)
        # A call left open on its own line inside brackets that close further down: the
        # bracket's own closer is in the text already and is not added a second time.
        for version, (before, after) in enumerate([
            ("let items = [\n    add(1, ", "\n]\n"),
            ("print(\n    add(1, ", "\n)\n"),
            ("let table = {\n    \"k\": add(1, ", "\n}\n"),
            ("let nested = [\n    [\n        add(1, ", "\n    ]\n]\n"),
        ], 30):
            client.change(path, source + before + after, version)
            response = client.at("textDocument/signatureHelp", path, source.count("\n") + before.count("\n"),
                                 len(before.rsplit("\n", 1)[-1]))
            result = response.get("result")
            check("signature-help-inside-open-brackets-" + str(version), result is not None
                  and result["signatures"][0]["label"] == "func add(left: Int, right: Int) -> Int"
                  and result["activeParameter"] == 1, response)
        for version, (tail, name, minimum) in enumerate([
            ("Math.max(1, ", "max", 2),
            ("StringBuilder(", "StringBuilder", 2),
            ("builder.append(", "append", 2),
            ("let another = 0\n(builder).append(", "append", 2),
        ], 50):
            client.change(path, source + tail + "\n", version)
            response = client.at("textDocument/signatureHelp", path, source.count("\n") + tail.count("\n"), len(tail.rsplit("\n", 1)[-1]))
            result = response.get("result")
            check("signature-java-" + name, result is not None and len(result["signatures"]) >= minimum
                  and all(name + "(" in s["label"] for s in result["signatures"]), response)
            check("signature-java-parameter-labels-" + name, all(all(": " in p["label"] for p in s["parameters"]) for s in result["signatures"]), result)
        # Existing closing parentheses and CRLF text must not move the active argument.
        closed = source.replace("\n", "\r\n") + "add(1, 2)\r\n"
        client.change(path, closed, 60)
        response = client.at("textDocument/signatureHelp", path, source.count("\n"), 7)
        check("signature-closed-crlf", response.get("result", {}).get("activeParameter") == 1, response)
        for version, tail in enumerate(['# add(', 'echo("add(', 'let unrelated = ('], 70):
            client.change(path, source + tail + "\n", version)
            response = client.at("textDocument/signatureHelp", path, source.count("\n"), len(tail))
            check("signature-not-a-call-" + str(version), response.get("result") is None, response)
        check("signature-shutdown", client.stop() == 0)
    finally:
        stop_quietly(client)


def semantic_tokens(client, path, legend):
    response = client.request("textDocument/semanticTokens/full", {"textDocument": {"uri": uri(path)}})
    data = response.get("result", {}).get("data", [])
    tokens, line, character = [], 0, 0
    for index in range(0, len(data), 5):
        delta, column, length, kind, modifiers = data[index:index + 5]
        character = column if delta else character + column
        line += delta
        tokens.append((line, character, length, legend["tokenTypes"][kind], modifiers))
    return tokens


def check_semantic_tokens(directory):
    """Resolved symbols, rather than capitalization, distinguish a variable from a type or field."""
    source = '''class box:
    let value: Int
    func get(amount: Int) -> Int:
        let total = value + amount
        return total
let Uppercase = box(value=2)
print("😀" + Uppercase.get(3).toString())
# Uppercase and amount are not references here.
'''
    path = directory / "tokens.spr"
    path.write_text(source, encoding="utf-8")
    client = Client(directory)
    try:
        caps = initialize(client, directory)["capabilities"]
        provider = caps.get("semanticTokensProvider", {})
        check("semantic-tokens-capability", provider.get("full") is True and "legend" in provider, caps)
        client.open(path, source)
        check("semantic-fixture-checks", client.wait_diagnostics(path) == [])
        tokens = semantic_tokens(client, path, provider["legend"])
        expected = [(0, 6, 3, "class"), (1, 8, 5, "property"), (2, 9, 3, "method"),
                    (2, 13, 6, "parameter"), (3, 12, 5, "variable"), (5, 4, 9, "variable"),
                    (6, 13, 9, "variable"), (6, 23, 3, "method"), (1, 15, 3, "type")]
        for token in expected:
            check("semantic-symbol-" + str(token), any(t[:4] == token for t in tokens), tokens)
        check("semantic-no-comment", all(t[0] != 7 for t in tokens), tokens)
        declaration = 1 << provider["legend"]["tokenModifiers"].index("declaration")
        check("semantic-declaration-modifier", any(t[:4] == (0, 6, 3, "class") and t[4] & declaration for t in tokens), tokens)
        extended = 'import java.lang.Math as Math\n' + source + '''generic T:
    func identity(value: T) -> T:
        return value
let values: List[Int] = [1, 2]
print(Math.max(1, 2))
'''
        client.change(path, extended, 2)
        check("semantic-extended-fixture-checks", client.wait_diagnostics(path) == [])
        tokens = semantic_tokens(client, path, provider["legend"])
        for token in [(10, 25, 1, "typeParameter"), (12, 12, 4, "type"),
                      (13, 6, 4, "class"), (13, 11, 3, "method")]:
            check("semantic-extended-symbol-" + str(token), any(t[:4] == token for t in tokens), tokens)
        client.change(path, source + "let broken = (\n", 3)
        check("semantic-no-stale-positions", semantic_tokens(client, path, provider["legend"]) == [])
        check("semantic-shutdown", client.stop() == 0)
    finally:
        stop_quietly(client)


def check_reference_limit(directory):
    """A bounded search warns when it omits actual candidates, but not at an exact-fit boundary."""
    subprocess.run([str(SPRIG), "init"], cwd=directory, check=True, capture_output=True)
    path = directory / "src/shared.spr"
    path.write_text("func shared() -> Int:\n    return 1\n", encoding="utf-8")
    for number in range(200):
        (directory / f"src/use_{number:03}.spr").write_text('import "./shared.spr" as shared\nprint(shared.shared())\n', encoding="utf-8")
    subprocess.run([str(SPRIG), "resolve", "--offline"], cwd=directory, check=True, capture_output=True)
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, path.read_text(encoding="utf-8"))
        check("reference-limit-fixture-checks", client.wait_diagnostics(path) == [])
        result = client.at("textDocument/references", path, 0, 7, context={"includeDeclaration": False})
        check("reference-limit-exact-fit", len(result["result"]) == 200, result)
        check("reference-limit-exact-fit-no-warning", not any(n.get("method") == "window/showMessage" for n in client.notifications))
        (directory / "src/overflow.spr").write_text('import "./shared.spr" as shared\nprint(shared.shared())\n', encoding="utf-8")
        result = client.at("textDocument/references", path, 0, 7, context={"includeDeclaration": False})
        messages = [n["params"] for n in client.notifications if n.get("method") == "window/showMessage"]
        check("reference-limit-result-stays-bounded", len(result["result"]) == 200, result)
        check("reference-limit-warns", any(m["type"] == 2 and "incomplete" in m["message"] and "200" in m["message"] for m in messages), messages)
        check("reference-limit-shutdown", client.stop() == 0)
    finally:
        stop_quietly(client)


SEVERAL_CASES = '''enum Day:
    Sat
    Sun
    Mon

func rest(day: Day) -> Bool:
    match day:
        case Day.Sat, Day.Sun:
            return true
        case Day.Mon:
            return false
'''


def check_several_case_branch(directory):
    """Every case of a branch for several cases is a reference to its declaration (#250)."""
    path = directory / "rest.spr"
    path.write_text(SEVERAL_CASES, encoding="utf-8")
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, SEVERAL_CASES)
        check("several-cases-clean", client.wait_diagnostics(path) == [])
        second = position(SEVERAL_CASES, 7, "Sun")
        definition = client.at("textDocument/definition", path, 7, second)["result"]
        found = definition if isinstance(definition, list) else [definition] if definition else []
        targets = [(d["range"]["start"]["line"], d["range"]["start"]["character"]) for d in found]
        check("several-cases-definition-of-a-later-case", targets == [(2, 4)], definition)
        references = client.at("textDocument/references", path, 2, 4,
                               context={"includeDeclaration": False})["result"]
        places = sorted((r["range"]["start"]["line"], r["range"]["start"]["character"]) for r in references)
        check("several-cases-references-of-a-later-case", places == [(7, second)], places)
        owner = client.at("textDocument/references", path, 0, 5, context={"includeDeclaration": False})["result"]
        lines = sorted(r["range"]["start"]["line"] for r in owner)
        check("several-cases-type-referenced-by-each-case", lines == [5, 7, 7, 9], lines)
        check("several-cases-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        if client.proc.poll() is None:
            client.proc.kill()


LOCAL_VAR_NARROWING = '''func size(start: String?) -> Int:
    var word: String? = start
    if word == null:
        return 0
    let first = word.length()
    word = start
    return first
'''


def check_local_var_narrowing(directory):
    """Hover shows a local var as its checked type until the next assignment (#251)."""
    path = directory / "size.spr"
    path.write_text(LOCAL_VAR_NARROWING, encoding="utf-8")
    client = Client(directory)
    try:
        initialize(client, directory)
        client.open(path, LOCAL_VAR_NARROWING)
        check("local-var-narrowing-clean", client.wait_diagnostics(path) == [])
        checked = hover_text(client, path, 4, position(LOCAL_VAR_NARROWING, 4, "word"))
        check("local-var-narrowing-hover-checked", "word: String?" in checked and "Here: `String`" in checked, checked)
        assigned = hover_text(client, path, 5, position(LOCAL_VAR_NARROWING, 5, "word"))
        check("local-var-narrowing-hover-assigned", "word: String?" in assigned and "Here:" not in assigned, assigned)
        check("local-var-narrowing-shutdown", client.stop() == 0, "".join(client.stderr))
    finally:
        if client.proc.poll() is None:
            client.proc.kill()


def check_jvm_messages(directory):
    """The server's standard output carries the protocol and nothing else (#267).

    The JVM is made to print a warning of its own logging and a line of its own
    output on every start. Either one on standard output would sit in front of
    the first Content-Length header."""
    path = directory / "hello.spr"
    source = 'let greeting = "hello"\nprint(greeting)\n'
    path.write_text(source, encoding="utf-8")
    env = {name: value for name, value in os.environ.items() if name not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    env["JDK_JAVA_OPTIONS"] = "-XX:NewSize=64m -XX:MaxNewSize=32m -XX:+PrintCommandLineFlags"
    client = Client(directory, env=env)
    try:
        initialize(client, directory)
        client.open(path, source)
        check("jvm-messages-server-answers", client.wait_diagnostics(path) == [])
        hovered = hover_text(client, path, 1, position(source, 1, "greeting"))
        check("jvm-messages-hover", hovered is not None and "greeting: String" in hovered, hovered)
        check("jvm-messages-shutdown", client.stop() == 0, "".join(client.stderr))
        printed = "".join(client.stderr)
        check("jvm-messages-on-standard-error", "[gc,ergo" in printed and "-XX:+PrintCommandLineFlags" in printed, printed)
    finally:
        if client.proc.poll() is None:
            client.proc.kill()


def main():
    if not SPRIG.exists():
        print("Build first: python3 scripts/build.py", file=sys.stderr)
        sys.exit(2)
    with tempfile.TemporaryDirectory(prefix="sprig-lsp-") as temp:
        workspace = Path(temp).resolve() / "workspace"
        workspace.mkdir()
        check_workspace(workspace)
        conditionals = Path(temp).resolve() / "if expressions"
        conditionals.mkdir()
        check_if_expressions(conditionals)
        line_endings = Path(temp).resolve() / "line endings"
        line_endings.mkdir()
        check_line_endings(line_endings)
        quick_fixes = Path(temp).resolve() / "quick fixes"
        quick_fixes.mkdir()
        check_local_function(quick_fixes)
        check_contracts(quick_fixes)
        check_public_completions(quick_fixes)
        check_constructor_completion(quick_fixes)
        check_quick_fixes(quick_fixes)
        inferred = Path(temp).resolve() / "inferred"
        inferred.mkdir()
        check_inferred_hover(inferred)
        parent_view = Path(temp).resolve() / "parent view"
        parent_view.mkdir()
        check_parent_view_completion(parent_view)
        check_project(Path(temp).resolve())
        for name, suite in [("signatures", check_signature_help), ("tokens", check_semantic_tokens),
                            ("path dependency manifest", check_path_dependency_manifest),
                            ("reference limit", check_reference_limit),
                            ("several cases", check_several_case_branch),
                            ("local var narrowing", check_local_var_narrowing),
                            ("jvm messages", check_jvm_messages)]:
            directory = Path(temp).resolve() / name
            directory.mkdir()
            suite(directory)
    print(f"language server: {COUNT} passed, 0 failed")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print("FAIL language server:", exc, file=sys.stderr)
        raise
