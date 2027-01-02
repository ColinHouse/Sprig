#!/usr/bin/env python3
"""Verify the actual ZIP SDK outside the checkout, including network/offline showcases."""
import argparse
import hashlib
import json
import re
import os
import sys
import zipfile
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from build import read_runtime_stamp, runtime_digest  # noqa: E402
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--archive", type=Path, help="verify a downloaded release ZIP instead of the local build")
args = parser.parse_args()
if args.archive:
    archive = args.archive.resolve()
    version = archive.name.removeprefix("sprig-v").removesuffix("-jdk.zip")
else:
    launcher = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
    version = subprocess.check_output([str(launcher), "version"], text=True).split()[1]
    archive = ROOT / "dist" / f"sprig-v{version}-jdk.zip"
assert archive.is_file(), archive
checksum = Path(str(archive) + ".sha256")
assert checksum.is_file(), checksum
assert hashlib.sha256(archive.read_bytes()).hexdigest() == checksum.read_text(encoding="utf-8").split()[0]

with tempfile.TemporaryDirectory(prefix="sprig SDK smoke with spaces ") as temp:
    with zipfile.ZipFile(archive) as packaged:
        packaged.extractall(temp)
    sdk = Path(temp) / f"sprig-v{version}-jdk"
    cli = sdk / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
    (sdk / "bin" / "sprig").chmod(0o755)
    assert b"\r" not in (sdk / "bin" / "sprig").read_bytes(), "the POSIX launcher must use LF line endings"
    assert (sdk / "bin" / "sprig.cmd").is_file()
    resolver = json.loads((sdk / "legal/resolver-libraries.json").read_text(encoding="utf-8"))
    for name, digest in resolver["jars"].items():
        assert hashlib.sha256((sdk / "lib" / name).read_bytes()).hexdigest() == digest, name
    assert (sdk / "runtime/src/main/java/sprig/runtime").is_dir()
    # The precompiled runtime classes are those of the shipped runtime sources.
    runtime_classes = sdk / "lib/runtime-classes"
    runtime_stamp = read_runtime_stamp(runtime_classes)
    assert runtime_stamp.get("digest") == runtime_digest(sdk / "runtime/src/main/java"), runtime_stamp
    shipped_runtime = {path.relative_to(runtime_classes / "classes").as_posix(): path.read_bytes()
                       for path in sorted((runtime_classes / "classes").rglob("*")) if path.is_file()}
    assert shipped_runtime and all(name.startswith("sprig/runtime/") and name.endswith(".class")
                                   for name in shipped_runtime), sorted(shipped_runtime)[:5]
    assert (sdk / "libraries/sprig-gradle/build.gradle").is_file()
    assert (sdk / "libraries/sprig-gradle/src/main/java/dev/sprig/gradle/SprigPlugin.java").is_file()
    fabric = sdk / "libraries/sprig-fabric/template"
    for name in ("settings.gradle", "build.gradle", "gradle.properties", "sprig.toml", "sprig.lock",
                 "gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar",
                 "src/main.spr", "tests/counter.spr"):
        assert (fabric / name).is_file(), name
    checkout = str(ROOT).encode("utf-8")
    for candidate in (sdk / "libraries/sprig-gradle").rglob("*"):
        if candidate.is_file() and candidate.suffix not in (".jar", ".class"):
            assert checkout not in candidate.read_bytes(), f"checkout path leaked into {candidate.relative_to(sdk)}"
    for candidate in fabric.rglob("*"):
        if candidate.is_file() and candidate.suffix not in (".jar", ".class"):
            assert checkout not in candidate.read_bytes(), f"checkout path leaked into {candidate.relative_to(sdk)}"
    for tree in (sdk / "libraries/sprig-gradle", fabric):
        assert not list(tree.rglob("*.class")), f"generated class files must not ship under {tree.relative_to(sdk)}"
        assert not list(tree.rglob(".gradle")), f"Gradle caches must not ship under {tree.relative_to(sdk)}"
    assert (sdk / "legal/resolver/LICENSE").is_file()
    assert (sdk / "legal/resolver/NOTICE").is_file()
    for name in ("README.md", "INSTALL.md", "AGENT_GUIDE.md", f"RELEASE_NOTES-v{version}.md",
                 "docs/QUICK_REFERENCE.md", "docs/IF_EXPRESSIONS.md", "docs/GENERICS.md",
                 "docs/EXECUTABLE_CONTRACTS.md", "docs/TESTING.md",
                 "docs/PROJECTS.md", "docs/DEPENDENCIES.md",
                 "docs/FEATURE_STATUS_IMPLEMENTED.md", "docs/JVM_INTEROP.md",
                 "docs/GRADLE_INTEGRATION.md", "docs/TYPED_BOUNDARY_ADAPTERS.md",
                 "docs/NUMERIC_SEMANTICS.md", "docs/DIAGNOSTIC_CODES.md",
                 "docs/KNOWN_LIMITATIONS.md", "LICENSE", "NOTICE"):
        assert (sdk / name).is_file(), name
    for file in sdk.rglob("*.md"):
        assert not any(x in file.name for x in ("VALIDATION", "REVIEW_REPORT", "REPORT")), file
    for name in ("README.md", f"RELEASE_NOTES-v{version}.md", "docs/KNOWN_LIMITATIONS.md"):
        text = (sdk / name).read_text()
        assert version in text
        assert not any(marker in text for marker in ("NOT RELEASED", "development draft", "development Agent SDK")), name
    maturity = "Beta" if "-beta." in version else "Alpha" if "-alpha." in version else "Stable"
    maturity_label = "Experimental, " + maturity if maturity in ("Alpha", "Beta") else "Stable"
    assert maturity_label in (sdk / "README.md").read_text(encoding="utf-8")
    examples_index = (sdk / "examples/README.md").read_text(encoding="utf-8")
    assert "Begin with the [Sprig Agent Guide](../AGENT_GUIDE.md)." in examples_index
    assert "[Fabric/Loom integration](../docs/SHOWCASES.md)" in examples_index
    subprocess.run([sys.executable, str(ROOT / "scripts/internal/check-doc-links.py"), "--root", str(sdk)], check=True)
    assert not (sdk / "acceptance").exists(), "maintainer blind-test evidence must stay in the repository"

    def command(*args, cwd=sdk):
        result = subprocess.run([str(cli), *args], cwd=cwd,
                                capture_output=True, text=True)
        assert result.returncode == 0, (args, result.stdout, result.stderr)
        return result.stdout

    assert command("version").strip().endswith(version)
    if os.name == "nt":
        subprocess.run([sys.executable, str(ROOT / "tests/launcher/check_windows_arguments.py"),
                        "--launcher", str(cli)], check=True)
    capabilities = json.loads(command("capabilities", "--json"))
    assert capabilities["compilerVersion"] == version
    assert capabilities["releaseStatus"] == "prerelease; v" + version or re.fullmatch(r"development; (?:target|based on) v" + re.escape(version) + r"; latest published v[0-9A-Za-z.+-]+", capabilities["releaseStatus"])
    if args.archive:
        assert capabilities["releaseStatus"] == "prerelease; v" + version, "release ZIP must originate from a clean exact-tag build"
    assert capabilities["features"]["mavenDependencies"]
    assert json.loads(command("doctor", "--json"))["antlrAvailable"]
    assert json.loads(command("api", "java.time.LocalDate", "--json"))["className"] == "java.time.LocalDate"
    for topic in json.loads(command("help", "--json"))["topics"]:
        for example in json.loads(command("help", topic, "--json"))["examples"]:
            if example.startswith(("examples/", "website/", "tests/")):
                assert (sdk / example).is_file(), (topic, example)
    hello = "website/snippets/tutorial/hello.spr"
    assert json.loads(command("check", hello, "--json"))["diagnostics"] == []
    assert json.loads(command("run", hello, "--json"))["programOutput"].replace("\r\n", "\n") == "Hello, Ada!\n"
    if capabilities["features"].get("contractProofs"):
        report = command("prove", "website/snippets/book/ch19_testing/src/prices.spr",
                         "--offline", "--json", "--certificate")
        assert json.loads(report)["proofs"][0]["status"] == "proved"
        checker = sdk / "scripts" / "check-proof.py"
        assert checker.is_file(), checker
        subprocess.run([sys.executable, str(checker)], text=True, input=report, check=True)
    prices = "website/snippets/book/ch19_testing/tests/price_test.spr"
    assert json.loads(command("run", prices, "--json"))["programOutput"].splitlines() == ["7", "0"]
    # A build's classes directory holds the runtime classes; with the JDK that
    # built the SDK they are the shipped bytes, copied rather than recompiled.
    hello_build = Path(temp) / "hello build"
    command("build", hello, "-d", str(hello_build))
    built_runtime = {path.relative_to(hello_build / "classes").as_posix(): path.read_bytes()
                     for path in sorted((hello_build / "classes" / "sprig" / "runtime").rglob("*")) if path.is_file()}
    assert sorted(built_runtime) == sorted(shipped_runtime), sorted(set(built_runtime) ^ set(shipped_runtime))
    doctor = json.loads(command("doctor", "--json"))
    if runtime_stamp["java"] == doctor["javaVersion"]:
        assert built_runtime == shipped_runtime
        assert Path(doctor["runtimeClasses"]).resolve() == (runtime_classes / "classes").resolve(), doctor["runtimeClasses"]
    independent = Path(temp) / "standalone std user"
    independent.mkdir()
    source = independent / "main.spr"
    source.write_text('import "@std/text.spr" as text\nprint(text.trim("  installed std  "))\n', encoding="utf-8")
    assert json.loads(command("run", str(source), "--json", cwd=independent))["programOutput"].replace("\r\n", "\n") == "installed std\n"
    generated = json.loads(command("build", str(source), "--emit-java-only", "-d", str(independent / "output"), "--json", cwd=independent))
    assert generated["javacInvoked"] is False and generated["javaSources"]
    assert not list((independent / "output").rglob("*.class"))
    probe = json.loads(command("run", "examples/stage1_frontend_probe/frontend.spr", "--json"))
    assert "PROBE-LEX 3:1 [22,24)" in probe["programOutput"]
    project = Path(temp) / "fresh project with spaces"
    initialized = json.loads(command("init", str(project), "--json"))
    assert initialized["exitCode"] == 0
    resolved = json.loads(command("resolve", "--offline", "--json", cwd=project))
    assert resolved["exitCode"] == 0, resolved
    assert (project / "sprig.lock").is_file()
    assert json.loads(command("check", "--offline", "--json", cwd=project))["diagnostics"] == []
    assert json.loads(command("run", "--offline", "--json", cwd=project))["programOutput"].replace("\r\n", "\n") == "Hello, Sprig!\n"
    showcase_test = ROOT / "scripts/test-showcases.py"
    if not showcase_test.is_file():
        raise AssertionError("release requires all three showcases and their portable verification")
    subprocess.run([sys.executable, str(showcase_test), "--sdk", str(sdk)], check=True)
    print(f"archive SDK: {archive.name}, offline help/api/doctor/check/run/probe/init/resolve/project + showcases passed")
