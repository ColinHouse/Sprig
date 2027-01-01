#!/usr/bin/env python3
"""Newcomer guidance: constructs from other languages get the Sprig spelling where they
are reported, and help is enough to write a first program without the repository.

Each case is a program a Python, Java or C programmer writes first. The check asserts
the stable code, the targeted message or hint, and that the first diagnostic carries it."""
from pathlib import Path
import json
import os
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests" / "support"))
from check_batch import check_many  # noqa: E402
from json_output import json_output  # noqa: E402

SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
FAILURES = []
COUNT = 0

CONTRACT_PAIR = ("class Sink:\n    func write(line: String) -> Unit\nclass Console:\n"
                 "    func write(line: String) -> Unit:\n        print(line)\nconform Console to Sink\n")

# (name, source, code, text expected in the first diagnostic's message or hint); a source
# may be a dict of file name to text when the case needs a second module
CASES = [
    ("else-if", "if true:\n    print(1)\nelse if false:\n    print(2)\n", "SPR-SYNTAX-ERROR", "elif"),
    ("explicit-field-type", "class Box:\n    let count = 0\n", "SPR-SYNTAX-ERROR", "explicit types"),
    # The suggestion keeps the initializer as written and names a literal's type.
    ("explicit-field-type-string", "class User:\n    var name = \"ada\"  # display name\n", "SPR-SYNTAX-ERROR",
     "write 'var name: String = \"ada\"'"),
    ("explicit-field-type-negative", "class Shape:\n    let offset = -1.5\n", "SPR-SYNTAX-ERROR",
     "write 'let offset: Float = -1.5'"),
    ("explicit-field-type-expression", "let total = 3\nclass Box:\n    let count = total + 1\n", "SPR-SYNTAX-ERROR",
     "write 'let count: Type = total + 1'"),
    ("explicit-field-type-null", "class Box:\n    var label = null\n", "SPR-SYNTAX-ERROR",
     "write 'var label: Type? = null'"),
    ("declaration-without-value", "var label: String\nprint(1)\n", "SPR-SYNTAX-ERROR", "needs an initial value"),
    ("bare-var", "var count\nprint(1)\n", "SPR-SYNTAX-ERROR", "needs an initial value"),
    ("increment", "var count = 1\ncount++\n", "SPR-SYNTAX-ERROR", "count += 1"),
    # Habits that have one Sprig spelling each (#248): the message names it.
    ("not-in", "let xs = [1, 2]\nif 4 not in xs:\n    print(1)\n", "SPR-SYNTAX-ERROR", "'not (item in items)'"),
    ("safe-call", "func f(s: String?) -> Int?:\n    return s?.length()\n", "SPR-SYNTAX-ERROR", "no '?.' operator"),
    ("null-coalescing", "func f(s: String?) -> String:\n    return s ?? \"none\"\n", "SPR-SYNTAX-ERROR",
     "nulls.or_else(value, fallback)"),
    ("elvis", "func f(s: String?) -> String:\n    return s ?: \"none\"\n", "SPR-SYNTAX-ERROR",
     "nulls.or_else(value, fallback)"),
    ("for-with-index", "let xs = [\"a\"]\nfor i, x in xs:\n    print(x)\n", "SPR-SYNTAX-ERROR",
     "A for loop binds one name"),
    # An escape the language does not have is named, with what to write instead (#249).
    ("escape-java-unicode", "print(\"\\u0041\")\n", "SPR-LEX-STRING", "\\u{0041}"),
    ("escape-single-quote", "print(\"it\\'s\")\n", "SPR-LEX-STRING", "needs no backslash"),
    ("escape-nul", "print(\"a\\0b\")\n", "SPR-LEX-STRING", "\\u{0}"),
    ("escape-hex-byte", "print(\"\\x41\")\n", "SPR-LEX-STRING", "\\u{41}"),
    ("escape-unknown", "print(\"a\\qb\")\n", "SPR-LEX-STRING", "Unknown escape '\\q'"),
    ("escape-empty-code-point", "print(\"\\u{}\")\n", "SPR-LEX-STRING", "one to six hexadecimal digits"),
    # A number glued to a name is a number written the way another language writes it.
    ("number-doubled-separator", "let n = 1__000\n", "SPR-SYNTAX-ERROR", "one '_' between two digits"),
    ("number-octal-prefix", "let n = 0o17\n", "SPR-SYNTAX-ERROR", "0xFF"),
    ("number-type-suffix", "let n = 10L\n", "SPR-SYNTAX-ERROR", "no type suffix"),
    # A branch for several cases (#250): each case names its type, and none is bound.
    ("match-several-cases-bare-name", "enum Day:\n    Sat\n    Sun\nfunc f(d: Day) -> Int:\n    match d:\n"
     "        case Day.Sat, Sun:\n            return 1\n", "SPR-MATCH-UNKNOWN-CASE", "Write 'Day.Sun'"),
    ("match-several-cases-enum-binder", "enum Day:\n    Sat\n    Sun\nfunc f(d: Day) -> Int:\n    match d:\n"
     "        case Day.Sat, Day.Sun as day:\n            return 1\n", "SPR-MATCH-SHARED-BINDER", "nothing to bind"),
    ("match-several-cases-variant-binder", "variant Shape:\n    Circle(radius: Int)\n    Square(side: Int)\n"
     "func f(s: Shape) -> Int:\n    match s:\n        case Shape.Circle, Shape.Square as found:\n"
     "            return found.radius\n", "SPR-MATCH-SHARED-BINDER", "a branch of its own"),
    ("angle-generics", "let xs: List<Int> = [1]\n", "SPR-SYNTAX-ERROR", "List[Int]"),
    ("angle-generics-parameter", "func f(xs: Map<String, Int>) -> Int:\n    return 1\n", "SPR-SYNTAX-ERROR", "square brackets"),
    ("braces", "if true {\n    print(1)\n}\n", "SPR-SYNTAX-ERROR", "not wrapped in braces"),
    ("missing-result-type", "func main():\n    print(1)\n", "SPR-SYNTAX-ERROR", "'func main() -> Unit:'"),
    ("missing-result-type-with-parameters", "func f(a: Int, b: String):\n    print(a)\n", "SPR-SYNTAX-ERROR",
     "'func f(a: Int, b: String) -> Unit:'"),
    ("undeclared-throw", "import \"@std/process.spr\" as process\nfunc main() -> Unit:\n    for line in process.read_lines():\n"
     "        print(line)\nmain()\n", "SPR-FLOW-THROWS", "'func main() -> Unit throws Error:'"),
    ("semicolon", "let x = 1;\n", "SPR-LEX-CHAR", "line break"),
    ("double-ampersand", "if true && false:\n    print(1)\n", "SPR-LEX-CHAR", "'and'"),
    ("double-bar", "if true || false:\n    print(1)\n", "SPR-LEX-CHAR", "'or'"),
    ("bang", "if !true:\n    print(1)\n", "SPR-LEX-CHAR", "'not'"),
    ("interpolation", "let n = 1\nprint($\"{n}\")\n", "SPR-LEX-CHAR", "interpolation"),
    ("f-string", "let name = \"Ada\"\nprint(f\"hello {name}\")\n", "SPR-SYNTAX-ERROR", "f-strings"),
    ("format-method", "let name = \"Ada\"\nprint(\"hello {}\".format(name))\n", "SPR-NAME-UNRESOLVED", "format strings"),
    ("lines-method", "let s = \"a\"\nprint(s.lines())\n", "SPR-NAME-UNRESOLVED", "text.lines(value)"),
    # A list has a few methods of its own; the other operations are functions of @std/lists.spr,
    # and a method call by another language's name is told which one (#261).
    ("map-entries", "let m: Map[String, Int] = {\"a\": 1}\nfor e in m.entries():\n    print(e)\n",
     "SPR-NAME-UNRESOLVED", "Write maps.entries(map) after 'import \"@std/maps.spr\" as maps'"),
    ("map-get-or-default", "let m: Map[String, Int] = {\"a\": 1}\nprint(m.getOrDefault(\"b\", 0))\n",
     "SPR-NAME-UNRESOLVED", "maps.get_or(map, key, fallback)"),
    ("map-get-or-put", "let m: MutableMap[String, Int] = {}\nprint(m.getOrPut(\"b\", fn() => 0))\n",
     "SPR-NAME-UNRESOLVED", "maps.get_or_put(map, key, make)"),
    ("list-find", "let xs = [1, 2]\nprint(xs.find(fn(x: Int) => x > 1))\n", "SPR-NAME-UNRESOLVED",
     "Write lists.find(items, accept) after 'import \"@std/lists.spr\" as lists'"),
    ("list-first", "let xs = [1, 2]\nprint(xs.first())\n", "SPR-NAME-UNRESOLVED", "lists.first(items)"),
    ("map-row-parameter", "let rows: List[List[String]] = [1].map(fn(n: String) => [n])\n",
     "SPR-TYPE-MISMATCH", "Declare the parameter as Int"),
    ("list-flat-map", "let xs = [1, 2]\nprint(xs.flatMap(fn(x: Int) => [x, x]))\n", "SPR-NAME-UNRESOLVED",
     "lists.flat_map(items, transform)"),
    ("list-sort-by", "let xs: List[String] = [\"b\", \"a\"]\nprint(xs.sortBy(fn(x: String) => x.length()))\n",
     "SPR-NAME-UNRESOLVED", "lists.sort_by(items, key)"),
    ("list-reduce", "let xs = [1, 2]\nprint(xs.reduce(fn(a: Int, b: Int) => a + b))\n", "SPR-NAME-UNRESOLVED",
     "lists.fold(items, initial, step)"),
    ("list-map-not-null", "let xs = [\"1\", \"x\"]\nprint(xs.mapNotNull(fn(x: String) => x.toIntOrNull()))\n",
     "SPR-NAME-UNRESOLVED", "lists.filter_map(items, transform)"),
    ("one-line-class-body", "class Pair(first: Int, second: Int):\n    func sum() -> Int:\n        return first + second\n",
     "SPR-SYNTAX-ERROR", "one-line class"),
    ("one-line-class-var", "class Pair(var first: Int, second: Int)\n", "SPR-SYNTAX-ERROR", "immutable fields only"),
    ("read-line", "let line = readLine()\n", "SPR-NAME-UNRESOLVED", "@std/process.spr"),
    ("std-module-without-import", "let text = files.read_utf8(\"x.txt\")\n", "SPR-NAME-UNRESOLVED",
     "import \"@std/files.spr\" as files"),
    ("positional-constructor", "class P:\n    let x: Int\n    let y: Int\nlet p = P(1, 2)\n",
     "SPR-CALL-NAMED-REQUIRED", "P(x=1, y=2)"),
    ("generic-without-type-arguments", "import \"@std/lists.spr\" as lists\nprint(lists.first([]))\n",
     "SPR-TYPE-GENERIC-ARGS-REQUIRED", "lists.first[Type](...)"),
    ("generic-without-implied-type", "generic T:\n    func make() -> List[T]:\n        return []\nprint(make())\n",
     "SPR-TYPE-GENERIC-ARGS-REQUIRED", "make[Type](...)"),
    # The explicit form a hint writes is spelled as the module writes types: through an
    # import alias, a Java class by its alias, a variant case as its variant.
    ("generic-hint-module-type", "import \"@std/lists.spr\" as lists\ngeneric T, U:\n    func g(a: T, b: List[U]) -> Int:\n"
     "        return b.size()\nprint(g(lists.Pair(first=1, second=\"x\"), []))\n",
     "SPR-TYPE-GENERIC-ARGS-REQUIRED", "g[lists.Pair[Int, String], Type](...)"),
    # Contract classes hold three lines for the 0.8 language: never generic, a type and
    # never a bound, no default methods; and there is no downcast, no type test, no
    # retroactive and no structural conformance.
    ("generic-contract", "generic T:\n    class Repository:\n        func find(id: Int) -> T?\nprint(1)\n",
     "SPR-CLASS-ABSTRACT", "one non-generic contract per element type"),
    ("generic-class-conform", "class Sink:\n    func write(line: String) -> Unit\ngeneric T:\n    class Box:\n"
     "        let value: T\n        func write(line: String) -> Unit:\n            print(line)\nconform Box to Sink\n",
     "SPR-CONFORM-SOURCE", "one non-generic class per element type"),
    ("contract-as-bound", "class Sink:\n    func write(line: String) -> Unit\ngeneric T:\n"
     "    func drain(sink: T) -> Unit:\n        requires T: Sink\n        print(1)\nprint(1)\n",
     "SPR-GENERIC-CONSTRAINT", "Take 'Sink' as the parameter type"),
    ("class-as-bound", "class Console:\n    func write(line: String) -> Unit:\n        print(line)\ngeneric T:\n"
     "    func drain(sink: T) -> Unit:\n        requires T: Console\n        print(1)\nprint(1)\n",
     "SPR-GENERIC-CONSTRAINT", "closed set Equatable and Comparable"),
    ("contract-default-method", "class Sink:\n    func write(line: String) -> Unit\n"
     "    func write_all(lines: List[String]) -> Unit:\n        for line in lines:\n            write(line)\nprint(1)\n",
     "SPR-CLASS-ABSTRACT", "module function that takes the contract"),
    ("contract-with-field", "class Sink:\n    let name: String\n    func write(line: String) -> Unit\nprint(1)\n",
     "SPR-CLASS-ABSTRACT", "Move the fields into the classes that conform"),
    ("contract-downcast", CONTRACT_PAIR + "func use(sink: Sink) -> Unit:\n    let back: Console = sink\n    back.write(\"x\")\nprint(1)\n",
     "SPR-TYPE-ASSIGN", "no downcast and no type test"),
    ("contract-type-test", CONTRACT_PAIR + "func use(sink: Sink) -> Unit:\n    match sink:\n        case Console as console:\n"
     "            console.write(\"x\")\nprint(1)\n", "SPR-MATCH-UNKNOWN-CASE", "A closed set of types is a variant"),
    ("contract-match-scrutinee", CONTRACT_PAIR + "func use(sink: Sink) -> Unit:\n    match sink:\n        case Sink.Console as console:\n"
     "            console.write(\"x\")\nprint(1)\n", "SPR-MATCH-SCRUTINEE", "A closed set of types is a variant"),
    ("contract-structural", "class Sink:\n    func write(line: String) -> Unit\nclass Console:\n"
     "    func write(line: String) -> Unit:\n        print(line)\nfunc use(sink: Sink) -> Unit:\n    sink.write(\"x\")\nuse(Console())\n",
     "SPR-TYPE-MISMATCH", "declare 'conform Console to Sink'"),
    ("contract-conforms-to-contract", "class Flushable:\n    func flush() -> Int\nclass Sink:\n    func write(line: String) -> Unit\n"
     "    func flush() -> Int\nconform Sink to Flushable\nprint(1)\n", "SPR-CONFORM-SOURCE", "Conform each implementing class"),
    ("retroactive-conform-imported-name", {"case.spr": "import \"helper.spr\" as helper\nconform helper.Console to helper.Sink\nprint(1)\n",
     "helper.spr": CONTRACT_PAIR}, "SPR-SYNTAX-ERROR", "no retroactive conformance"),
    ("retroactive-conform-foreign-class", {"case.spr": "import \"helper.spr\" as helper\nconform Console to helper.Sink\nprint(1)\n",
     "helper.spr": CONTRACT_PAIR}, "SPR-CONFORM-SOURCE", "no retroactive conformance"),
    ("generic-hint-java-type", "import java.util.ArrayList as ArrayList\ngeneric T, U:\n    func g(a: T, b: List[U]) -> Int:\n"
     "        return b.size()\nlet names = ArrayList[String]()\nprint(g(names, []))\n",
     "SPR-TYPE-GENERIC-ARGS-REQUIRED", "g[ArrayList[String], Type](...)"),
    ("generic-hint-case-type", "generic T:\n    variant Option:\n        Some:\n            value: T\n        None:\n"
     "generic T, U:\n    func g(a: List[T], b: List[U]) -> Int:\n        return b.size()\n"
     "let some = [Option.Some(value=1)]\nprint(g(some.toList(), []))\n",
     "SPR-TYPE-GENERIC-ARGS-REQUIRED", "g[Option[Int], Type](...)"),
    # An argument of the wrong shape or a Unit result is reported as such, not as a missing
    # type argument; a mismatch says where the inferred type came from.
    ("generic-argument-shape", "import \"@std/lists.spr\" as lists\nclass Order:\n    let cents: Int\n"
     "let orders: List[Order] = [Order(cents=1)]\nlet s = lists.sort_by(orders, fn(x: Order, y: Order) => x.cents)\n",
     "SPR-TYPE-MISMATCH", "Type mismatch in lambda"),
    ("generic-unit-result", "import \"@std/test.spr\" as test\nfunc fail() -> Unit throws Error:\n    throw Error(\"x\")\n"
     "test.check_error(\"unit\", fn() => fail())\n",
     "SPR-TYPE-UNIT", "cannot give T of 'test.check_error' a type"),
    ("generic-inferred-source", "generic T:\n    func both(a: T, b: T) -> List[T]:\n        return [a, b]\n"
     "print(both(null, \"x\"))\n",
     "SPR-TYPE-NULL", "T is String, from argument 2"),
    ("input", "let line = input()\n", "SPR-NAME-UNRESOLVED", "process.read_lines()"),
    ("println", "println(1)\n", "SPR-NAME-UNRESOLVED", "print(value)"),
    ("int-call", "let n = int(\"3\")\n", "SPR-NAME-UNRESOLVED", "toIntOrNull()"),
    ("str-call", "let s = str(3)\n", "SPR-NAME-UNRESOLVED", "toString()"),
    ("len-call", "print(len(\"ab\"))\n", "SPR-NAME-UNRESOLVED", "length()"),
    ("python-true", "let b = True\n", "SPR-NAME-UNRESOLVED", "lowercase"),
    ("python-none", "let b = None\n", "SPR-NAME-UNRESOLVED", "null"),
    ("self", "class A:\n    let x: Int = 1\n    func f() -> Int:\n        return self.x\n", "SPR-NAME-UNRESOLVED", "no self or this"),
    ("java-lang-without-import", "let m = Math.max(1, 2)\n", "SPR-NAME-UNRESOLVED", "import java.lang.Math as Math"),
    ("scanner", "let s = Scanner(1)\n", "SPR-NAME-UNRESOLVED", "@std/process.spr"),
    ("str-type", "let s: str = \"a\"\n", "SPR-NAME-UNRESOLVED", "Sprig spells this type String"),
    ("int-type", "func f(n: int) -> Int:\n    return n\n", "SPR-NAME-UNRESOLVED", "Sprig spells this type Int"),
    ("boolean-type", "let b: boolean = true\n", "SPR-NAME-UNRESOLVED", "Sprig spells this type Bool"),
    ("void-type", "func f() -> void:\n    print(1)\n", "SPR-NAME-UNRESOLVED", "Sprig spells this type Unit"),
    ("list-length", "let xs = [1, 2]\nprint(xs.length())\n", "SPR-NAME-UNRESOLVED", "items.size()"),
    ("string-size", "print(\"ab\".size())\n", "SPR-NAME-UNRESOLVED", "value.length()"),
    ("list-add", "let xs: MutableList[Int] = []\nxs.add(1)\n", "SPR-NAME-UNRESOLVED", "append"),
    ("unknown-string-method", "print(\"ab\".shout())\n", "SPR-NAME-UNRESOLVED", "String methods: length"),
    ("unknown-std-module", "import \"@std/io.spr\" as io\nprint(1)\n", "SPR-DEP-NOT-FOUND", "@std/process.spr"),
    ("java-class-main", "public class Main {\n    public static void main(String[] args) {\n    }\n}\n", "SPR-SYNTAX-ERROR", "no class Main"),
    ("python-def", "def main():\n    print(1)\n", "SPR-SYNTAX-ERROR", "declared with func"),
    ("javascript-function", "function f() {\n}\n", "SPR-SYNTAX-ERROR", "declared with func"),
    ("const", "const x = 1\n", "SPR-SYNTAX-ERROR", "let (cannot be reassigned)"),
    ("catch-underscore", "try:\n    print(1)\ncatch _:\n    pass\n", "SPR-SYNTAX-ERROR", "catch problem: Error:"),
    ("catch-java", "try:\n    print(1)\ncatch (e: Error):\n    pass\n", "SPR-SYNTAX-ERROR", "catch problem: Error:"),
    ("catch-as", "try:\n    print(1)\ncatch Error as e:\n    pass\n", "SPR-SYNTAX-ERROR", "catch problem: Error:"),
    ("python-except", "try:\n    print(1)\nexcept Exception as e:\n    pass\n", "SPR-SYNTAX-ERROR", "catch problem: Error:"),
    ("slash-comment", "// note\nprint(1)\n", "SPR-SYNTAX-ERROR", "Comments start with '#'"),
    ("block-comment", "/* note */\nprint(1)\n", "SPR-SYNTAX-ERROR", "Comments start with '#'"),
    ("c-style-if", "let s = \"ab\"\nif (s.length() < 3) print(s)\n", "SPR-SYNTAX-ERROR", "header ends with ':'"),
    ("one-line-if", "func f() -> Bool:\n    if true: return false\n    return true\n", "SPR-SYNTAX-ERROR", "no one-line if"),
    ("dot-dot-range", "for i in 0..3:\n    print(i)\n", "SPR-SYNTAX-ERROR", "range(start, stop)"),
    # A parameter without its type, the way most languages write a lambda.
    ("lambda-parameter-type", "let twice = fn(n) => n * 2\n", "SPR-TYPE-LAMBDA-PARAMETER",
     "Cannot infer the type of lambda parameter 'n' Write 'n: Type'"),
    ("lambda-later-parameter-type", "let add = fn(a: Int, b) => a + b\n", "SPR-TYPE-LAMBDA-PARAMETER", "Write 'b: Type'"),
    ("function-parameter-type", "func add(a, b) -> Int:\n    return a + b\n", "SPR-SYNTAX-ERROR",
     "Parameters have explicit types; write 'a: Type' Replace Type with the type of a, as in "
     "'func add(a: Int, b: Int) -> Int:'"),
    ("method-parameter-type", "class P:\n    func scale(k) -> Int:\n        return k\n", "SPR-SYNTAX-ERROR",
     "write 'k: Type'"),
    ("python-conditional-expression", "let n = 3\nlet size = \"big\" if n > 9 else \"small\"\n", "SPR-SYNTAX-ERROR",
     "if expression"),
    ("c-conditional-operator", "let n = 3\nlet size = n > 9 ? \"big\" : \"small\"\n", "SPR-SYNTAX-ERROR", "if expression"),
    ("if-expression-without-else", "let n = 3\nlet size = if n > 9:\n    \"big\"\nprint(size)\n", "SPR-SYNTAX-ERROR",
     "needs an else branch"),
    ("match-case-guard", "variant Shape:\n    Circle(radius: Float)\n    Square(side: Float)\nlet s = Shape.Square(side=1.0)\n"
     "match s:\n    case Shape.Circle as c if c.radius > 1.0:\n        print(1)\n    case Shape.Circle:\n        print(2)\n"
     "    case Shape.Square:\n        print(3)\n", "SPR-SYNTAX-ERROR", "inside the case's body"),
    ("for-filter", "let items = [1, -2, 3]\nfor x in items if x > 0:\n    print(x)\n", "SPR-SYNTAX-ERROR",
     "inside the loop body"),
    ("if-after-block-header", "let n = 3\nwhile n > 5: if n > 0:\n    print(n)\n", "SPR-SYNTAX-ERROR",
     "no one-line if or loop"),
    ("assignment-in-condition", "var line = \"a\"\nwhile (line = \"b\"):\n    print(1)\n", "SPR-SYNTAX-ERROR", "Compare with '=='"),
    ("unexpected-indent", "let x = 1\n    let y = 2\nprint(x)\n", "SPR-SYNTAX-ERROR",
     "Unexpected indentation: this line is indented but the previous line does not open a block"),
    ("missing-else-body", "func f(n: Int) -> Int:\n    if n > 0:\n        return 1\n    else:\n    return 2\nprint(f(1))\n",
     "SPR-SYNTAX-ERROR", "Expected an indented block after 'else:'"),
    ("unterminated-string", 'let s = "abc\nprint(s)\n', "SPR-LEX-STRING", "Unterminated string literal"),
    ("bad-block-opening", 'let s = """abc\nprint(s)\n', "SPR-LEX-STRING", "must be followed by a newline"),
    ("unterminated-triple-string", 'let s = """\nabc\n', "SPR-LEX-STRING", "Unterminated text block"),
    ("field-without-type", "class Box:\n    let count = 0\nprint(Box().count)\n",
     "SPR-SYNTAX-ERROR", "Fields have explicit types"),
    ("nullable-task-result", "import \"@std/concurrent.spr\" as concurrent\nfunc maybe() -> Int?:\n    return null\n"
     "func body(s: concurrent.Scope) -> Int? throws Error:\n    return concurrent.spawn(s, fn() => maybe()).await()\n"
     "print(concurrent.scope(body))\n", "SPR-TYPE-MISMATCH", "T cannot be Int? here: a written [Int?] is rejected as well."),
    # Each numeric conversion has one spelling; the others name it.
    ("int-has-no-tofloat", "let n = 3\nprint(n.toFloat())\n", "SPR-NAME-UNRESOLVED", "value.toFloatExact()"),
    ("float-has-no-toint", "let x = 2.5\nprint(x.toInt())\n", "SPR-NAME-UNRESOLVED", "value.toIntExact()"),
    ("decimal-has-no-fromint", "print(Decimal.fromInt(3))\n", "SPR-NAME-UNRESOLVED", "value.toDecimal()"),
    ("int-has-no-parse", "print(Int.parse(\"12\"))\n", "SPR-NAME-UNRESOLVED", "text.toInt()"),
    ("decimal-int-mix", "let price = Decimal.parse(\"1.50\")\nprint(price * 3)\n", "SPR-NUM-MIXED", "3.toDecimal()"),
    ("int32-mix-widens-exactly", "let a: Int32 = 3\nlet f = 1.5\nprint(f * a)\n", "SPR-NUM-MIXED", "a.toFloat()."),
    ("float-int-mix", "let count = 2\nlet total = 3.0\nprint(total / count)\n", "SPR-NUM-MIXED", "count.toFloatExact()"),
    ("int-division", "let sum = 1\nlet count = 2\nlet average: Float = sum / count\n", "SPR-NUM-DIVISION",
     "sum.toFloatExact() / count.toFloatExact()"),
    ("nullable-operand", "let n = \"3\".toIntOrNull()\nprint(n + 1)\n", "SPR-TYPE-NULLABLE", "check it first with 'if n != null:'"),
    ("nullable-ordering", "let n = \"3\".toIntOrNull()\nif n > 2:\n    print(1)\n", "SPR-TYPE-OPERAND", "'if n != null:'"),
    # A module-level var and a field never narrow; a local var narrows until its next
    # assignment, and the hint says what ended a check that was made (#251).
    ("nullable-var", "var v = \"3\".toIntOrNull()\nprint(v + 1)\n", "SPR-TYPE-NULLABLE",
     "v is a module-level var, which any function can assign, so it never narrows"),
    ("nullable-var-field", "class Box:\n    var word: String? = null\n    func size() -> Int:\n"
     "        if word != null:\n            return word.length()\n        return 0\n", "SPR-TYPE-NULLABLE",
     "word is a var field, which any method can assign, so it never narrows"),
    ("nullable-local-var-unchecked", "func f() -> Int:\n    var v = \"3\".toIntOrNull()\n    return v + 1\n",
     "SPR-TYPE-NULLABLE", "Check it first with 'if v != null:'; the check holds until v is assigned again."),
    ("nullable-local-var-assigned-since", "func f(s: String?) -> Int:\n    var w = s\n    if w == null:\n"
     "        return 0\n    w = s\n    return w.length()\n", "SPR-TYPE-NULLABLE",
     "w was checked, but it is assigned after the check"),
    ("nullable-local-var-loop", "func f(s: String?) -> Int:\n    var w = s\n    var n = 0\n    if w == null:\n"
     "        return 0\n    for i in range(2):\n        n += w.length()\n        w = null\n    return n\n",
     "SPR-TYPE-NULLABLE", "w was checked, but the loop assigns it"),
    ("nullable-local-var-try", "func g() -> Unit throws Error:\n    throw Error(\"x\")\nfunc f(s: String?) -> Int:\n"
     "    var w = s\n    if w == null:\n        return 0\n    try:\n        w = null\n        g()\n"
     "    catch e: Error:\n        return w.length()\n    return 1\n", "SPR-TYPE-NULLABLE",
     "w was checked, but the try block assigns it"),
    ("nullable-local-var-argument", "func use(text: String) -> Int:\n    return text.length()\n"
     "func f(s: String?) -> Int:\n    var w = s\n    return use(w)\n", "SPR-TYPE-NULLABLE",
     "Check it first with 'if w != null:'"),
    ("nullable-var-in-while-element", "import \"@std/concurrent.spr\" as concurrent\n"
     "let words = concurrent.channel[String](4)\nwords.send(\"a\")\nwords.close()\n"
     "let seen: MutableList[String] = []\nvar next = words.receive()\nwhile next != null:\n"
     "    seen.append(next)\n    next = words.receive()\n",
     "SPR-TYPE-NULLABLE", "next is a module-level var, which any function can assign, so it never narrows: "
     "copy it into a let (let current = next)"),
    ("module-member", "import \"@std/text.spr\" as text\nprint(text.format(\"a\"))\n", "SPR-NAME-UNRESOLVED",
     "Module 'text' has: join"),
    ("read-only-list", "let words: MutableList[String] = \"a b\".split(\" \")\n", "SPR-TYPE-ASSIGN", "toMutableList()"),
    ("star-import", "import java.io.*\nprint(1)\n", "SPR-SYNTAX-ERROR", "one at a time"),
    ("int-conversion", "let n = Int(\"3\")\n", "SPR-TYPE-NOT-CALLABLE", "toIntOrNull()"),
    ("string-conversion", "let s = String(3)\n", "SPR-TYPE-NOT-CALLABLE", "toString()"),
    ("java-result-join", "import java.time.LocalDate as LocalDate\n\nprint(\"year \" + LocalDate.of(2024, 1, 2))\n",
     "SPR-TYPE-NULLABLE", "a check narrows a name, not a call, a field or an index: write 'let value = "),
    ("nullable-var-compound-join", "var s: String? = \"a\"\ns += \"b\"\n", "SPR-TYPE-NULLABLE", "s may be null"),
    ("nullable-join", "let n = \"x\".toIntOrNull()\nprint(\"n=\" + n)\n", "SPR-TYPE-NULLABLE",
     "check it first with 'if n != null:'"),
    ("nullable-index-join", "let m: Map[String, Int] = {\"k\": 1}\nprint(\"k=\" + m[\"k\"])\n", "SPR-TYPE-NULLABLE",
     "write 'let value = m[\"k\"]'"),
]

# Ordinary syntax errors keep the parser's own message: the targeted hints do not misfire.
UNTARGETED = [
    ("incomplete-initializer", "let x = 1 +\nprint(x)\n", "needs an initial value"),
    ("missing-colon", "if true\n    print(1)\n", "elif"),
    ("safe-call-is-not-a-conditional", "let s: String? = \"a\"\nif s?.length() == 1:\n    print(1)\n", "if expression"),
    # An 'if' only starts an if expression where an expression is expected, and the
    # Python hint needs an 'else' later on the line.
    ("else-colon-if", "let n = 3\nif n > 1:\n    print(1)\nelse: if n > 0:\n    print(2)\n", "if expression"),
    ("if-as-class-name", "class if Counter:\n    var ticks: Int = 0\n", "if-expression"),
    ("if-as-binding-name", "let if box: Int = 1\n", "if expression"),
    ("statement-modifier-without-else", "let n = 3\nprint(n) if n > 2\n", "value if condition else other"),
    # A map entry without its colon also stops at a name before ',' that wants ':'.
    ("map-entry-without-colon", "let k = \"x\"\nlet m = {\"a\": 1, k, \"b\": 2}\n", "Parameters have explicit types"),
]

# Programs that must keep compiling without any diagnostic: the hints never fire on valid code.
VALID = [
    ("comparison", "let a = 1\nlet b = 2\nprint(a < b)\n"),
    # An Int-returning comparator narrows to int with a run-time range check.
    ("comparator-returns-int", "import java.util.ArrayList\n\nlet words = ArrayList[String]()\n"
     "words.sort(fn(a: String, b: String) => a.length() - b.length())\n"),
    ("map-literal", "let m: Map[String, Int] = {\"a\": 1}\nprint(m[\"a\"])\n"),
    ("elif", "let n = 2\nif n == 1:\n    print(1)\nelif n == 2:\n    print(2)\nelse:\n    print(3)\n"),
    ("not-equal", "print(1 != 2)\n"),
    ("main-called", "func main() -> Unit:\n    print(\"hi\")\n\nmain()\n"),
    ("inferred-type-arguments", "import \"@std/lists.spr\" as lists\nprint(lists.sorted([3, 1, 2]))\n"),
    ("if-expression", "let n = 3\nlet size = if n > 9:\n    \"big\"\nelse:\n    \"small\"\nprint(size)\n"),
]


def check(name, ok, detail=""):
    global COUNT
    COUNT += 1
    print(("pass " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(f"{name}: {detail}")


def run(*args, cwd, stdin=None):
    return subprocess.run([str(SPRIG), *map(str, args)], cwd=cwd, input=stdin,
                          text=True, capture_output=True)


def main():
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        # Each case gets an isolated import root. Only independent checks share
        # the test JVM. Stdin, actual runs and launcher behavior still use the CLI.
        paths = []
        for i, (_, source, *_) in enumerate([*CASES, *UNTARGETED]):
            folder = work / f"hint{i}"
            folder.mkdir()
            for file, text in (source if isinstance(source, dict) else {"case.spr": source}).items():
                (folder / file).write_text(text, encoding="utf-8")
            paths.append(folder / "case.spr")
        results = check_many(paths, timeout=60)
        for (name, source, code, expected), result in zip(CASES, results[:len(CASES)], strict=True):
            diagnostics = json_output(result)["diagnostics"]
            first = diagnostics[0] if diagnostics else {}
            text = (first.get("message") or "") + " " + (first.get("hint") or "")
            check("hint-" + name, result.returncode == 1 and first.get("code") == code and expected in text,
                  json.dumps(first))
        # The cookbook's "before" programs are the documentation's own snippets. Each
        # diagnostic keeps its hint (a Java call without one gets the command that
        # lists the signatures) and carries the recipe's page as `example`.
        cookbook = "https://colinhouse.github.io/Sprig/en/guide/java-interop-cookbook#"
        cookbook_hints = {
            "nullable": ("SPR-TYPE-NULLABLE", "Bind the receiver to a let and check it with 'if value != null:' before using 'length'.", None),
            "exceptions": ("SPR-FLOW-THROWS", "Declare it on 'parse_uri' by changing its header to 'func parse_uri(text: String) -> URI throws URISyntaxException:', and its callers then handle or declare it too (top-level statements need neither), or handle it where it happens: 'try:' around the call, then 'catch problem: URISyntaxException:' with what to do instead. Sprig keeps recoverable errors explicit; there is no implicit propagation.", None),
            "collections": ("SPR-JVM-MEMBER", "Run sprig api java.util.Collections --member sort to see the signatures this call can match.", "collections"),
            "callbacks": ("SPR-TYPE-CALLABLE-THROWS", "Handle the error inside a named function and pass a lambda that calls it.", "callbacks"),
            "overloads": ("SPR-JVM-MEMBER", "Run sprig api java.lang.StringBuilder --member '<init>' to see the signatures this call can match.", "overloads"),
        }
        for recipe, (code, hint, anchor) in cookbook_hints.items():
            source = ROOT / "website" / "snippets" / "interop" / (recipe + "_bad.spr")
            result = run("check", source, "--json", cwd=work)
            diagnostic = json_output(result)["diagnostics"][0]
            check("cookbook-hint-" + recipe,
                  result.returncode == 1 and diagnostic["code"] == code and diagnostic.get("hint") == hint
                  and diagnostic.get("example") == (cookbook + anchor if anchor else None), diagnostic)
            # In text the page is one line of its own under the hint (a diagnostic
            # that was checked twice used to print the link twice).
            text = run("check", source, cwd=work).stderr
            check("cookbook-text-" + recipe,
                  text.count("java-interop-cookbook") == (1 if anchor else 0)
                  and ("\n  example: " + cookbook + anchor + "\n" in text if anchor else "example:" not in text),
                  text)
        jvm_help = json_output(run("help", "jvm", "--json", cwd=work))
        check("cookbook-help-link", "java-interop-cookbook" in " ".join(jvm_help["rules"]), jvm_help)
        strings_help = json_output(run("help", "strings", "--json", cwd=work))
        check("string-building-help", any(rule.startswith("text += part in a loop is linear for a function's local var")
                                          for rule in strings_help["rules"]), strings_help)

        for (name, source, wrong), result in zip(UNTARGETED, results[len(CASES):], strict=True):
            diagnostics = json_output(result)["diagnostics"]
            text = " ".join((d.get("message") or "") + " " + (d.get("hint") or "") for d in diagnostics)
            check("no-misfire-" + name, result.returncode == 1 and diagnostics and wrong not in text, text)
        for name, source in VALID:
            (work / "case.spr").write_text(source, encoding="utf-8")
            result = run("run", "case.spr", "--json", cwd=work)
            data = json_output(result)
            check("valid-" + name, result.returncode == 0 and not data["diagnostics"] and "note" not in data,
                  result.stdout)

        # suggestedEdits carry the hint's mechanical rewrite; applying it makes the
        # program check cleanly (or move on to its next, unrelated diagnostic).
        def apply_edit(source, edit):
            lines = source.split("\n")
            start, end = edit["range"]["start"], edit["range"]["end"]
            before = "\n".join(lines[:start["line"]] + [lines[start["line"]][:start["character"]]])
            after = "\n".join([lines[end["line"]][end["character"]:]] + lines[end["line"] + 1:])
            return before + edit["newText"] + after

        colors = "enum C:\n    Red\n    Green\n    Blue\nlet c = C.Red\n"
        EDITS = [
            ("match-enum", colors + 'match c:\n    case C.Red:\n        print("🌱")  # keep\nprint(2)\n',
             "SPR-MATCH-NONEXHAUSTIVE",
             '\n    case C.Green:\n        assert(false, "not handled: C.Green")'
             '\n    case C.Blue:\n        assert(false, "not handled: C.Blue")', 0),
            ("match-variant", 'variant Shape:\n    Dot\n    Line(width: Int)\n    Square(size: Int)\n'
             'func draw(s: Shape) -> Unit:\n    match s:\n        case Shape.Dot:\n            pass',
             "SPR-MATCH-NONEXHAUSTIVE",
             '\n        case Shape.Line:\n            assert(false, "not handled: Shape.Line")'
             '\n        case Shape.Square:\n            assert(false, "not handled: Shape.Square")', 0),
            ("match-crlf", (colors + "match c:\n    case C.Green, C.Red:\n        pass\n").replace("\n", "\r\n"),
             "SPR-MATCH-NONEXHAUSTIVE", '\r\n    case C.Blue:\r\n        assert(false, "not handled: C.Blue")', 0),
            ("match-nested", colors + "if true:\n    match c:\n        case C.Green, C.Red:\n"
             "            if true:\n                pass\n    print(1)\n",
             "SPR-MATCH-NONEXHAUSTIVE", '\n        case C.Blue:\n            assert(false, "not handled: C.Blue")', 0),
            ("std-import", 'let text = files.read_utf8("x.txt")\nprint(text.length())\n', "SPR-NAME-UNRESOLVED",
             'import "@std/files.spr" as files\n', None),
            ("throws-on-header", 'import "@std/process.spr" as process\nfunc count() -> Int:\n'
             '    return process.read_lines().size()\nprint(count())\n', "SPR-FLOW-THROWS", " throws Error", 0),
            ("throws-added-to-list", 'import java.io.IOException as IOException\nfunc fail() -> Unit throws IOException:\n'
             '    throw IOException("x")\nfunc parse(text: String) -> Int throws Error:\n    throw Error(text)\n'
             'func wrap(text: String) -> Int throws IOException:\n    fail()\n    return parse(text)\nprint(wrap("1"))\n',
             "SPR-FLOW-THROWS", ", Error", 0),
            ("named-constructor", "class P:\n    let x: Int\n    let y: Int\nlet p = P(1, 2 + 3)\nprint(p.y)\n",
             "SPR-CALL-NAMED-REQUIRED", "x=1, y=2 + 3", 0),
            # The arguments are quoted from the source after characters outside the BMP.
            ("named-constructor-after-emoji", 'class P:\n    let x: Int\n    let y: Int\n'
             'let total = "😀😀".length() + P(1, 2).x\nprint(total)\n', "SPR-CALL-NAMED-REQUIRED", "x=1, y=2", 0),
            ("elif", "let x = 3\nif x > 5:\n    print(1)\nelse if x > 1:\n    print(2)\n", "SPR-SYNTAX-ERROR", "elif", 0),
        ]
        (work / "case.spr").write_text(colors + "let value = match c:\n    case C.Red:\n        1\n", encoding="utf-8")
        unmatched = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
        check("match-expression-no-edit", len(unmatched) == 2 and all(
            d["code"] == "SPR-MATCH-NONEXHAUSTIVE" and not d["suggestedEdits"] for d in unmatched), unmatched)
        for name, source, code, new_text, expected_exit in EDITS:
            # Keep both the explicit CRLF fixture and the LF fixtures byte-for-byte.
            (work / "case.spr").write_text(source, encoding="utf-8", newline="")
            diagnostics = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
            first = diagnostics[0] if diagnostics else {}
            if name.startswith("match-"):
                check("one-edit-" + name, sum(len(d.get("suggestedEdits", [])) for d in diagnostics) == 1, diagnostics)
            edits = first.get("suggestedEdits") or []
            ok = first.get("code") == code and len(edits) == 1 and edits[0]["newText"] == new_text \
                and edits[0].get("description")
            check("edit-" + name, ok, json.dumps(first))
            if not ok:
                continue
            (work / "case.spr").write_text(apply_edit(source, edits[0]), encoding="utf-8", newline="")
            again = run("check", "case.spr", "--json", cwd=work)
            remaining = json_output(again)["diagnostics"]
            if expected_exit is None:
                # The import is right; what remains is the missing throws declaration of the caller.
                check("edit-applied-" + name, all(d["code"] != code for d in remaining), again.stdout)
            else:
                check("edit-applied-" + name, again.returncode == expected_exit and not remaining, again.stdout)

        # One diagnostic for a positional constructor call and for a generic call whose type
        # arguments cannot be inferred: the follow-on field and element errors are not reported.
        for name, source, code in (
            ("positional-constructor", "class P:\n    let x: Int\n    let y: Int\nlet p = P(1, 2)\n", "SPR-CALL-NAMED-REQUIRED"),
            ("generic-call", 'import "@std/lists.spr" as lists\nprint(lists.first([]))\n', "SPR-TYPE-GENERIC-ARGS-REQUIRED"),
        ):
            (work / "case.spr").write_text(source, encoding="utf-8")
            diagnostics = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
            check("single-" + name, [d["code"] for d in diagnostics] == [code], json.dumps(diagnostics))

        # After a broken header, the body's INDENT and DEDENT are not reported as new errors.
        (work / "case.spr").write_text("func main():\n    print(1)\n    print(2)\nprint(3)\n", encoding="utf-8")
        data = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
        check("no-layout-cascade", len(data) == 1 and "<INDENT>" not in json.dumps(data), json.dumps(data))

        # Layout failures use Sprig wording and do not cascade into synthetic token names or EOF.
        for name, source, expected in (
            ("unexpected-indent", "let x = 1\n    let y = 2\nprint(x)\n",
             "Unexpected indentation: this line is indented but the previous line does not open a block"),
            ("missing-else-body", "func f(n: Int) -> Int:\n    if n > 0:\n        return 1\n    else:\n    return 2\nprint(f(1))\n",
             "Expected an indented block after 'else:'"),
            ("missing-if-body", "func f(n: Int) -> Int:\n    if n > 0:\n    return 1\n    return 2\nprint(f(1))\n",
             "Expected an indented block after 'if ...:'"),
            ("missing-while-body-at-end", "while true:\n", "Expected an indented block after 'while ...:'"),
        ):
            (work / "case.spr").write_text(source, encoding="utf-8")
            data = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
            rendered = json.dumps(data)
            check("layout-wording-" + name, len(data) == 1 and expected in data[0].get("message", "")
                  and not any(token in rendered for token in ("<INDENT>", "<DEDENT>", "DEDENT", "<EOF>")), rendered)

        # Single-line literals span the malformed line. A block points to its opener.
        bad_open = "The opening quotes of a text block must be followed by a newline"
        for name, source, start_column, end_column, message in (
            ("unterminated-string", 'let s = "abc\nprint(s)\n', 8, 12, "Unterminated string literal"),
            ("bad-block-opening", 'let s = """abc\nprint(s)\n', 8, 11, bad_open),
            ("inline-block", 'print("""abc""")\n', 6, 9, bad_open),
            ("unterminated-triple-string", 'print("""\nabc\n', 6, 9, "Unterminated text block"),
        ):
            (work / "case.spr").write_text(source, encoding="utf-8")
            diagnostics = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
            first = diagnostics[0] if diagnostics else {}
            start = first.get("range", {}).get("start", {})
            end = first.get("range", {}).get("end", {})
            check("unterminated-string-range-" + name,
                  len(diagnostics) == 1 and first.get("code") == "SPR-LEX-STRING"
                  and first.get("message") == message
                  and start == {"line": 0, "character": start_column}
                  and end == {"line": 0, "character": end_column}, json.dumps(diagnostics))

        # Source text quoted in a parser message keeps its spelling: only ANTLR's own
        # layout-token names are replaced, never an identifier that contains one.
        for name, source, quoted in (
            ("identifier-with-indent", "let MAX_INDENT = 4\nprint(1 MAX_INDENT)\n", "'MAX_INDENT'"),
            ("identifier-with-eof", "let readEOF = 4\nlet z = readEOF readEOF\n", "'readEOF'"),
        ):
            (work / "case.spr").write_text(source, encoding="utf-8")
            data = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
            check("layout-wording-keeps-" + name, len(data) == 1 and quoted in data[0].get("message", ""),
                  json.dumps(data))

        # One error per line: ANTLR's follow-on errors on a broken line are not repeated.
        (work / "case.spr").write_text("print(1 2 3 4)\nlet y = = 2\n", encoding="utf-8")
        data = [d for d in json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
                if d["code"] == "SPR-SYNTAX-ERROR"]
        lines = [d["range"]["start"]["line"] for d in data]
        check("one-syntax-error-per-line", sorted(lines) == [0, 1], json.dumps(data))

        # Checked-arithmetic failures at run time say how to handle them.
        (work / "case.spr").write_text("var total = 9223372036854775807\ntotal += 1\n", encoding="utf-8")
        overflow = run("run", "case.spr", cwd=work)
        check("runtime-overflow-hint", overflow.returncode == 1 and "ArithmeticException" in overflow.stderr
              and "9223372036854775807 - value" in overflow.stderr, overflow.stderr)
        (work / "case.spr").write_text("print(2.5.toInt())\n", encoding="utf-8")
        inexact = run("run", "case.spr", cwd=work)
        check("runtime-inexact-int-hint", inexact.returncode == 1 and "toIntTrunc()" in inexact.stderr,
              inexact.stderr)
        numerics = " ".join(json_output(run("help", "numerics", "--json", cwd=work))["rules"])
        check("help-numerics-overflow-and-decimals", "ArithmeticException" in numerics and "text.fixed" in numerics,
              numerics)

        # Text output shows a repeated hint once; JSON keeps it on every diagnostic.
        (work / "case.spr").write_text("let a = 1;\nlet b = 2;\nlet c = 3;\n", encoding="utf-8")
        text = run("check", "case.spr", cwd=work).stderr
        data = json_output(run("check", "case.spr", "--json", cwd=work))["diagnostics"]
        check("repeated-hint-shown-once", text.count("hint: Statements end at the line break") == 1
              and text.count("Invalid character ';'") == 3 and all(d.get("hint") for d in data), text)

        # A program that only declares main runs nothing; the run says why.
        (work / "main.spr").write_text("func main() -> Unit:\n    print(\"hi\")\n", encoding="utf-8")
        text_run = run("run", "main.spr", cwd=work)
        check("uncalled-main-note", text_run.returncode == 0 and text_run.stdout == ""
              and "does not call main" in text_run.stderr, text_run.stderr)
        json_run = json_output(run("run", "main.spr", "--json", cwd=work))
        check("uncalled-main-note-json", "main()" in json_run.get("note", ""), json.dumps(json_run))
        (work / "main.spr").write_text("var total = 0\nfunc main() -> Unit:\n    print(total)\n", encoding="utf-8")
        with_globals = run("run", "main.spr", cwd=work)
        check("uncalled-main-note-with-top-level-variables", "does not call main" in with_globals.stderr,
              with_globals.stderr)

        # The language topic is a complete first program: it compiles and runs on its own.
        language = json_output(run("help", "language", "--json", cwd=work))
        (work / "language.spr").write_text("\n".join(language["syntax"]) + "\n", encoding="utf-8")
        executed = run("run", "language.spr", cwd=work, stdin="25\n-3\nnot a number\n7\n")
        check("help-language-program-runs", executed.returncode == 0 and executed.stdout ==
              "25C is warm\n-3C is freezing\n7C is cool\nreadings: 3\n", executed.stdout + executed.stderr)
        rules = " ".join(language["rules"])
        check("help-language-rules", all(part in rules for part in
              ("elif", "initial value", "main is not called", "@std/process.spr", "no braces",
               "if also chooses a value")), rules)
        check("help-language-builtins", language.get("methods", {}).get("built-in functions") == ["print", "range", "assert"],
              json.dumps(language.get("methods")))

        # Methods come from the checker's own tables: every listed String method type-checks.
        strings = json_output(run("help", "strings", "--json", cwd=work))["methods"]["String"]
        calls = {"length": "length()", "isEmpty": "isEmpty()", "charAt": "charAt(0)", "codeAt": "codeAt(0)",
                 "substring": "substring(0, 1)", "indexOf": "indexOf(\"a\")", "contains": "contains(\"a\")",
                 "startsWith": "startsWith(\"a\")", "endsWith": "endsWith(\"a\")", "compareTo": "compareTo(\"a\")",
                 "toUpperCase": "toUpperCase()",
                 "toLowerCase": "toLowerCase()", "trim": "trim()", "split": "split(\",\")",
                 "replace": "replace(\"a\", \"b\")", "repeat": "repeat(2)", "lastIndexOf": "lastIndexOf(\"a\")", "toInt": "toInt()",
                 "toIntOrNull": "toIntOrNull()", "toFloat": "toFloat()", "toFloatOrNull": "toFloatOrNull()",
                 "toString": "toString()"}
        check("help-strings-lists-every-method", set(strings) == set(calls), str(strings))
        program = "\n".join(f"let v{i} = \"a1\".{calls[name]}" for i, name in enumerate(strings) if name in calls)
        (work / "strings.spr").write_text(program + "\n", encoding="utf-8")
        checked = run("check", "strings.spr", "--json", cwd=work)
        check("help-strings-methods-type-check", checked.returncode == 0, checked.stdout)

        # The modules topic names every bundled module.
        modules = " ".join(json_output(run("help", "modules", "--json", cwd=work))["rules"])
        bundled = sorted(path.stem for path in (ROOT / "std").glob("*.spr"))
        check("help-modules-lists-std", all(name in modules for name in bundled),
              [name for name in bundled if name not in modules])

        # Text help shows each example's source, not only its repository path.
        text_help = run("help", "language", cwd=work).stdout
        check("help-example-inline", "Example (website/snippets/tutorial/hello.spr):" in text_help
              and "print(greet(\"Ada\"))" in text_help, text_help[-400:])
        check("help-index-start-here", "sprig help language" in run("help", cwd=work).stdout)
        unknown = run("help", "process", cwd=work)
        check("help-module-name-points-at-api", unknown.returncode == 2
              and "sprig api @std/process.spr" in unknown.stderr and "Topics: language" in unknown.stderr,
              unknown.stderr)

    print(f"newcomer hints: {COUNT - len(FAILURES)} passed, {len(FAILURES)} failed")
    for failure in FAILURES:
        print("  " + failure)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
