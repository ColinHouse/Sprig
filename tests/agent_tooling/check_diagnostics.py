#!/usr/bin/env python3
"""Mechanical consistency for stable codes, CodeDocs, explain and docs."""
from pathlib import Path
import json
import re
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests" / "support"))
from check_batch import command_many  # noqa: E402

SPRIG = ROOT / "bin" / ("sprig.cmd" if sys.platform == "win32" else "sprig")
CODES_JAVA = ROOT / "compiler/src/main/java/sprig/compiler/diag/Codes.java"
CODE_DOCS = ROOT / "compiler/src/main/java/sprig/compiler/diag/CodeDocs.java"
EXPLANATIONS = ROOT / "compiler/src/main/java/sprig/compiler/diag/Explanations.java"
DOC_TABLE = ROOT / "docs/tooling/diagnostic-codes.md"

HIGH_VALUE = [
    "SPR-MATCH-RESULT", "SPR-MATCH-INFERENCE", "SPR-MODULE-EXPORT", "SPR-MODULE-EXPORT-ORDER",
    "SPR-TYPE-INFER", "SPR-TYPE-RETURN", "SPR-TYPE-ASSIGN", "SPR-TYPE-OPERAND",
    "SPR-TYPE-NOT-CALLABLE", "SPR-TYPE-UNIT", "SPR-CALL-ARITY", "SPR-CALL-MISSING-FIELD",
    "SPR-CALL-UNKNOWN-FIELD", "SPR-CALL-DUPLICATE-FIELD", "SPR-PROJECT-MANIFEST",
    "SPR-PROJECT-ENTRY", "SPR-PROJECT-LOCK-MISSING", "SPR-PROJECT-LOCK-STALE",
    "SPR-DEP-OFFLINE", "SPR-DEP-CHECKSUM", "SPR-DEP-MAVEN", "SPR-DEP-NOT-FOUND",
    "SPR-JVM-MEMBER", "SPR-JVM-AMBIGUOUS", "SPR-JVM-CLASS", "SPR-SYNTAX-ERROR",
    "SPR-LEX-INDENT-INCONSISTENT",
]

GENERIC_MARKERS = (
    "The rule keeps Sprig programs explicit and statically predictable.",
    "Inspect the source range and expected/actual types, then change the program explicitly.",
)

FAILURES = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(f"{name}: {detail}")


def sprig(*args):
    return subprocess.run([str(SPRIG), *map(str, args)], cwd=ROOT,
                          capture_output=True, text=True, encoding="utf-8")


def explanation(code, result):
    assert result.returncode == 0, (code, result.stdout, result.stderr)
    return json.loads(result.stdout)


def check_unused_imports():
    with tempfile.TemporaryDirectory(prefix="sprig-import-lint-") as work:
        root = Path(work)
        entry = root / "main.spr"
        (root / "lib.spr").write_text("class Point:\n    let x: Int\n", encoding="utf-8")
        (root / "init.spr").write_text('print("initialized")\n', encoding="utf-8")
        source = ('import "./lib.spr" as lib\nimport "@std/text.spr" as words\n'
                  'import java.time.LocalDate as Date\nimport "./init.spr" as init\n'
                  'func label(p: lib.Point) -> Int:\n    return p.x\nprint("words Date")\n')
        entry.write_text(source, encoding="utf-8")
        result = sprig("check", entry, "--json")
        warnings = json.loads(result.stdout)["diagnostics"]
        check("unused-imports-warning", result.returncode == 0 and len(warnings) == 2 and
              all(w["code"] == "SPR-NAME-UNUSED-IMPORT" and w["severity"] == "warning" for w in warnings), warnings)
        edits = [e for w in warnings for e in w["suggestedEdits"]]
        check("unused-import-removes-whole-lines", len(edits) == 2 and all(
            e["newText"] == "" and e["range"]["start"] == {"line": i, "character": 0}
            and e["range"]["end"] == {"line": i + 1, "character": 0}
            for i, e in enumerate(edits, 1)), edits)
        ran = sprig("run", entry, "--json")
        check("unused-imports-run-clean", ran.returncode == 0 and not json.loads(ran.stdout)["diagnostics"]
              and "initialized" in ran.stdout, ran)
        entry.write_text('import "./lib.spr" as lib\nimport java.lang.Runnable as Runnable\n'
                         'export lib.Point\nclass Worker:\n    func run() -> Unit:\n        pass\n'
                         'conform Worker to Runnable\n', encoding="utf-8")
        result = sprig("check", entry, "--json")
        check("conform-export-imports-used", result.returncode == 0 and
              not json.loads(result.stdout)["diagnostics"], result.stdout)


def main():
    check_unused_imports()
    codes_text = CODES_JAVA.read_text(encoding="utf-8")
    constants = dict(re.findall(r'public static final String (\w+) = "([^"]+)";', codes_text))
    codes = sorted(constants.values())
    code_docs_text = CODE_DOCS.read_text(encoding="utf-8")
    documented = {constants[c] for c in re.findall(r"Map\.entry\(Codes\.(\w+),", code_docs_text)}
    check("codedocs-covers-every-stable-code", documented == set(codes),
          f"missing={sorted(set(codes) - documented)} extra={sorted(documented - set(codes))}")

    codes_json = json.loads(sprig("codes", "--json").stdout)["codes"]
    api_codes = sorted(item["code"] for item in codes_json)
    check("sprig-codes-matches-codes-java", api_codes == codes,
          f"missing={sorted(set(codes) - set(api_codes))} extra={sorted(set(api_codes) - set(codes))}")

    table = DOC_TABLE.read_text(encoding="utf-8")
    table_codes = set(re.findall(r"\| (SPR-[A-Z0-9-]+) \|", table))
    check("diagnostic-codes-doc-covers-sprig-codes", set(api_codes) <= table_codes,
          f"missing={sorted(set(api_codes) - table_codes)}")
    check("diagnostic-codes-doc-has-no-unknown-codes", table_codes <= set(codes),
          f"unknown={sorted(table_codes - set(codes))}")

    # Every explain payload must be schema-valid, actionable and deterministic.
    help_topics = json.loads(sprig("help", "--json").stdout)["topics"]
    # Check the same payload twice in separate JVMs. A fresh Main.dispatch
    # per command keeps flags and diagnostics local without a launch per code.
    commands = [["explain", code] for code in codes] + [["help", topic] for topic in help_topics]
    answers = command_many(commands, timeout=60)
    second = command_many(commands[:len(codes)], timeout=60)
    topic_ok = {topic: result.returncode == 0
                for topic, result in zip(help_topics, answers[len(codes):], strict=True)}
    pairs = zip(codes, answers[:len(codes)], second, strict=True)
    explanations = {}
    catalog_version = json.loads(sprig("capabilities", "--json").stdout)["compilerVersion"]
    bad_fields = []
    bad_topics = []
    bad_related = []
    non_deterministic = []
    machine_applicable = []
    known_count = 0
    for code, result, other in pairs:
        first = explanations[code] = explanation(code, result)
        if first != explanation(code, other):
            non_deterministic.append(code)
        if not (first.get("schemaVersion") == 1 and first.get("code") == code
                and first.get("compilerVersion") == catalog_version and first.get("known") is True):
            bad_fields.append(code)
            continue
        known_count += 1
        if not first.get("meaning") or first["meaning"].startswith("Unknown"):
            bad_fields.append(code)
        if first.get("documentationTopic") not in topic_ok:
            bad_topics.append(code)
        elif not topic_ok[first["documentationTopic"]]:
            bad_topics.append(code)
        if not first.get("whyMatters") or not first.get("commonCauses") or not first.get("safeFixes"):
            bad_fields.append(code)
        for related in first.get("relatedCodes") or []:
            if related not in codes:
                bad_related.append((code, related))
        repair = first.get("repair")
        if repair is not None:
            if set(repair) != {"kind", "machineApplicable"} or not isinstance(repair["machineApplicable"], bool):
                bad_fields.append(code)
            if repair["machineApplicable"]:
                machine_applicable.append(code)
    check("explain-every-known-code", known_count == len(codes), f"{known_count}/{len(codes)}")
    check("explain-schema-valid", not bad_fields, bad_fields[:5])
    check("explain-topics-exist", not bad_topics, bad_topics[:5])
    check("explain-related-codes-exist", not bad_related, bad_related[:5])
    check("explain-deterministic", not non_deterministic, non_deterministic[:5])
    check("explain-never-machine-applicable", not machine_applicable, machine_applicable)

    # Agent-facing steering must stay concrete for common learning errors.
    placeholder = []
    thin = []
    for code in HIGH_VALUE:
        payload = explanations[code]
        text = " ".join([payload["whyMatters"], *payload["commonCauses"], *payload["safeFixes"]])
        if any(marker in text for marker in GENERIC_MARKERS):
            placeholder.append(code)
        if len(payload["commonCauses"]) < 2 or len(payload["safeFixes"]) < 2:
            thin.append(code)
    check("high-value-explanations-not-placeholder", not placeholder, placeholder)
    check("high-value-explanations-actionable", not thin, thin)

    steering = {
        "SPR-MODULE-EXPORT": "sprig api",
        "SPR-JVM-MEMBER": "sprig api",
        "SPR-PROJECT-LOCK-STALE": "sprig resolve",
        "SPR-PROJECT-LOCK-MISSING": "sprig resolve",
        "SPR-DEP-OFFLINE": "sprig resolve",
        "SPR-LEX-INDENT-INCONSISTENT": "space",
    }
    missing_steering = []
    for code, marker in steering.items():
        fixes = " ".join(explanations[code]["safeFixes"]).lower()
        if marker not in fixes:
            missing_steering.append((code, marker))
    check("high-value-explanations-steer-to-tools", not missing_steering, missing_steering)

    unknown_proc = sprig("explain", "SPR-NOT-A-REAL-CODE", "--json")
    unknown = json.loads(unknown_proc.stdout)
    check("unknown-code-honest", unknown_proc.returncode == 2 and unknown["known"] is False
          and "Unknown" in unknown["meaning"] and unknown["documentationTopic"] in topic_ok,
          unknown)

    # An unclosed grouping delimiter is reported at its opener, with EOF coordinates
    # kept inside the source and parser recovery bounded to one follow-on diagnostic.
    unclosed_sources = (
        ("paren", "let a = (1 + 2\nprint(a)\n", 0, 8),
        ("brace", "let a = 1 {\nlet b = 2\nlet c = 3\nlet d = 4\nlet e = 5\nlet f = 6\nprint(a)\n", 0, 10),
    )
    with tempfile.TemporaryDirectory() as tmp:
        for name, source, line, column in unclosed_sources:
            path = Path(tmp) / (name + ".spr")
            path.write_text(source, encoding="utf-8")
            result = sprig("check", path, "--json")
            diagnostics = json.loads(result.stdout)["diagnostics"]
            first = diagnostics[0] if diagnostics else {}
            start = first.get("range", {}).get("start", {})
            end = first.get("range", {}).get("end", {})
            ok = (result.returncode == 1 and first.get("code") == "SPR-LEX-UNCLOSED"
                  and start == {"line": line, "character": column}
                  and end == {"line": line, "character": column + 1}
                  and len(diagnostics) <= 2)
            check("unclosed-delimiter-at-opener-" + name, ok, json.dumps(diagnostics))

    print(f"diagnostics: {len(codes)} stable codes, {known_count} explain payloads, "
          f"{len(HIGH_VALUE)} high-value checks")
    if FAILURES:
        for failure in FAILURES:
            print("FAIL", failure)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
