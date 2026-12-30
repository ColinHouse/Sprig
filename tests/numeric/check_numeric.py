#!/usr/bin/env python3
"""Independent numeric acceptance cases; each snippet is compiled from source."""
from __future__ import annotations
import os

import decimal
import json
import pathlib
import random
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / "tests/support"))
from check_batch import dispatch_many
passed = 0
failed = []


def call(*args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run([str(SPRIG), *map(str, args)], text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          timeout=30)


def verify(name: str, okay: bool, detail: str = "") -> None:
    global passed
    if okay:
        passed += 1
    else:
        failed.append(name)
        print(f"FAIL {name}: {detail[:500]}")


FIXTURES = {
    "core": "\n".join([
        "-9223372036854775808", "9223372036854775807", "-2147483648",
        "2147483647", "2", "3.5", "3", "0.10000000149011612",
        "0.3", "0.02", "0.3333", "true", "true",
    ]),
    "bigint": "\n".join([
        "9223372036854775810", "18446744073709551616", "4611686018427387904",
        "2", "-2", "true", "42", "true", "3",
    ]),
    "science": "0.0\n1.0\n1\n7.450580596923828E-9\n1.0E-8",
    "float_edges": "\n".join([
        "0.30000000000000004", "false", "true", "true", "true", "true",
        "false", "true", "true", "true", "0.0",
        "0.10000000149011612", "1.0", "-9223372036854775808", "-2147483648",
    ]),
    "interop": "42\n7\n42\n0.5\n1.20\ntrue",
}

for name, expected in FIXTURES.items():
    result = call("run", HERE / f"{name}.spr")
    verify(f"fixture {name}", result.returncode == 0 and result.stdout.strip() == expected,
           f"exit={result.returncode} stdout={result.stdout!r} stderr={result.stderr!r}")

# The Decimal oracle uses Python's independent arbitrary precision decimal package.
decimal.getcontext().prec = 80
verify("oracle decimal add", str(decimal.Decimal("0.1") + decimal.Decimal("0.2")) == "0.3")
verify("oracle decimal cancellation", str(decimal.Decimal("1e16") + 1 - decimal.Decimal("1e16")) == "1")
small_root = (decimal.Decimal("1e8") - (decimal.Decimal("1e16") - 4).sqrt()) / 2
verify("oracle quadratic instability", abs(decimal.Decimal("7.450580596923828e-9") - small_root)
       / small_root > decimal.Decimal("0.2")
       and abs(decimal.Decimal("1e-8") - small_root) / small_root < decimal.Decimal("1e-12"))

NEGATIVE = {
    "int_max_plus_one": ("let x: Int = 9223372036854775808\n", "SPR-NUM-RANGE"),
    "int_min_minus_one": ("let x: Int = -9223372036854775809\n", "SPR-NUM-RANGE"),
    "int32_max_plus_one": ("let x: Int32 = 2147483648\n", "SPR-NUM-RANGE"),
    "int32_min_minus_one": ("let x: Int32 = -2147483649\n", "SPR-NUM-RANGE"),
    "float_literal_overflow": ("let x: Float = 1e309\n", "SPR-NUM-RANGE"),
    "float_literal_underflow": ("let x: Float = 1e-400\n", "SPR-NUM-RANGE"),
    "float32_literal_overflow": ("let x: Float32 = 1e40\n", "SPR-NUM-RANGE"),
    "float32_literal_underflow": ("let x: Float32 = 1e-50\n", "SPR-NUM-RANGE"),
    "int_to_float": ("let x: Int = 9007199254740993\nlet y: Float = x\n", "SPR-NUM-CONVERSION"),
    "int32_to_float32": ("let x: Int32 = 16777217\nlet y: Float32 = x\n", "SPR-NUM-CONVERSION"),
    "float_to_float32": ("let x: Float = 0.1\nlet y: Float32 = x\n", "SPR-NUM-CONVERSION"),
    "float_to_int": ("let x: Float = 3.5\nlet y: Int = x\n", "SPR-NUM-CONVERSION"),
    "integer_division": ("let x = 1 / 2\n", "SPR-NUM-DIVISION"),
    "mixed_int_float": ("let x: Int = 10\nlet y: Float = 3.0\nlet z = x / y\n", "SPR-NUM-MIXED"),
    "mixed_decimal_float": ("let x = Decimal.parse(\"0.1\")\nlet y: Float = 0.2\nlet z = x + y\n", "SPR-NUM-MIXED"),
    "decimal_division": ("let x = Decimal.parse(\"1\") / Decimal.parse(\"3\")\n", "SPR-NUM-DIVISION"),
    "bigint_division": ("let x = BigInt.fromInt(1) / BigInt.fromInt(3)\n", "SPR-NUM-DIVISION"),
    "bigint_to_int": ("let x: Int = BigInt.fromInt(1)\n", "SPR-NUM-CONVERSION"),
    "inexact_int_literal_to_float": ("let x: Float = 9007199254740993\n", "SPR-NUM-RANGE"),
    "inexact_int_literal_to_float32": ("let x: Float32 = 16777217\n", "SPR-NUM-RANGE"),
    "jvm_double_to_float": ("import java.lang.Float as JFloat\nlet x: Float = 0.1\nprint(JFloat.valueOf(x))\n", "SPR-JVM-MEMBER"),
    "float_map_key": ("let m: Map[Float, Int] = {0.0: 1}\n", "SPR-NUM-CONVERSION"),
    "nullable_float_map_key": ("let m: Map[Float?, Int] = {0.0: 1}\n", "SPR-NUM-CONVERSION"),
    "float_map_key_inferred": ("let m = {0.0: 1}\n", "SPR-NUM-CONVERSION"),
    # A Set and distinct keep their items as map keys, so the key rule covers them.
    "float_set": ("import \"@std/sets.spr\" as sets\nlet s = sets.of([0.5])\n", "SPR-NUM-CONVERSION"),
    "float32_set": ("import \"@std/sets.spr\" as sets\nlet s = sets.Set[Float32]()\n", "SPR-NUM-CONVERSION"),
    "float_distinct": ("import \"@std/lists.spr\" as lists\nprint(lists.distinct([0.5, -0.5]))\n",
                       "SPR-NUM-CONVERSION"),
    # Generic code is checked again with its type arguments: a map literal keyed
    # by T, and a Set made from T in generic code, are Float keys for T = Float.
    "generic_literal_key": ("generic T:\n    func seen(value: T) -> Bool:\n        let index = {value: 1}\n"
                            "        return value in index\nprint(seen(0.5))\n", "SPR-NUM-CONVERSION"),
    "generic_nested_set": ("import \"@std/sets.spr\" as sets\ngeneric T:\n    func unique(values: List[T]) -> Int:\n"
                           "        return sets.of(values).size()\nprint(unique([0.5]))\n", "SPR-NUM-CONVERSION"),
    "list_element_inexact": ("let xs: List[Float] = [9007199254740993]\n", "SPR-NUM-RANGE"),
    "jvm_int_literal_out_of_range": (
        "import java.lang.Integer as JInteger\nprint(JInteger.toBinaryString(4294967296))\n", "SPR-JVM-MEMBER"),
    "jvm_short_literal_out_of_range": (
        "import java.lang.Short as JShort\nprint(JShort.valueOf(40000))\n", "SPR-JVM-MEMBER"),
}

RUNTIME_ERRORS = {
    "add_overflow": ("print(9223372036854775807 + 1)\n", "Int addition overflow"),
    "sub_overflow": ("print(-9223372036854775808 - 1)\n", "Int subtraction overflow"),
    "mul_overflow": ("print(3037000500 * 3037000500)\n", "Int multiplication overflow"),
    "neg_overflow": ("let x: Int = -9223372036854775808\nprint(-x)\n", "Int negation overflow"),
    "rem_zero": ("print(1 % 0)\n", "Int remainder by zero"),
    "div_zero": ("print((1).divTrunc(0))\n", "Int division by zero"),
    "div_min": ("let x: Int = -9223372036854775808\nprint(x.divTrunc(-1))\n", "Int division overflow"),
    "int32_add": ("let x: Int32 = 2147483647\nprint(x + 1)\n", "Int32 addition overflow"),
    "int32_sub": ("let x: Int32 = -2147483648\nprint(x - 1)\n", "Int32 subtraction overflow"),
    "int32_mul": ("let x: Int32 = 50000\nprint(x * x)\n", "Int32 multiplication overflow"),
    "int32_neg": ("let x: Int32 = -2147483648\nprint(-x)\n", "Int32 negation overflow"),
    "int32_div_min": ("let x: Int32 = -2147483648\nprint(x.divTrunc(-1))\n", "Int32 division overflow"),
    "compound_overflow": ("var x: Int = 9223372036854775807\nx += 1\n", "Int addition overflow"),
    "inexact_int_to_float": ("print((9007199254740993).toFloatExact())\n", "loses precision"),
    "inexact_int_to_float_long_max": ("print((9223372036854775807).toFloatExact())\n", "loses precision"),
    "inexact_bigint_to_float": ("print(BigInt.parse(\"9007199254740993\").toFloatExact())\n", "loses precision"),
    "inexact_decimal_to_float": ("print(Decimal.parse(\"0.1\").toFloatExact())\n", "loses precision"),
    "inexact_float_to_float32": ("print((0.1).toFloat32Exact())\n", "loses precision"),
    "inexact_float_to_int": ("print((3.9).toIntExact())\n", "not an exact Int"),
    "out_of_range_float_to_int": ("print((1e20).toIntTrunc())\n", "outside Int range"),
    "bigint_to_int_range": ("print(BigInt.parse(\"9223372036854775808\").toIntExact())\n", "outside Int range"),
    "decimal_div_zero": ("print(Decimal.parse(\"1\").divide(Decimal.parse(\"0\"), 2, \"HALF_EVEN\"))\n", "zero"),
    "jvm_long_to_int": ("import java.lang.Integer as JInteger\nlet x: Int = 4294967296\nprint(JInteger.valueOf(x))\n", "outside Int32 range"),
}

POSITIVE = {
    "zero_exponent": ("let x: Float32 = 0e-100\nprint(x)\n", "0.0"),
    "int32_widen": ("let a: Int32 = 17\nlet b: Int = a\nprint(b)\n", "17"),
    "int_literal_float_context": ("let a: Float = 1\nprint(a)\n", "1.0"),
    "float32_widen": ("let a: Float32 = 0.5\nlet b: Float = a\nprint(b)\n", "0.5"),
    "explicit_lossy": ("print((9007199254740993).toFloatLossy())\n", "9.007199254740992E15"),
    "exact_int_to_float_boundaries": (
        "print((9007199254740991).toFloatExact())\n"
        "print((9007199254740992).toFloatExact())\n"
        "print((9007199254740994).toFloatExact())\n"
        "print((-9007199254740992).toFloatExact())\n"
        "print((-9223372036854775808).toFloatExact())\n",
        "9.007199254740991E15\n9.007199254740992E15\n9.007199254740994E15\n"
        "-9.007199254740992E15\n-9.223372036854776E18"),
    "decimal_round": ("print(Decimal.parse(\"1\").divide(Decimal.parse(\"3\"), 4, \"HALF_EVEN\"))\n", "0.3333"),
    "mixed_integer_width": ("let a: Int32 = 2147483647\nlet b: Int = 1\nprint(a + b)\n", "2147483648"),
    "mixed_float_width": ("let a: Float32 = 0.5\nlet b: Float = 0.25\nprint(a + b)\n", "0.75"),
    "signed_zero": ("print(-0.0 == 0.0)\nprint(1.0 / -0.0)\n", "true\n-Infinity"),
    # Membership and search find an element with ==: NaN nowhere, -0.0 at 0.0.
    "nan_membership": (
        "let nan: Float = 0.0 / 0.0\nprint(nan in [nan])\nprint([nan].contains(nan))\n"
        "print([nan].indexOf(nan))\nlet items: MutableList[Float] = [nan]\nprint(items.remove(nan))\n",
        "false\nfalse\n-1\nfalse"),
    "signed_zero_membership": (
        "print(-0.0 in [0.0])\nprint(0.0 in [-0.0])\nprint([0.0].contains(-0.0))\nprint([0.0].indexOf(-0.0))\n"
        "let items: MutableList[Float] = [0.0]\nprint(items.remove(-0.0))\nprint(items.size())\n",
        "true\ntrue\ntrue\n0\ntrue\n0"),
    "float32_membership": (
        "let zero: Float32 = 0.0\nlet negative: Float32 = -0.0\nlet nan = zero / zero\n"
        "print(nan in [nan])\nprint(negative in [zero])\nlet items: MutableList[Float32] = [nan, zero]\n"
        "print(items.indexOf(nan))\nprint(items.indexOf(-0.0))\nprint(items.remove(negative))\nprint(items)\n",
        "false\ntrue\n-1\n1\ntrue\n[NaN]"),
    "list_literal_context": ("let xs: List[Float] = [1, 2]\nprint(xs[0] + xs[1])\n", "3.0"),
    # A generic key may contain an integer list. The float-list case below is now an error.
    "generic_literal_key_int": (
        "generic T:\n    func seen(value: T) -> Bool:\n        let index = {value: 1}\n"
        "        return value in index\nprint(seen(3))\nprint(seen(\"a\"))\nprint(seen([5]))\n",
        "true\ntrue\ntrue"),
    "jvm_int_narrowing": ("import java.lang.Integer as JInteger\nlet x: Int = 42\nprint(JInteger.valueOf(x))\n", "42"),
}

with tempfile.TemporaryDirectory(prefix="sprig-numeric-") as work:
    directory = pathlib.Path(work)
    # Each program is still a separate source and a fresh child JVM.
    # Share the compiler, preserving both streams and each exit status.
    programs = []
    for label, cases in [("check", NEGATIVE), ("runtime", RUNTIME_ERRORS), ("positive", POSITIVE)]:
        for name, (source, expected) in cases.items():
            path = directory / f"{name}.spr"
            path.write_text(source)
            programs.append((label, name, expected, ["check" if label == "check" else "run", path]))
    results = dispatch_many([entry[3] for entry in programs], timeout=30)
    for (label, name, expected, _), result in zip(programs, results, strict=True):
        if label == "positive":
            ok = result.returncode == 0 and result.stdout.strip() == expected
        else:
            ok = result.returncode != 0 and expected in result.stdout + result.stderr
        verify(f"{label} {name}", ok, f"exit={result.returncode} {result.stdout}{result.stderr}")

    # A Float that generic code turns into a Map key is reported at the use
    # that gives the type argument, in the program's own file, with the place
    # inside the generic code in the hint (#212): the line is the program's.
    padding = "# padding keeps the use away from line 1\n\n"
    located = {
        "set_written": ("import \"@std/sets.spr\" as sets\n" + padding + "let s = sets.Set[Float32]()\n",
                        4, "@std/sets.spr:"),
        "set_inferred": ("import \"@std/sets.spr\" as sets\n" + padding + "let s = sets.of([0.5])\n",
                         4, "@std/sets.spr:"),
        "distinct_inferred": ("import \"@std/lists.spr\" as lists\n" + padding
                              + "print(lists.distinct([0.5, -0.5]))\n", 4, "@std/lists.spr:"),
        "literal_key": ("generic T:\n    func seen(value: T) -> Bool:\n        let index = {value: 1}\n"
                        "        return value in index\n" + padding + "print(seen(0.5))\n", 7, ".spr:3:"),
        "nested_set": ("import \"@std/sets.spr\" as sets\ngeneric T:\n    func unique(values: List[T]) -> Int:\n"
                       "        return sets.of(values).size()\n" + padding + "print(unique([0.5]))\n",
                       7, "@std/sets.spr:"),
    }
    # #306 changes the last call of the former generic_literal_key_int:
    # preserve the original program here and assert both the caller and the path.
    path = directory / "located_list.spr"
    path.write_text(POSITIVE["generic_literal_key_int"][0].replace("seen([5])", "seen([0.5])"))
    result = call("check", "--json", path)
    reports = json.loads(result.stdout)["diagnostics"]
    verify("located list element", result.returncode == 1 and len(reports) == 1
           and reports[0]["code"] == "SPR-NUM-CONVERSION" and reports[0]["range"]["start"]["line"] == 6
           and "list element -> Float" in reports[0]["message"] and "Rejected inside 'seen'" in reports[0]["hint"],
           result.stdout)
    for name, (source, line, inside) in located.items():
        path = directory / f"located_{name}.spr"
        path.write_text(source)
        result = call("check", "--json", path)
        try:
            reports = [d for d in json.loads(result.stdout)["diagnostics"] if d["code"] == "SPR-NUM-CONVERSION"]
        except (ValueError, KeyError):
            reports = []
        verify(f"located {name}", result.returncode == 1 and len(reports) == 1
               and reports[0]["uri"].endswith("/" + path.name)
               and reports[0]["range"]["start"]["line"] == line - 1
               and "cannot be Map keys" in reports[0]["message"]
               and inside in reports[0].get("hint", ""),
               f"exit={result.returncode} {result.stdout}{result.stderr}")

    # Generic code reports what it does with a concrete Float once, where it does
    # it, not again at each use of that generic code.
    path = directory / "located_inner.spr"
    path.write_text("generic K, V:\n    func keyed(keys: List[K], extra: V) -> Int:\n"
                    "        let index = {extra: keys.size()}\n        return index.size()\n"
                    "generic T:\n    func outer(value: T) -> Int:\n        return keyed([value], 1.5)\n"
                    "print(outer(1))\nprint(outer(\"a\"))\n")
    result = call("check", "--json", path)
    try:
        reports = [d for d in json.loads(result.stdout)["diagnostics"] if d["code"] == "SPR-NUM-CONVERSION"]
    except (ValueError, KeyError):
        reports = []
    verify("located inner once", result.returncode == 1 and len(reports) == 1
           and reports[0]["range"]["start"]["line"] == 6,
           f"exit={result.returncode} {result.stdout}{result.stderr}")

    # Seeded independent Python integer oracle. One Sprig program amortizes
    # javac startup while checking runtime arithmetic on nonconstant locals.
    rng = random.Random(0x5A17)
    lines = ["func emit(a: Int, b: Int) -> Unit:",
             "    print(a + b)", "    print(a - b)", "    print(a * b)"]
    expected_lines = []
    for _ in range(24):
        a = rng.randint(-1_000_000, 1_000_000)
        b = rng.randint(-1_000_000, 1_000_000)
        lines.append(f"emit({a}, {b})")
        expected_lines.extend(map(str, (a + b, a - b, a * b)))
    path = directory / "seeded_oracle.spr"
    path.write_text("\n".join(lines) + "\n")
    result = call("run", path)
    verify("seeded integer oracle 0x5A17", result.returncode == 0
           and result.stdout.splitlines() == expected_lines,
           f"exit={result.returncode} {result.stdout}{result.stderr}")

print(f"numeric: {passed} passed, {len(failed)} failed")
sys.exit(bool(failed))
