#!/usr/bin/env python3
"""Recheck the integer evidence in successful sprig prove --json --certificate output.

This separate checker trusts the projection from Sprig into paths and rows.
It does not authenticate the input or verify that every path was emitted.
"""
import json
import math
import re
import sys


def require(condition, message):
    if not condition:
        raise ValueError(message)


def numbers(vector, width):
    require(isinstance(vector, list) and len(vector) == width, "unexpected vector width")
    require(all(isinstance(n, str) and re.fullmatch(r"-?(0|[1-9][0-9]*)", n) for n in vector),
            "expected decimal integers")
    return [int(n) for n in vector]


def check_step(step, width):
    # Last column is the constant. Every row denotes a.x + c <= 0.
    require(isinstance(step["rows"], list), "expected a list of inequalities")
    rows = [numbers(row, width + 1) for row in step["rows"]]
    require(("witness" in step) != ("multipliers" in step), "expected exactly one answer")
    if "witness" in step:
        point = numbers(step["witness"], width) + [1]
        require(all(sum(a * x for a, x in zip(row, point)) <= 0 for row in rows), "invalid integer witness")
        require(step["goal"] not in ("overflow", "underflow"), "reachable overflow in successful report")
    else:
        weights = numbers(step["multipliers"], len(rows))
        require(all(w >= 0 for w in weights), "negative multiplier")
        for row in rows:
            # a.x is a multiple of gcd(a), including for negative coefficients.
            divisor = math.gcd(*row[:-1]) or 1
            row[-1] = -((-row[-1]) // divisor) * divisor
        total = [sum(a * w for a, w in zip(column, weights)) for column in zip(*rows)]
        require(total and not any(total[:-1]) and total[-1] > 0, "no contradiction")


def check(data):
    require(data["command"] == "prove" and data["model"] == "sprig-linear-int64-v1"
            and data["scope"] == "model" and data["exitCode"] == 0, "expected a successful model report")
    require(isinstance(data["proofs"], list) and data["proofs"], "no proof records")
    count = 0
    for proof in data["proofs"]:
        require(proof["status"] == "proved" and proof["returns"] > 0, "incomplete result")
        steps = proof["certificate"]
        require(isinstance(steps, list) and steps and len(steps) == proof["checks"], "incomplete trace")
        require(steps[0]["goal"] == "input domain" and "witness" in steps[0], "missing initial witness")
        require(isinstance(proof["columns"], list), "invalid column names")
        for step in steps:
            check_step(step, len(proof["columns"]))
            count += 1
    return count


if __name__ == "__main__":
    try:
        checked = check(json.load(sys.stdin))
    except (KeyError, IndexError, TypeError, ValueError, RecursionError) as error:
        print(f"Invalid proof evidence: {error}", file=sys.stderr)
        sys.exit(1)
    print(f"Checked {checked} arithmetic answers. Source translation and path coverage remain trusted.")
