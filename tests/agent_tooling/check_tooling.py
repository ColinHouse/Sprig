#!/usr/bin/env python3
"""Offline, real-process checks for the alpha.2 agent-facing CLI."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
COUNT = 0


def run(*args, env=None):
    return subprocess.run([str(SPRIG), *map(str, args)], cwd=ROOT, env=env,
                          text=True, capture_output=True)


def check(name, ok, detail=""):
    global COUNT
    if not ok:
        raise AssertionError(f"{name}: {detail}" if detail else name)
    COUNT += 1
    print("pass", name)


def obj(proc):
    return json.loads(proc.stdout)


def check_java_deprecation():
    """Keep annotation metadata, resolved overload warnings, and source ranges aligned."""
    with tempfile.TemporaryDirectory(prefix="sprig-deprecation-") as tmp:
        directory = Path(tmp)
        java = directory / "DeprecationFixture.java"
        java.write_text('''package probe;
@Deprecated(since="2", forRemoval=true)
public class DeprecationFixture {
    @Deprecated public DeprecationFixture() {}
    public DeprecationFixture(long n) {}
    @Deprecated(forRemoval=true) public static long oldField = 1;
    public static long currentField = 2;
    @Deprecated public static long choose(long value) { return value; }
    public static long choose(String value) { return 0; }
    @Deprecated(forRemoval=true) public long oldMethod() { return 1; }
    @Deprecated protected long hook() { return 1; }
    public static class Child extends DeprecationFixture { public Child() { super(1); } }
    public static class CurrentChild extends DeprecationFixture {
        public CurrentChild() { super(1); }
        @Override public long oldMethod() { return 1; }
        @Override protected long hook() { return 1; }
    }
    public interface Contract {
        @Deprecated long required();
        @Deprecated(forRemoval=true) default long helper() { return 1; }
    }
}
''', encoding="utf-8")
        classes = directory / "classes"
        classes.mkdir()
        subprocess.run(["javac", "-nowarn", "-d", str(classes), str(java)], check=True,
                       capture_output=True, text=True)
        target = "probe.DeprecationFixture"
        api = obj(run("api", target, "--classpath", classes, "--json"))
        check("api-deprecated-class", api.get("deprecated") is True and api.get("forRemoval") is True)
        for category, name, removal in (("constructors", "<init>", False),
                                       ("staticMethods", "choose", False),
                                       ("instanceMethods", "oldMethod", True),
                                       ("protectedMethods", "hook", False),
                                       ("fields", "oldField", True)):
            members = [m for m in api[category] if m["name"] == name and m.get("deprecated")]
            check("api-deprecated-" + category, len(members) == 1 and members[0]["forRemoval"] is removal)
        check("api-current-overload", any(m["name"] == "choose" and m.get("deprecated") is False
                                          and m.get("forRemoval") is False for m in api["staticMethods"]))
        child = obj(run("api", target + "$Child", "--classpath", classes, "--json"))
        check("api-deprecation-not-inherited-by-class", child.get("deprecated") is False)
        check("api-deprecated-inherited-member", any(m["name"] == "oldMethod" and m["deprecated"]
                                                       for m in child["instanceMethods"]))
        text_api = run("api", target, "--classpath", classes).stdout
        check("api-deprecated-text", "deprecated: true, forRemoval: true" in text_api
              and "deprecated: true, forRemoval: false" in text_api)
        filtered = obj(run("api", target, "--member", "oldMethod", "--classpath", classes, "--json"))
        check("api-deprecated-member-filter", filtered["instanceMethods"][0]["deprecated"] is True)
        source = directory / "deprecated.spr"
        lines = [
            'import probe.DeprecationFixture as Fixture',
            'import probe.DeprecationFixture.Contract as Contract',
            'let old = Fixture()',
            'let current = Fixture(1)',
            'print(Fixture.choose(1))',
            'print(Fixture.choose("current"))',
            'print(current.oldMethod())',
            'print(Fixture.oldField)',
            'Fixture.oldField = 3',
            'print(Fixture.currentField)',
            'class Derived:',
            '    func hook() -> Int:',
            '        return parent.hook()',
            'conform Derived to Fixture() as parent',
            'class Witness:',
            '    func required() -> Int:',
            '        return 1',
            '    func helper() -> Int:',
            '        return 2',
            'conform Witness to Contract',
        ]
        source.write_text("\n".join(lines) + "\n", encoding="utf-8")
        proc = run("check", source, "--classpath", classes, "--json")
        result = obj(proc)
        check("deprecated-check-still-accepted", proc.returncode == 0)
        warnings = result["diagnostics"]
        # Line 0 imports the deprecated class; line 1 imports a nested interface
        # that is not deprecated itself, and so does not warn.
        expected_lines = {0, 2, 4, 6, 7, 8, 11, 12, 13, 15, 17}
        check("deprecated-warning-count", len(warnings) == len(expected_lines))
        check("deprecated-warning-code-severity", all(d["code"] == "SPR-JVM-DEPRECATED"
              and d["severity"] == "warning" for d in warnings))
        check("deprecated-warning-source-lines", {d["range"]["start"]["line"] for d in warnings} == expected_lines
              and all(d["uri"] == source.as_uri() for d in warnings))
        call = next(d for d in warnings if d["range"]["start"]["line"] == 6)
        check("deprecated-warning-member-range", call["range"]["start"]["character"] == 14
              and call["range"]["end"]["character"] == 23)
        override = next(d for d in warnings if d["range"]["start"]["line"] == 11)
        check("deprecated-warning-override-range", override["range"]["start"]["character"] == 9
              and override["range"]["end"]["character"] == 13)
        check("deprecated-warning-removal", call["data"]["forRemoval"] is True
              and call["message"] == "Calling deprecated Java method probe.DeprecationFixture.oldMethod()"
                                     " (marked for removal)")
        # The message and the data say which overload: choose(long) is deprecated, choose(String) is not.
        overload = next(d for d in warnings if d["range"]["start"]["line"] == 4)
        api_choose = next(m for m in api["staticMethods"] if m["name"] == "choose" and m["deprecated"])
        check("deprecated-warning-names-the-overload",
              overload["message"] == "Calling deprecated Java method probe.DeprecationFixture.choose(long)"
              and overload["data"]["javaSignature"] == api_choose["javaSignature"]
              and overload["data"]["member"] == "probe.DeprecationFixture.choose")
        constructor = next(d for d in warnings if d["range"]["start"]["line"] == 2)
        check("deprecated-warning-constructor",
              constructor["message"] == "Calling deprecated Java constructor probe.DeprecationFixture()"
              and constructor["data"]["member"] == "probe.DeprecationFixture.<init>")
        field = next(d for d in warnings if d["range"]["start"]["line"] == 7)
        check("deprecated-warning-field", field["message"]
              == "Accessing deprecated Java field probe.DeprecationFixture.oldField (marked for removal)")
        imported = next(d for d in warnings if d["range"]["start"]["line"] == 0)
        check("deprecated-warning-class-import",
              imported["message"] == "Importing deprecated Java class probe.DeprecationFixture (marked for removal)"
              and imported["data"] == {"class": "probe.DeprecationFixture", "deprecated": True, "forRemoval": True})
        # In text a warning line says so, and the closing line counts warnings apart from errors.
        text_check = run("check", source, "--classpath", classes)
        warning_lines = [line for line in text_check.stderr.splitlines() if line.startswith("SPR-JVM-DEPRECATED")]
        check("deprecated-check-text", text_check.returncode == 0 and len(warning_lines) == len(expected_lines)
              and all(": warning: " in line for line in warning_lines)
              and "deprecated.spr:7:15: warning: Calling deprecated Java method" in text_check.stderr
              and text_check.stderr.rstrip().endswith(
                  "11 warning(s); run 'sprig explain <code>' for details on a diagnostic code."),
              text_check.stderr)
        failing = directory / "deprecated_and_wrong.spr"
        failing.write_text('import probe.DeprecationFixture.CurrentChild as CurrentChild\n'
                           'print(CurrentChild.choose(1))\nlet count: Int = "one"\n', encoding="utf-8")
        mixed = run("check", failing, "--classpath", classes)
        check("deprecated-warning-beside-an-error", mixed.returncode == 1
              and "deprecated_and_wrong.spr:2:20: warning: Calling deprecated Java method" in mixed.stderr
              and "deprecated_and_wrong.spr:3:18: Type mismatch in initializer" in mixed.stderr
              and "1 error(s), 1 warning(s); run 'sprig explain <code>'" in mixed.stderr, mixed.stderr)
        ran = directory / "deprecated_run.spr"
        ran.write_text('import probe.DeprecationFixture.CurrentChild as CurrentChild\n'
                       'print(CurrentChild.choose(41) + 1)\n', encoding="utf-8")
        executed = run("run", ran, "--classpath", classes)
        check("deprecated-warning-does-not-stop-a-run", executed.returncode == 0 and executed.stdout == "42\n"
              and ": warning: Calling deprecated Java method probe.DeprecationFixture.choose(long)" in executed.stderr,
              executed.stdout + executed.stderr)
        current_api = obj(run("api", target + "$CurrentChild", "--member", "oldMethod",
                              "--classpath", classes, "--json"))
        check("api-current-override-not-deprecated", current_api["instanceMethods"][0]["deprecated"] is False)
        source.write_text("\n".join([
            "import probe.DeprecationFixture.CurrentChild as CurrentChild",
            "class Current:",
            "    func hook() -> Int:",
            "        return parent.hook()",
            "    func oldMethod() -> Int:",
            "        return 2",
            "conform Current to CurrentChild() as parent",
            "let child = CurrentChild()",
            "print(child.oldMethod())",
        ]) + "\n", encoding="utf-8")
        current_check = run("check", source, "--classpath", classes, "--json")
        check("current-override-shadows-deprecated-ancestor", current_check.returncode == 0
              and obj(current_check)["diagnostics"] == [])
        explanation = obj(run("explain", "SPR-JVM-DEPRECATED", "--json"))
        check("deprecated-explain", explanation["known"] and explanation["documentationTopic"] == "jvm")


def main():
    check_java_deprecation()
    catalog = obj(run("capabilities", "--json"))
    check("catalog-version", catalog["compilerVersion"] == "0.11.0-beta.1"
          and catalog["languageVersion"] == "0.8-dev" and catalog["jdk"]["minimum"] == 21)
    check("catalog-types", catalog["collectionTypes"] ==
          ["List[T]", "MutableList[T]", "Map[K,V]", "MutableMap[K,V]"])
    check("catalog-commands", all(command in catalog["commands"] for command in
          ("help", "capabilities", "api", "doctor", "check", "build", "run")))
    capability_tests = json.loads((ROOT / "tests/agent_tooling/capability-test-map.json").read_text())
    for capability, fixtures in capability_tests.items():
        value = catalog["features"].get(capability.removeprefix("feature.")) \
            if capability.startswith("feature.") else catalog.get(capability)
        check("capability-test-map-" + capability,
              value is not None and all((ROOT / item.split("#", 1)[0]).is_file() for item in fixtures))
    check("capabilities-text", "Implemented:" in run("capabilities").stdout)
    # The same question has the same answer, byte for byte: a tool that keeps the output
    # (Gradle's configuration cache does) compares it with the next run's. The keys of some
    # objects once came in an order that every JVM run chose anew.
    outputs = {run(*command).stdout for command in (["capabilities", "--json"],) * 4}
    check("capabilities-json-is-the-same-text-every-run", len(outputs) == 1, f"{len(outputs)} different outputs in 4 runs")
    helps = {run("help", "jvm", "--json").stdout for _ in range(4)}
    check("help-json-is-the-same-text-every-run", len(helps) == 1, f"{len(helps)} different outputs in 4 runs")
    # The syntax lists are prose for people; they must not contradict the flags.
    unsupported = [item.lower() for item in catalog["unsupportedSyntax"]]
    supported = " | ".join(catalog["supportedSyntax"]).lower()
    check("capabilities-lists-match-flags",
          (not catalog["jvmVarargs"] or ("varargs" not in unsupported and "java varargs calls" in supported))
          and (not catalog["jvmFunctionalInterfaces"]
               or (not any("sam" in item.split() for item in unsupported) and "functional interfaces" in supported))
          and all(name.lower() + " capability" in supported for name in catalog["genericCapabilities"])
          and (not catalog["features"]["ifExpression"]
               or ("if expressions" in supported and "conditional expressions" not in unsupported)))
    topics = obj(run("help", "--json"))["topics"]
    check("syntax-for-value-classes-and-defaults", all(name in supported for name in (
        "conform c to data", "parameter defaults", "text blocks", "multiple catch types")))
    check("collection-callback-guidance",
          "map_indexed" in " ".join(obj(run("help", "collections", "--json"))["rules"])
          and "collection literal" in " ".join(catalog["featureGuidance"]["genericTypeInference"]["rules"]))
    check("byte-length-help", "utf8_length" in " ".join(obj(run("help", "bytes", "--json"))["rules"]))
    check("bytes-native-and-help", "Bytes" in catalog["nativeTypes"] and "bytes" in topics)
    for topic in topics:
        result = run("help", topic, "--json")
        data = obj(result)
        if topic == "language":
            check("language-help-data-equality", "Data" in " ".join(data["rules"]))
        check("help-" + topic, result.returncode == 0 and data["topic"] == topic
              and data["compilerVersion"] == catalog["compilerVersion"]
              and data["syntax"] and data["rules"])
        for example in data["examples"]:
            example_path = ROOT / example
            if example_path.suffix == ".spr":
                # An example inside a project (a library's example) is checked
                # from that project, with its tracked lock; the rest stand alone.
                project = next((parent for parent in example_path.parents
                                if (parent / "sprig.toml").is_file() and parent != ROOT), None)
                def in_project(*args):
                    if project is None:
                        return run(*args)
                    return subprocess.run([str(SPRIG), *map(str, args)], cwd=project, text=True,
                                          capture_output=True)
                target = example_path if project is None else example_path.relative_to(project)
                parsed = in_project("check", target, "--offline", "--json") if project else run("check", target, "--json")
                check("help-example-check-" + topic,
                      parsed.returncode == 0 and not obj(parsed)["diagnostics"])
                executed = in_project("run", target, "--offline", "--json") if project else run("run", target, "--json")
                check("help-example-run-" + topic,
                      executed.returncode == 0 and not obj(executed)["diagnostics"])
    check("help-text", "Syntax:" in run("help", "match").stdout)
    dependency_help = obj(run("help", "dependencies", "--json"))
    check("dependency-help-lock-identity",
          "lock schema 5 records compiler identity" in " ".join(dependency_help["rules"])
          and "@std package comes from the installed SDK" in " ".join(dependency_help["rules"])
          and "stdlib-sha256" not in " ".join(dependency_help["rules"]))
    check("help-unknown-json", obj(run("help", "invalid", "--json"))["exitCode"] == 2)

    # The catalog is a properties file: a repeated key silently loses its first
    # value (help dependencies once lost its manifest example that way).
    catalog_lines = (ROOT / "compiler/src/main/resources/sprig/compiler/tooling/catalog.properties").read_text(
        encoding="utf-8").splitlines()
    catalog_keys = [line.split("=", 1)[0].strip() for line in catalog_lines
                    if line.strip() and not line.lstrip().startswith(("#", "!")) and "=" in line]
    check("catalog-keys-unique", len(catalog_keys) == len(set(catalog_keys)))
    # Rules split on ';' and lists on ',': an entry cut inside a parenthesis reads
    # as a fragment ("and print" / "as values"), so every entry balances its
    # parentheses and brackets and none is empty.
    def balanced(entry):
        return (entry.strip() and entry.count("(") == entry.count(")")
                and entry.count("[") == entry.count("]"))
    fragments = [item for key in ("supportedSyntax", "unsupportedSyntax", "commands", "nativeTypes")
                 for item in catalog[key] if not balanced(item)]
    for topic in topics:
        fragments += [f"{topic}: {rule}" for rule in obj(run("help", topic, "--json"))["rules"] if not balanced(rule)]
    check("catalog-entries-balanced", not fragments)
    check("capabilities-function-references-one-entry",
          any(item.startswith("function references to named") for item in catalog["supportedSyntax"]))
    classes_rules = obj(run("help", "classes", "--json"))["rules"]
    check("help-classes-contract-bound-rule-whole",
          any("(take Sink as the parameter type, since requires accepts only Equatable and Comparable)" in rule
              for rule in classes_rules))
    # The dependencies topic shows one manifest line or one command per syntax line.
    check("help-dependencies-syntax-lines",
          all(line.startswith(("[[", "sprig ")) or " = " in line for line in dependency_help["syntax"])
          and any(line.startswith("[[registry]]") for line in dependency_help["syntax"])
          and not any("|" in line or ";" in line for line in dependency_help["syntax"]))
    dependency_rules = " ".join(dependency_help["rules"])
    check("help-dependencies-registry-rules",
          "highest SemVer version that is not yanked" in dependency_rules
          and "the last listed is the newest" not in dependency_rules
          and "--yank VERSION --reason TEXT" in dependency_rules)
    # Corrections the audit of the help texts asked for: each names what the compiler does.
    language_rules = " ".join(obj(run("help", "language", "--json"))["rules"])
    check("help-language-operators", ", in, +" in language_rules and "/=, %=, with no ++ or --" in language_rules
          and "toFloatExact()" in language_rules and "toFloat()" not in language_rules)
    modules_rules = " ".join(obj(run("help", "modules", "--json"))["rules"])
    check("help-modules-import-alias-optional", "without one a Java class is used by its simple name" in modules_rules
          and "Java class imports use aliases" not in modules_rules
          and "concurrent (scope" in modules_rules and "arguments, argument," in modules_rules)
    check("help-api-member-codes", "SPR-API-MEMBER for a Sprig module" in " ".join(obj(run("help", "api", "--json"))["rules"]))
    check("help-testing-equal", "equal (any value that supports ==" in " ".join(obj(run("help", "testing", "--json"))["rules"]))
    check("help-match-case-type", "matches only that case" in " ".join(obj(run("help", "match", "--json"))["rules"]))
    check("help-errors-error-class-field", "whatever its name" in " ".join(obj(run("help", "errors", "--json"))["rules"]))
    jvm_rules = " ".join(obj(run("help", "jvm", "--json"))["rules"])
    check("help-jvm-raw-generic", "raw type whose elements are Object?" in jvm_rules)
    concurrency = obj(run("help", "concurrency", "--json"))
    concurrency_rules = " ".join(concurrency["rules"])
    check("help-concurrency-rules", "receive_within(millis) waits at most millis" in concurrency_rules
          and "captures only immutable bindings" not in concurrency_rules
          and "top-level vars stay shared" in concurrency_rules)
    guidance_rules = catalog["featureGuidance"]
    check("feature-guidance-texts",
          "Error is the only conformance" not in " ".join(guidance_rules["errorClasses"]["rules"])
          and any("conform C to JavaClass(fields) as parent" in item for item in guidance_rules["inheritance"]["alternatives"])
          and any("@std/concurrent.spr" in item for item in guidance_rules["async"]["alternatives"])
          and any("[[registry]]" in item for item in guidance_rules["centralSprigRegistry"]["alternatives"]))
    # The concurrency topic's syntax is a complete program: it runs on its own.
    with tempfile.TemporaryDirectory(prefix="sprig-help-syntax-") as tmp:
        program = Path(tmp) / "concurrency.spr"
        program.write_text("\n".join(concurrency["syntax"]) + "\n", encoding="utf-8")
        executed = run("run", program, "--json")
        check("help-concurrency-program-runs", executed.returncode == 0
              and obj(executed)["programOutput"].replace("\r\n", "\n") == "[3, 2]\nhello\n")

    # Every advertised capability must point to executable evidence; every
    # deliberately unsupported one must have canonical guidance.
    # The gates of scripts/test.py are the keys of tests/test-map.json; a suite
    # counts as evidence only when the runner knows it.
    driver = set(json.loads((ROOT / "tests/test-map.json").read_text(encoding="utf-8"))["gates"])

    def executable_evidence(entry):
        relative = entry.split("#", 1)[0]
        path = ROOT / relative
        if not path.is_file():
            return False
        if path.suffix == ".py":
            return relative in driver
        if path.suffix == ".spr":
            return path.with_suffix(".out").is_file()
        return False

    guidance = catalog["featureGuidance"]
    for feature, supported in catalog["features"].items():
        if supported:
            fixtures = capability_tests.get("feature." + feature)
            check("capability-evidence-" + feature,
                  fixtures is not None and any(executable_evidence(item) for item in fixtures))
        else:
            entry = guidance.get(feature)
            check("capability-guidance-" + feature,
                  isinstance(entry, dict) and entry.get("supported") is False
                  and entry.get("helpTopic") in topics and bool(entry.get("alternatives")))
    check("feature-guidance-topics-exist",
          all(entry.get("helpTopic") in topics for entry in guidance.values()))
    doctor = obj(run("doctor", "--json"))
    check("doctor", doctor["javacAvailable"] and doctor["antlrAvailable"]
          and doctor["compilerVersion"] == catalog["compilerVersion"])
    check("doctor-text", "javaVersion:" in run("doctor").stdout)
    explanation = obj(run("explain", "SPR-TYPE-NULLABLE", "--json"))
    check("explain", explanation["known"] and explanation["goodExample"]
          and explanation["documentationTopic"] == "nullability")
    syntax = obj(run("explain", "SPR-SYNTAX-ERROR", "--json"))
    check("explain-short-if", any("if count > 9:" in fix and "else:" in fix for fix in syntax["safeFixes"])
          and "with a value on a header's line" not in " ".join(syntax["commonCauses"]), syntax)
    contextual = obj(run("explain", "SPR-TYPE-LAMBDA-PARAMETER", "--json"))
    check("explain-lambda-parameter", contextual["known"] and contextual["badExample"]
          and "fn(n: Int)" in (contextual["goodExample"] or ""), contextual)
    local_date = obj(run("api", "java.time.LocalDate", "--json"))
    check("api-jdk", local_date["className"] == "java.time.LocalDate"
          and any(m["name"] == "of" for m in local_date["staticMethods"]))
    check("api-text", "Java API: java.time.LocalDate" in run("api", "java.time.LocalDate").stdout)
    # api agrees with the checker: a toString() result is a non-null String.
    to_string = [m for m in local_date["instanceMethods"] if m["name"] == "toString"]
    month = [m for m in local_date["instanceMethods"] if m["name"] == "getMonth"]
    check("api-tostring-non-null", to_string and to_string[0]["sprigReturnType"] == "String"
          and to_string[0]["sprigSignature"] == "toString() -> String"
          and to_string[0]["nullableResult"] is False and month and month[0]["nullableResult"] is True)
    files = obj(run("api", "java.nio.file.Files", "--json"))
    arrays = [m for m in files["staticMethods"] if m["name"] == "readAllBytes"]
    check("api-array-boundary", arrays and arrays[0]["usableFromSprig"]
          and arrays[0]["interopLevel"] == "opaque-array"
          and arrays[0]["adaptation"]["kind"] == "byte-array"
          and "array-source-syntax-unavailable" in arrays[0]["interopReasonCodes"])
    # Protected methods a subclass overrides (Random.next) are listed apart
    # from the calls a value offers; interfaces and final classes have none.
    random_api = obj(run("api", "java.util.Random", "--json"))
    protected = {m["name"]: m for m in random_api["protectedMethods"]}
    check("api-protected-methods", "next" in protected and protected["next"]["access"] == "protected"
          and protected["next"]["final"] is False
          and protected["next"]["sprigSignature"] == "next(Int32) -> Int32"
          and "as NAME" in protected["next"]["reachedThrough"]
          and not any(m["name"] == "next" for m in random_api["instanceMethods"]))
    check("api-instance-access", all(m["access"] == "public" for m in random_api["instanceMethods"])
          and any(m["name"] == "getClass" and m["final"] for m in random_api["instanceMethods"])
          and any(m["name"] == "nextInt" and not m["final"] for m in random_api["instanceMethods"]))
    check("api-protected-none-for-final-or-interface",
          obj(run("api", "java.lang.String", "--json"))["protectedMethods"] == []
          and obj(run("api", "java.lang.Runnable", "--json"))["protectedMethods"] == [])
    next_only = obj(run("api", "java.util.Random", "--member", "next", "--json"))
    check("api-member-protected", [m["name"] for m in next_only["protectedMethods"]] == ["next"]
          and next_only["instanceMethods"] == [] and next_only["memberCount"] == 1)
    check("api-text-protected", "protectedMethods (in a class declared with 'conform C to Random(...) as NAME'"
          in run("api", "java.util.Random").stdout)

    with tempfile.TemporaryDirectory(prefix="sprig-field-order-") as tmp:
        directory = Path(tmp)
        source = directory / "src" / "probe" / "FieldFixture.java"
        source.parent.mkdir(parents=True)
        source.write_text('''package probe;
public class FieldFixture {
    public static class Parent { public int shared; }
    public static class Child extends Parent { public String shared; }
}''', encoding="utf-8")
        classes = directory / "classes"
        classes.mkdir()
        subprocess.run(["javac", "-d", str(classes), str(source)], check=True)
        jar = directory / "fields.jar"
        subprocess.run(["jar", "--create", "--file", str(jar), "-C", str(classes), "."], check=True)
        first = obj(run("api", "probe.FieldFixture$Child", "--classpath", jar, "--json"))
        second = obj(run("api", "probe.FieldFixture$Child", "--classpath", jar, "--json"))
        signatures = [field["javaSignature"] for field in first["fields"]]
        expected = ["public int probe.FieldFixture$Parent.shared",
                    "public java.lang.String probe.FieldFixture$Child.shared"]
        check("api-hidden-fields-total-order", signatures == expected
              and [field["javaSignature"] for field in second["fields"]] == expected)

    with tempfile.TemporaryDirectory(prefix="sprig-agent-tooling-") as tmp:
        directory = Path(tmp)
        source = directory / "src" / "probe" / "Widget.java"
        source.parent.mkdir(parents=True)
        source.write_text('''package probe;
public final class Widget {
    static { try { java.nio.file.Files.writeString(
        java.nio.file.Path.of(System.getenv("SPRIG_INIT_MARKER")), "initialized");
    } catch (Exception e) { throw new RuntimeException(e); } }
    public static String echo(String value) { return value; }
    public static int plus(int a, int b) { return a + b; }
    public static String[] array() { return new String[]{"a"}; }
    public static String join(String... values) { return String.join(",", values); }
}''', encoding="utf-8")
        classes = directory / "classes"
        classes.mkdir()
        subprocess.run(["javac", "-d", str(classes), str(source)], check=True)
        jar = directory / "probe.jar"
        subprocess.run(["jar", "--create", "--file", str(jar), "-C", str(classes), "."], check=True)
        marker = directory / "initialized"
        env = dict(os.environ, SPRIG_INIT_MARKER=str(marker))
        api = obj(run("api", "probe.Widget", "--classpath", jar, "--json", env=env))
        check("api-jar-no-init", api["className"] == "probe.Widget" and not marker.exists())
        methods = {m["name"]: m for m in api["staticMethods"]}
        check("api-varargs-boundary", methods["join"]["unusableReason"] is None
              and "varargs-expansion" in methods["join"]["interopReasonCodes"])
        check("api-primitive-map", methods["plus"]["sprigReturnType"] == "Int32")
        program = directory / "valid.spr"
        program.write_text('''import probe.Widget as Widget
let value = Widget.echo("ok")
if value != null:
    print(value)
''', encoding="utf-8")
        checked = run("check", program, "--classpath", jar, "--json", env=env)
        check("classpath-check", checked.returncode == 0
              and obj(checked)["environment"]["classpath"] == [str(jar)] and not marker.exists())
        built = run("build", program, "--classpath", jar, "-d", directory / "build", "--json", env=env)
        check("classpath-build", built.returncode == 0 and not marker.exists())
        executed = run("run", program, "--classpath", jar, "--json", env=env)
        check("classpath-run", executed.returncode == 0
              and obj(executed)["programOutput"].replace("\r\n", "\n") == "ok\n" and marker.exists())
        alt_source = directory / "alt" / "probe" / "Widget.java"
        alt_source.parent.mkdir(parents=True)
        alt_source.write_text('''package probe;
public final class Widget {
    public static String echo(String value) { return "second"; }
}''', encoding="utf-8")
        alt_classes = directory / "altclasses"
        alt_classes.mkdir()
        subprocess.run(["javac", "-d", str(alt_classes), str(alt_source)], check=True)
        alt_jar = directory / "alt.jar"
        subprocess.run(["jar", "--create", "--file", str(alt_jar),
                        "-C", str(alt_classes), "."], check=True)
        first = run("run", program, "--classpath", jar, "--classpath", alt_jar,
                    "--json", env=env)
        second = run("run", program, "--classpath", alt_jar, "--classpath", jar,
                     "--json", env=env)
        check("classpath-duplicate-order", first.returncode == 0 and second.returncode == 0
              and obj(first)["programOutput"].replace("\r\n", "\n") == "ok\n"
              and obj(second)["programOutput"].replace("\r\n", "\n") == "second\n")
        joined = run("check", program, "--classpath", os.pathsep.join([str(jar), str(alt_jar)]),
                     "--json", env=env)
        check("classpath-path-separator", joined.returncode == 0 and
              obj(joined)["environment"]["classpath"] == [str(jar), str(alt_jar)])
        bad = directory / "bad.spr"
        bad.write_text('''import probe.Widget as Widget
Widget.plus("bad")
''', encoding="utf-8")
        failure = run("check", bad, "--classpath", jar, "--json", env=env)
        errors = obj(failure)["diagnostics"]
        check("overload-candidates", failure.returncode == 1 and any(
            d["code"] == "SPR-JVM-MEMBER" and d["data"]["candidates"]
            and d["data"]["candidates"][0]["rejectedBecause"] == "wrong arity"
            for d in errors))
        absent = run("check", program, "--classpath", directory / "missing.jar", "--json")
        check("missing-classpath", absent.returncode == 2 and obj(absent)["exitCode"] == 2
              and obj(absent)["diagnostics"][0]["code"] == "SPR-JVM-CLASSPATH")
        nullable = directory / "nullable.spr"
        nullable.write_text('''import java.util.Objects as Objects
let value: String? = null
Objects.requireNonNull(value)
''', encoding="utf-8")
        rejected = run("check", nullable, "--json")
        check("nullable-object-rejected", rejected.returncode == 1
              and any(d["code"] == "SPR-TYPE-NULLABLE" for d in obj(rejected)["diagnostics"]))
        cli = run("check", "--json")
        check("missing-file-json", cli.returncode == 2 and
              obj(cli)["diagnostics"][0]["code"] == "SPR-CLI-OPTION" and not cli.stderr)
        missing_return = directory / "missing_return.spr"
        missing_return.write_text('func bad(value: Int) throws Error:\n    return value\n',
                                  encoding="utf-8")
        missing = run("check", missing_return, "--json")
        check("missing-return-type-guidance", missing.returncode == 1 and any(
            d["code"] == "SPR-SYNTAX-ERROR"
            and "declare its return type" in d["message"]
            and d.get("hint") and "result type" in d["hint"]
            for d in obj(missing)["diagnostics"]))
        edge_source = directory / "src" / "probe" / "NumericEdges.java"
        edge_source.write_text('''package probe;
public final class NumericEdges {
    public static char raw = 'R';
    public static Character boxed = Character.valueOf('B');
    public static Short shortValue = Short.valueOf((short)7);
    public static Byte byteValue = Byte.valueOf((byte)8);
    public static char echo(char value) { return value; }
    public static Character echoBoxed(Character value) { return value; }
    public static Character absent() { return null; }
    public static Short shortBoxed() { return Short.valueOf((short)9); }
    public static Byte byteBoxed() { return Byte.valueOf((byte)10); }
    public static long longRaw() { return 11L; }
    public static Long longBoxed() { return Long.valueOf(12L); }
    public static int intRaw() { return 13; }
    public static Integer intBoxed() { return Integer.valueOf(14); }
    public static short shortRaw() { return (short)15; }
    public static byte byteRaw() { return (byte)16; }
    public static double doubleRaw() { return 1.25; }
    public static Double doubleBoxed() { return Double.valueOf(2.5); }
    public static float floatRaw() { return 3.5f; }
    public static Float floatBoxed() { return Float.valueOf(4.5f); }
    public static boolean booleanRaw() { return true; }
    public static Boolean booleanBoxed() { return Boolean.FALSE; }
}''', encoding="utf-8")
        subprocess.run(["javac", "-d", str(classes), str(edge_source)], check=True)
        edge_jar = directory / "edges.jar"
        subprocess.run(["jar", "--create", "--file", str(edge_jar),
                        "-C", str(classes), "probe/NumericEdges.class"], check=True)
        edges_api = obj(run("api", "probe.NumericEdges", "--classpath", edge_jar, "--json"))
        echo_api = next(m for m in edges_api["staticMethods"] if m["name"] == "echo")
        check("api-char-policy", any("one-UTF-16-unit" in n for n in echo_api["interopNotes"]))
        edges = directory / "edges.spr"
        edges.write_text('''import probe.NumericEdges as NumericEdges
print(NumericEdges.echo("A"))
let boxed = NumericEdges.echoBoxed("Z")
if boxed != null:
    print(boxed)
let absent = NumericEdges.absent()
print(absent)
let small = NumericEdges.shortBoxed()
if small != null:
    print(small)
let tiny = NumericEdges.byteBoxed()
if tiny != null:
    print(tiny)
print(NumericEdges.raw)
let fieldBoxed = NumericEdges.boxed
if fieldBoxed != null:
    print(fieldBoxed)
let fieldShort = NumericEdges.shortValue
if fieldShort != null:
    print(fieldShort)
let fieldByte = NumericEdges.byteValue
if fieldByte != null:
    print(fieldByte)
print(NumericEdges.longRaw())
let longBoxed = NumericEdges.longBoxed()
if longBoxed != null:
    print(longBoxed)
print(NumericEdges.intRaw())
let intBoxed = NumericEdges.intBoxed()
if intBoxed != null:
    print(intBoxed)
print(NumericEdges.shortRaw())
print(NumericEdges.byteRaw())
print(NumericEdges.doubleRaw())
let doubleBoxed = NumericEdges.doubleBoxed()
if doubleBoxed != null:
    print(doubleBoxed)
print(NumericEdges.floatRaw())
let floatBoxed = NumericEdges.floatBoxed()
if floatBoxed != null:
    print(floatBoxed)
print(NumericEdges.booleanRaw())
let booleanBoxed = NumericEdges.booleanBoxed()
if booleanBoxed != null:
    print(booleanBoxed)
''', encoding="utf-8")
        checked_edges = run("check", edges, "--classpath", edge_jar, "--json")
        check("jvm-scalars-check", checked_edges.returncode == 0)
        run_edges = run("run", edges, "--classpath", edge_jar, "--json")
        check("jvm-scalars-run", run_edges.returncode == 0 and
              obj(run_edges)["programOutput"].replace("\r\n", "\n") ==
              "A\nZ\nnull\n9\n10\nR\nB\n7\n8\n11\n12\n13\n14\n15\n16\n1.25\n2.5\n3.5\n4.5\ntrue\nfalse\n")
        dynamic_char = directory / "dynamic_char.spr"
        dynamic_char.write_text('''import probe.NumericEdges as NumericEdges
let value = "AB"
print(NumericEdges.echo(value))
''', encoding="utf-8")
        rejected_char = run("check", dynamic_char, "--classpath", edge_jar, "--json")
        check("jvm-char-variable-rejected", rejected_char.returncode == 1 and any(
            d["code"] == "SPR-JVM-MEMBER" for d in obj(rejected_char)["diagnostics"]))
        dynamic_boxed = directory / "dynamic_boxed.spr"
        dynamic_boxed.write_text('''import probe.NumericEdges as NumericEdges
let value = "AB"
print(NumericEdges.echoBoxed(value))
''', encoding="utf-8")
        rejected_boxed = run("check", dynamic_boxed, "--classpath", edge_jar, "--json")
        check("jvm-character-variable-rejected", rejected_boxed.returncode == 1 and any(
            d["code"] == "SPR-JVM-MEMBER" for d in obj(rejected_boxed)["diagnostics"]))
        writable = directory / "write_mapped_field.spr"
        writable.write_text('''import probe.NumericEdges as NumericEdges
NumericEdges.shortValue = 2
''', encoding="utf-8")
        rejected_write = run("check", writable, "--classpath", edge_jar, "--json")
        check("jvm-adapted-field-write-rejected", rejected_write.returncode == 1 and any(
            d["code"] == "SPR-JVM-MEMBER" for d in obj(rejected_write)["diagnostics"]))

    top_level_checked = ROOT / "tests/agent_tooling/fixtures/top_level_checked_exception.spr"
    checked = run("check", top_level_checked, "--json")
    executed = run("run", top_level_checked, "--json")
    check("top-level-checked-java-is-runtime-propagation", checked.returncode == 0
          and obj(checked)["diagnostics"] == [] and executed.returncode == 0
          and obj(executed)["programOutput"].replace("\r\n", "\n") == "true\n")
    print(f"agent tooling: {COUNT} passed, 0 failed")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print("FAIL agent tooling:", exc, file=sys.stderr)
        raise
