#!/usr/bin/env python3
"""Exercise each scalar in primitive and object positions. Compare with a plain local."""
from pathlib import Path
import os
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")

# All values round-trip through the conversions. Stay outside the integer object cache.
TYPES = {
    "Int": ("1000", "Long", "toInt32Exact toFloatExact toFloatLossy toDecimal"),
    "Int32": ("1000", "Integer", "toInt toFloat toDecimal"),
    "Float": ("1000.0", "Double", "toIntExact toIntTrunc toFloat32Exact toFloat32Lossy"),
    "Float32": ("1000.0", "Float", "toFloat"),
    "Bool": ("true", "Boolean", ""),
}
SOURCES = {
    "local": "local", "parameter": "arg", "field": "record.value", "global": "top",
    "list": "items[0]", "lookup": "lookup", "loop": "item", "lambda": "element",
    "narrowed": "maybe", "generic": "identity(local)", "literal": None,
}


def expressions(kind):
    # Give the RHS its own list so a comparison never succeeds by object identity.
    ops = {op: f"@ {op} other[0]" for op in ("==", "!=")}
    if not kind.endswith("32"):
        ops["object"] = "@ == boxed"
        ops["reverse"] = "boxed == @"
    ops.update({"local ==": "local == @", "!= local": "@ != local",
                "text": '"v=" + @', "member": "@ in other", "call": "echo(@)",
                "Java": "Host.compare(@, local)", "toString": "(@).toString()"})
    if not kind.startswith("Float"):  # Neither floating type can be a map key.
        ops["key"] = "@ in keys"
    if kind == "Bool":
        ops.update({"and": "@ and true", "or": "@ or false", "not": "not @"})
        return ops
    for op in ("<", "<=", ">", ">=", "+", "-", "*", "%"):
        ops[op] = f"@ {op} other[0]"
    if kind.startswith("Float"):
        ops["/"] = "@ / other[0]"
    else:
        ops["divTrunc"] = "(@).divTrunc(other[0])"
    for conversion in TYPES[kind][2].split():
        ops[conversion] = f"(@).{conversion}()"
    if kind.endswith("32"):
        ops["== wide"] = "@ == wide[0]"
        ops["wide !="] = "wide[0] != @"
    return ops


def matrix(kind):
    literal, host, _ = TYPES[kind]
    lines = f"""import java.lang.{host} as Host
import java.lang.Object as Object

generic T:
    func identity(value: T) -> T:
        return value

class Record:
    let value: {kind}

let top: {kind} = {literal}

func echo(value: {kind}) -> {kind}:
    return value

func exercise(arg: {kind}, maybe: {kind}?) -> Unit throws Error:
    let local: {kind} = {literal}
    let items: List[{kind}] = [{literal}]
    let other: List[{kind}] = [{literal}]
    let record = Record(value=local)
    let mapping: Map[String, {kind}] = {{"a": local}}
    let lookup = mapping["a"]
""".splitlines()
    if not kind.endswith("32"):
        lines.append("    let boxed: Object = local")
    if not kind.startswith("Float"):
        lines.append(f"    let keys: Map[{kind}, Int] = {{local: 1}}")
    if kind.endswith("32"):
        lines.append(f"    let wide: List[{kind[:-2]}] = [{literal}]")
    lines.extend(["    if maybe == null:", "        return", "    if lookup == null:", "        return",
                  "    for item in items:"])
    expected = {}
    for source, value in SOURCES.items():
        for op, expr in expressions(kind).items():
            # An unconstrained literal defaults to 64 bits. Only exercise methods
            # of the narrow receiver once it has a contextual type.
            if source == "literal" and kind.endswith("32") and op in TYPES[kind][2].split():
                continue
            code = expr.replace("@", value or literal)
            if source == "lambda":
                code = f"items.map(fn(element: {kind}) => {code})[0]"
            expected[f"{source}/{op}"] = op
            lines.append(f"        print({code})")
        operand = value or literal
        if source == "lambda":
            operand = f"items.map(fn(element: {kind}) => element)[0]"
        lines.extend([f"        let branch_{source}: {kind} = if true:", f"            {operand}",
                      "        else:", "            local", f"        print(branch_{source})"])
        expected[f"{source}/branch"] = "branch"
        if kind != "Bool":
            # Small accumulator avoids overflow for Int32 multiplication.
            lines.append(f"        var sum_{source}: {kind[:-2] if kind.endswith('32') else kind} = local")
            for op in ("+=", "-=", "*=", "%="):
                lines.extend([f"        sum_{source} = local", f"        sum_{source} {op} {operand}",
                              f"        print(sum_{source})"])
                expected[f"{source}/{op}"] = op
    lines.append(f"exercise({literal}, {literal})")
    return "\n".join(lines) + "\n", expected


def main():
    failures, count = [], 0
    with tempfile.TemporaryDirectory(prefix="sprig-scalars-") as temp:
        for kind in TYPES:
            source, cells = matrix(kind)
            path = Path(temp) / (kind + "Forms.spr")
            path.write_text(source, encoding="utf-8")
            proc = subprocess.run([SPRIG, "run", path], cwd=temp, text=True,
                                  encoding="utf-8", capture_output=True, timeout=60)
            results = proc.stdout.splitlines()
            if proc.returncode or len(results) != len(cells):
                # A javac error points back to the failing Sprig operation.
                emitted = {i: name for i, name in zip(
                    (i for i, line in enumerate(source.splitlines(), 1) if line.strip().startswith("print(")),
                    cells, strict=True)}
                for line in re.findall(r"Forms\.spr:(\d+):", proc.stderr):
                    if int(line) in emitted:
                        failures.append(f"{kind}/{emitted[int(line)]} failed to compile")
                failures.append(f"{kind} matrix ({', '.join(expressions(kind))}): "
                                f"exit {proc.returncode}, {len(results)}/{len(cells)} cells\n{proc.stderr}")
                continue
            actual = dict(zip(cells, results, strict=True))
            for cell, op in cells.items():
                count += 1
                plain = actual["local/" + op]
                if actual[cell] != plain:
                    failures.append(f"{kind}/{cell}: {actual[cell]} vs local {plain}")
    print(f"scalar forms: {count} cells, {len(failures)} failures")
    if failures:
        raise SystemExit("\n".join(failures))


if __name__ == "__main__":
    main()
