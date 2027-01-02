#!/usr/bin/env python3
"""Opt-in contract proofs, independent arithmetic checks and JVM regressions."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
TUTORIAL = ROOT / "website" / "snippets" / "book" / "ch19_testing" / "src"
PRICES = (TUTORIAL / "prices.spr").read_text(encoding="utf-8")
VOUCHER = (TUTORIAL / "voucher.spr").read_text(encoding="utf-8")


def invoke(root, *args):
    return subprocess.run([str(SPRIG), *args], cwd=root, text=True, encoding="utf-8",
                          capture_output=True, timeout=60)


def report(result, code):
    assert result.returncode == code, (result.returncode, result.stdout[:1300], result.stderr)
    data = json.loads(result.stdout)
    assert data["exitCode"] == code and data["command"] == "prove", data
    assert "SPR-JVM-INTERNAL" not in result.stdout, data
    return data


class Arithmetic(unittest.TestCase):
    def test_solver(self):
        with tempfile.TemporaryDirectory(prefix="sprig proof java ") as temp:
            classes = ROOT / "build" / "classes"
            subprocess.run(["javac", "--release", "21", "-cp", str(classes), "-d", temp,
                            str(Path(__file__).with_name("ArithmeticProbe.java"))], check=True)
            subprocess.run(["java", "-cp", temp + os.pathsep + str(classes),
                            "sprig.compiler.proof.ArithmeticProbe"], check=True, timeout=45)


class Proof(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="sprig proof ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / "src").mkdir()
        self.src = self.root / "src" / "prices.spr"
        self.src.write_text(PRICES, encoding="utf-8")
        (self.root / "sprig.toml").write_text(
            '[project]\nname = "prices"\nsource = "src"\nentry = "src/prices.spr"\n', encoding="utf-8")
        setup = invoke(self.root, "resolve", "--offline")
        self.assertEqual(setup.returncode, 0, setup.stderr)

    def prove(self, *args, code=0):
        return report(invoke(self.root, "prove", "src/prices.spr", "--json", "--offline", *args), code)

    def test_discount(self):
        data = self.prove("--certificate")
        self.assertEqual(data["scope"], "model")
        row, = data["proofs"]
        self.assertEqual((row["function"], row["status"]), ("discount", "proved"))
        self.assertGreater(row["checks"], 0)
        self.assertTrue(any("multipliers" in item for item in row["certificate"]))
        self.assertTrue(any("witness" in item for item in row["certificate"]))
        self.assertNotIn("certificate", self.prove()["proofs"][0])

    def test_rare_violation_replays(self):
        self.src.write_text(VOUCHER, encoding="utf-8")
        sampled = invoke(self.root, "test", "--contracts", "src/prices.spr", "--seed", "7", "--offline", "--json")
        self.assertEqual(sampled.returncode, 0, sampled.stdout)
        data = self.prove("--save", "tests/coupon.spr", code=1)
        row, = data["proofs"]
        self.assertEqual(row["status"], "counterexample")
        self.assertEqual(row["reason"], "ensures result >= 0")
        self.assertEqual(row["location"], "prices.spr:4:5")
        price, amount = (int(row["inputs"][k]) for k in ("price", "amount"))
        self.assertTrue(0 <= price < amount and 10000 <= amount <= 20000, row)
        bad = invoke(self.root, "test", "tests/coupon.spr", "--offline", "--json")
        self.assertEqual(bad.returncode, 1, bad.stdout)
        self.assertIn("SPR-RUNTIME-CONTRACT", bad.stdout)
        self.src.write_text(PRICES, encoding="utf-8")
        fixed = invoke(self.root, "test", "tests/coupon.spr", "--offline")
        self.assertEqual(fixed.returncode, 0, fixed.stdout)

    def test_previous_promises(self):
        old = self.root / "old.spr"
        old.write_text(PRICES, encoding="utf-8")
        self.src.write_text(PRICES.replace("price >= 0", "price > 0"), encoding="utf-8")
        now, before = self.prove("--against", "old.spr", code=1)["proofs"]
        self.assertEqual(now["status"], "proved")
        self.assertEqual(before["status"], "counterexample")
        self.assertEqual(before["baseline"], "old.spr")
        self.assertEqual(before["inputs"]["price"], "0")
        self.assertEqual(before["reason"], "requires price > 0")
        self.src.write_text("func discount(price: Int, amount: Int) -> Int:\n    return price - amount\n",
                            encoding="utf-8")
        before, = self.prove("--against", "old.spr", "--save", "tests/old.spr", code=1)["proofs"]
        self.assertEqual(before["status"], "counterexample")
        self.assertEqual(before["location"], "old.spr:4:5")
        bad = invoke(self.root, "test", "tests/old.spr", "--offline", "--json")
        self.assertEqual(bad.returncode, 1, bad.stdout)
        self.assertIn("assert", bad.stdout.lower())

    def test_never_certify_unknown(self):
        self.src.write_text("""func empty(x: Int) -> Int:
    requires x >= 0
    requires x < 0
    ensures result == 0
    return 1

func nonlinear(x: Int) -> Int:
    ensures result >= 0
    return x * x

func noisy(x: Int) -> Int:
    ensures result == x
    print(x)
    return x

func wrapped(x: Int) -> Int:
    ensures result >= x
    return x + 1

func safe(x: Int) -> Bool:
    ensures result
    return x == 9223372036854775807 or x + 1 > x

func negate(x: Int) -> Int:
    ensures result == -x
    return -x
""", encoding="utf-8")
        rows = self.prove(code=1)["proofs"]
        self.assertEqual([r["status"] for r in rows], [
            "vacuous", "unsupported", "unsupported", "counterexample", "proved", "counterexample"])
        self.assertEqual(rows[3]["inputs"]["x"], str(2**63 - 1))
        self.assertEqual(rows[5]["inputs"]["x"], str(-(2**63)))
        self.assertIn("overflow", rows[3]["reason"])
        self.prove("--filter", "safe")
        self.prove("--filter", "missing", code=2)

    def test_immutable_fields(self):
        self.src.write_text("""enum Mode:
    Cash
    Credit

class Order:
    let amount: Int
    let paid: Bool
    let mode: Mode

func can_refund(order: Order) -> Bool:
    requires order.amount >= 0
    ensures not result or order.paid
    let allowed = order.paid and order.amount > 0
    return allowed and order.mode == Mode.Credit
""", encoding="utf-8")
        self.prove()
        self.src.write_text(self.src.read_text(encoding="utf-8").replace("order.paid and ", ""), encoding="utf-8")
        row, = self.prove("--save", "tests/refund.spr", code=1)["proofs"]
        self.assertEqual(row["status"], "counterexample")
        run = invoke(self.root, "test", "tests/refund.spr", "--offline", "--json")
        self.assertEqual(run.returncode, 1, run.stdout)
        self.assertIn("SPR-RUNTIME-CONTRACT", run.stdout)

    def test_limits_and_certificate_tampering(self):
        cert = self.prove("--certificate")
        def audit(expected):
            result = subprocess.run([sys.executable, ROOT / "scripts" / "check-proof.py"], input=json.dumps(cert),
                                    capture_output=True, text=True, timeout=20)
            self.assertEqual(result.returncode, expected, (result.stdout, result.stderr))
            self.assertNotIn("Traceback", result.stderr)
        audit(0)
        trace = cert["proofs"][0]["certificate"]
        item = next(t for t in trace if "multipliers" in t)
        good = item["multipliers"]
        item["multipliers"] = ["0"] * len(good)
        audit(1)
        item["multipliers"] = good
        trace[0]["witness"][0] = str(2**63)
        audit(1)
        for args in (("--timeout-ms", "0"), ("--timeout-ms", "10001"), ("--timeout-ms", "xx"),
                     ("--filter", "--json"), ("--no-cache",), ("--json",), ("--save", "src/main.spr"),
                     ("--against", "missing.spr"), ("--seed", "7")):
            self.prove(*args, code=2)
        untouched = self.root / "tests" / "coupon.spr"
        untouched.parent.mkdir()
        untouched.write_text("# original", encoding="utf-8")
        self.src.write_text(VOUCHER, encoding="utf-8")
        self.prove("--save", "tests/coupon.spr", code=2)
        self.assertEqual(untouched.read_text(encoding="utf-8"), "# original")

    def test_git_baseline_and_inputs(self):
        def git(*args):
            subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True)
        git("init", "-b", "main")
        git("add", "src/prices.spr")
        git("-c", "user.name=Proof Test", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "commit", "-m", "before")
        self.src.write_text(VOUCHER.replace("    ensures result >= 0\n", ""), encoding="utf-8")
        data = report(invoke(self.root, "prove", "--against", "main", "--offline", "--json"), 1)
        self.assertEqual(data["against"], "main")
        self.assertEqual(data["contractChanges"][0]["removed"], ["ensures result >= 0"])
        now, before = data["proofs"]
        self.assertEqual(now["status"], "proved")
        self.assertEqual(before["location"], "main:prices.spr:4:5")
        self.assertEqual(before["status"], "counterexample")
        self.assertIsNone(data["diagnostics"][0]["uri"])
        self.src.write_text("func different() -> Int:\n    return 5\n", encoding="utf-8")
        self.prove("--against", "HEAD", code=2)
        self.src.write_text(PRICES.replace("price", "first"), encoding="utf-8")
        self.prove("--against", "main", code=2)

    def test_checked_paths(self):
        self.src.write_text("""func edge(x: Int) -> Int:
    requires x > -9223372036854775808
    ensures result == 0
    return x + -x

func zero(x: Int) -> Int:
    requires x >= 0
    requires x <= 100
    ensures result == 0
    let twice = 2 * x
    return twice - (x + x)

func half(x: Int, y: Int) -> Int:
    requires x >= 0 and x <= 10
    requires y >= 0 and y <= 10
    requires x + y == 1
    requires x == y
    ensures result == 0
    return 0

func fall(x: Int) -> Int:
    ensures result >= 0
    if x > 0:
        return x
    elif x == 0:
        return 0
    return -x

func guard(x: Int) -> Bool:
    requires x != -9223372036854775808 and -x >= 0
    ensures result
    return x <= 0

func nothing() -> Bool:
    ensures result
    return false

func post(x: Int) -> Int:
    ensures result + 1 > result
    return x
""", encoding="utf-8")
        rows = self.prove(code=1)["proofs"]
        self.assertEqual([r["status"] for r in rows], ["proved", "proved", "unknown", "counterexample",
                                                       "proved", "counterexample", "counterexample"])
        self.assertEqual(rows[3]["inputs"], {"x": str(-(2**63))})
        self.assertEqual(rows[5]["inputs"], {})
        self.assertEqual(rows[6]["inputs"], {"x": str(2**63 - 1)})

    def test_integer_gaps(self):
        self.src.write_text("""func even(x: Int) -> Int:
    requires x >= -100 and x <= 100
    ensures result != 1
    ensures result != -1
    return 2 * x

func impossible(x: Int) -> Int:
    requires x >= 0 and x <= 10
    requires 2 * x == 1
    ensures result == 0
    return 0
""", encoding="utf-8")
        rows = self.prove(code=1)["proofs"]
        self.assertEqual([r["status"] for r in rows], ["proved", "vacuous"])
        data = self.prove("--filter", "even", "--certificate")
        result = subprocess.run([sys.executable, ROOT / "scripts" / "check-proof.py"], input=json.dumps(data),
                                capture_output=True, text=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_overflow_replays(self):
        self.src.write_text("""func opposite(n: Int) -> Int:
    ensures result + n == 0
    return -n
""", encoding="utf-8")
        row, = self.prove("--save", "tests/overflow.spr", code=1)["proofs"]
        self.assertEqual(row["inputs"]["n"], str(-(2**63)))
        run = invoke(self.root, "test", "tests/overflow.spr", "--offline", "--json")
        self.assertEqual(run.returncode, 1)
        self.assertIn("overflow", run.stdout.lower())
        self.assertNotIn("SPR-JVM-INTERNAL", run.stdout)

    def test_cli_errors(self):
        for path in [self.root.anchor, self.root, self.root / "missing.spr"]:
            result = report(invoke(self.root, "prove", path, "--json"), 2)
            self.assertEqual(result["diagnostics"][0]["code"], "SPR-CLI-OPTION")

    def test_witness_field_names(self):
        self.src.write_text("""enum Mode:
    Cash
    Credit

class Order:
    let Mode: Mode

func refused(subject: Order) -> Bool:
    ensures result
    return subject.Mode == Mode.Credit
""", encoding="utf-8")
        data = self.prove("--save", "tests/payment.spr", code=1)
        self.assertEqual(data["proofs"][0]["saved"], "tests/payment.spr", data)
        run = invoke(self.root, "test", "tests/payment.spr", "--offline", "--json")
        self.assertIn("SPR-RUNTIME-CONTRACT", run.stdout)

    def test_static_only(self):
        self.src.write_text(PRICES + '\nprint("DO NOT EXECUTE")\nassert(false)\n', encoding="utf-8")
        run = invoke(self.root, "prove", "src/prices.spr", "--offline")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("proved discount", run.stdout)
        self.assertNotIn("DO NOT EXECUTE", run.stdout)
        self.assertIn("model", run.stdout)
        self.src.write_text(PRICES.replace("return if", "return missing + if"), encoding="utf-8")
        error = self.prove(code=1)
        self.assertTrue(error["diagnostics"])
        self.assertFalse(error["proofs"])

    def test_preserve_input_domains(self):
        old = self.root / "baseline.spr"
        text = """enum Kind:
    Order
    Refund

class Payment:
    let kind: Kind
    let amount: Int

func paid(payment: Payment) -> Bool:
    ensures result == (payment.amount > 0)
    return payment.amount > 0
"""
        old.write_text(text, encoding="utf-8")
        for modified in (text.replace("    Refund\n", ""), text.replace("    let kind: Kind\n", "")):
            self.src.write_text(modified, encoding="utf-8")
            data = self.prove("--against", "baseline.spr", code=2)
            self.assertIn("signature", data["diagnostics"][0]["message"])
            self.assertEqual(data["proofs"], [])

    def test_reject_outside_subset(self):
        self.src.write_text("""class Box:
    var count: Int

func dead(x: Bool) -> Bool:
    requires x
    ensures result
    if not x:
        print("side effect")
    return true

func indirect(x: Bool) -> Bool:
    ensures result
    return true or dead(x)

func mutable(box: Box) -> Int:
    ensures result == box.count
    return box.count

func nullable(x: Int?) -> Int:
    ensures result >= 0
    return 0

func division(x: Int) -> Int:
    ensures result == x
    return x.divTrunc(1)

func state(x: Int) -> Int:
    ensures result == x
    var local = x
    return local
""", encoding="utf-8")
        rows = self.prove(code=1)["proofs"]
        self.assertEqual([r["status"] for r in rows], ["unsupported"] * 6, rows)

    def test_discoverable(self):
        capabilities = json.loads(invoke(self.root, "capabilities", "--json").stdout)
        self.assertIn("prove", capabilities["commands"])
        self.assertTrue(capabilities["features"]["contractProofs"])
        self.assertEqual(capabilities["proof"]["scope"], "model")
        self.assertEqual(capabilities["proof"]["model"], self.prove()["model"])
        help_info = json.loads(invoke(self.root, "help", "prove", "--json").stdout)
        example = ROOT / help_info["examples"][0]
        official = report(invoke(ROOT, "prove", example, "--offline", "--json"), 0)
        row, = official["proofs"]
        self.assertEqual(row["function"], "discount")
        self.assertIn("ensures result >= 0", row["rules"])
        self.assertTrue(official["assumptions"])

    def test_differential_jvm(self):
        # Use the same expressions on the JVM, stripping only the assertion
        # so we can observe failures without terminating the program.
        terms = ["x + y", "x - y", "2 * x - y", "-y", "0", "if x > y: x else: y"]
        predicates = ["v >= x or v >= y", "v <= x and v <= y", "not (x < y and v == x)",
                      "(v > x) == (y > 0)", "(v != 0) or x == -y", "v >= -6 and v <= 6"]
        programs = []
        probes = []
        for term in terms:
            for condition in predicates:
                name = f"rule_{len(programs)}"
                programs.append(f"""func {name}(x: Int, y: Int) -> Bool:
    requires x >= -2 and x <= 2
    requires y >= -2 and y <= 2
    ensures result
    let v = {term}
    return {condition}
""")
                probes.append(f"""for i in range(5):
    for j in range(5):
        print({name}(i - 2, j - 2))
""")
        source = "\n".join(programs)
        self.src.write_text(source, encoding="utf-8")
        proofs = self.prove(code=1)["proofs"]
        self.assertEqual(len(proofs), len(programs))
        self.src.write_text(source.replace("    ensures result\n", "") + "\n".join(probes), encoding="utf-8")
        actual = invoke(self.root, "run", "--offline")
        self.assertEqual(actual.returncode, 0, actual.stderr)
        results = actual.stdout.splitlines()
        self.assertEqual(len(results), 25 * len(proofs))
        for i, proof in enumerate(proofs):
            cases = results[25*i:25*(i+1)]
            expected = "counterexample" if "false" in cases else "proved"
            self.assertEqual(proof["status"], expected, (proof, programs[i], cases))
            if expected == "counterexample":
                x, y = (int(proof["inputs"][name]) for name in ("x", "y"))
                self.assertTrue(-2 <= x <= 2 and -2 <= y <= 2)
                self.assertEqual(cases[(x+2)*5+y+2], "false", proof)


if __name__ == "__main__":
    unittest.main()
