#!/usr/bin/env python3
"""Regression checks for correctness defects found in the independent audit."""
import os
import re
import json
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "tests/support"))
from check_batch import dispatch_many  # noqa: E402
from build import ANTLR_NAME, read_runtime_stamp, runtime_digest  # noqa: E402
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
CASES = ROOT / "tests" / "review_cases"
passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
        print(f"pass {name}")
    else:
        failed += 1
        print(f"FAIL {name}: {detail}")


def run(*args):
    return subprocess.run([str(SPRIG), *map(str, args)], capture_output=True, text=True)


def diagnostic_codes(proc):
    try:
        return [d.get("code") for d in json.loads(proc.stdout).get("diagnostics", [])]
    except (json.JSONDecodeError, AttributeError):
        return []


def json_result(name, *args, expect_success=False, expected_code=None):
    proc = run(*args, "--json")
    try:
        data = json.loads(proc.stdout)
        valid = data.get("schemaVersion") == 1 and isinstance(data.get("diagnostics"), list)
        codes = {d.get("code") for d in data["diagnostics"]}
        if expected_code:
            valid = valid and expected_code in codes
        if expect_success:
            valid = valid and not data["diagnostics"]
        check(name, valid, f"exit={proc.returncode}, stdout={proc.stdout!r}, stderr={proc.stderr!r}")
        return proc, data
    except (json.JSONDecodeError, KeyError, TypeError) as exc:
        check(name, False, f"invalid JSON ({exc}), stdout={proc.stdout!r}, stderr={proc.stderr!r}")
        return proc, {}


def javac_cache_probe():
    """A program run twice runs the second time from its cached classes, with the same output."""
    with tempfile.TemporaryDirectory(prefix="sprig-javac-cache-") as temp:
        cache = Path(temp) / "cache"
        program = Path(temp) / "hello.spr"
        program.write_text('print("cached " + (40 + 2))\n', encoding="utf-8")
        env = dict(os.environ, SPRIG_JAVAC_CACHE=str(cache))
        first = subprocess.run([str(SPRIG), "run", str(program)], capture_output=True, text=True, env=env)
        entries = [p for p in cache.iterdir() if p.is_dir()] if cache.is_dir() else []
        check("javac-cache-entry-written", first.returncode == 0 and first.stdout == "cached 42\n"
              and len(entries) == 1 and (entries[0] / "sprig-javac-cache.ok").is_file()
              and (entries[0] / "classes").is_dir(),
              f"exit={first.returncode} stdout={first.stdout!r} entries={entries}")
        second = subprocess.run([str(SPRIG), "run", str(program)], capture_output=True, text=True, env=env)
        check("javac-cache-hit-same-output", second.returncode == 0 and second.stdout == first.stdout,
              f"exit={second.returncode} stdout={second.stdout!r} stderr={second.stderr!r}")
        program.write_text('print("cached " + (40 + 3))\n', encoding="utf-8")
        third = subprocess.run([str(SPRIG), "run", str(program), "--no-cache"], capture_output=True, text=True, env=env)
        entries_after = [p for p in cache.iterdir() if p.is_dir()]
        check("javac-cache-no-cache-skips-store", third.returncode == 0 and third.stdout == "cached 43\n"
              and len(entries_after) == 1, f"exit={third.returncode} stdout={third.stdout!r} entries={entries_after}")
        off = subprocess.run([str(SPRIG), "run", str(program)], capture_output=True, text=True,
                             env=dict(os.environ, SPRIG_JAVAC_CACHE="off"))
        check("javac-cache-off", off.returncode == 0 and off.stdout == "cached 43\n", off.stdout + off.stderr)
        rejected = subprocess.run([str(SPRIG), "check", str(program), "--no-cache", "--json"],
                                  capture_output=True, text=True, env=env)
        check("javac-cache-flag-only-for-run", rejected.returncode == 2
              and "SPR-CLI-OPTION" in rejected.stdout, rejected.stdout + rejected.stderr)


def javac_cache_classpath_directory_probe():
    """A class recompiled inside a --classpath directory changes the cache key.

    javac copies a constant of that class into the program's classes, so a cached
    compilation made against the old class prints the old value. Rewriting the class
    file changes neither the directory's size nor its modification time, which is all
    the key once looked at for a directory, and here not the file's size either."""
    with tempfile.TemporaryDirectory(prefix="sprig-javac-cache-directory-") as temp:
        root = Path(temp)
        classes = root / "classes"
        source = root / "java" / "limits" / "Limits.java"
        source.parent.mkdir(parents=True)
        compiled = classes / "limits" / "Limits.class"

        def compile_with(value, stamp):
            source.write_text("package limits;\npublic final class Limits {\n"
                              f"    public static final int MAX = {value};\n}}\n", encoding="utf-8")
            kept = {folder: folder.stat().st_mtime for folder in (classes, compiled.parent) if folder.is_dir()}
            subprocess.run(["javac", "-d", str(classes), str(source)], check=True, capture_output=True)
            os.utime(compiled, (stamp, stamp))
            for folder, modified in kept.items():
                os.utime(folder, (modified, modified))

        program = root / "limit.spr"
        program.write_text('import limits.Limits as Limits\nprint("max " + Limits.MAX)\n', encoding="utf-8")
        env = dict(os.environ, SPRIG_JAVAC_CACHE=str(root / "cache"))
        command = [str(SPRIG), "run", str(program), "--classpath", str(classes)]
        compile_with(1, 1_700_000_000)
        first = subprocess.run(command, capture_output=True, text=True, env=env)
        again = subprocess.run(command, capture_output=True, text=True, env=env)
        entries = [p for p in (root / "cache").iterdir() if p.is_dir()]
        check("javac-cache-classpath-directory-hit", first.returncode == 0 and first.stdout == "max 1\n"
              and again.stdout == first.stdout and len(entries) == 1,
              f"first={first.stdout!r}{first.stderr!r} again={again.stdout!r} entries={entries}")
        size = compiled.stat().st_size
        compile_with(2, 1_700_000_100)
        check("javac-cache-classpath-directory-same-size", compiled.stat().st_size == size, "the fixture must keep the size")
        second = subprocess.run(command, capture_output=True, text=True, env=env)
        check("javac-cache-classpath-directory-recompiled-class", second.returncode == 0
              and second.stdout == "max 2\n", f"exit={second.returncode} stdout={second.stdout!r} stderr={second.stderr!r}")


        compile_with(3, 1_700_000_100)
        third = subprocess.run(command, capture_output=True, text=True, env=env)
        check("javac-cache-classpath-preserved-size-and-time", third.returncode == 0
              and third.stdout == "max 3\n", third.stdout + third.stderr)


def warm_run_probe():
    """Detect frontend work by class loading, never by a machine-dependent timing budget."""
    with tempfile.TemporaryDirectory(prefix="sprig warm ") as temp:
        work = Path(temp).resolve()
        entry, imported, leaf = [work / file for file in ("entry.spr", "lib.spr", "leaf.spr")]
        cache = work / "cache"
        entry.write_text('import "./lib.spr" as lib\nprint(lib.answer())\n', encoding="utf-8")
        imported.write_text('import "./leaf.spr" as leaf\nfunc answer() -> Int:\n    return leaf.number()\n',
                            encoding="utf-8")
        leaf.write_text('func number() -> Int:\n    return 101\n', encoding="utf-8")
        compiler = ROOT / "build/sprig-compiler.jar"
        trace = work / "classes.log"

        def launch(*extra, jar=compiler, root=cache):
            cp = os.pathsep.join(map(str, [jar, ROOT / "build/deps/*", ROOT / "build/deps/resolver/*"]))
            result = subprocess.run(["java", "-Xlog:class+load=info:file=classes.log", "-XX:TieredStopAtLevel=1",
                                     f"-Dsprig.home={ROOT}", "-cp", cp, "sprig.compiler.cli.Main",
                                     "run", entry, "--json", *extra], cwd=work, capture_output=True,
                                    text=True, timeout=90, env=dict(os.environ, SPRIG_JAVAC_CACHE=str(root)))
            compiled = "sprig.compiler.sem.TypeChecker source:" in trace.read_text(encoding="utf-8", errors="replace")
            return compiled, result.returncode, json.loads(result.stdout)

        cold = launch()
        hit = launch()
        check("warm-run-skips-frontend", cold[:2] == (True, 0) and not hit[0] and cold[1:] == hit[1:], (cold, hit))
        # Repacked compiler under the same version and runtime: a different compiler must check again.
        import zipfile
        changed = work / "repacked.jar"
        shutil.copyfile(compiler, changed)
        with zipfile.ZipFile(changed, "a") as z:
            z.comment = b"another compiler build"
        miss = launch(jar=changed)
        check("warm-run-compiler-identity", miss[0] and miss[1:] == cold[1:], miss)
        for args, dest in [(("--no-cache",), cache), ((), "off")]:
            miss = launch(*args, root=dest)
            check("warm-run-disabled-" + ("flag" if args else "env"), miss[0] and miss[1:] == cold[1:], miss)
        # A broken index must be ignored. Limit metadata to one record per class tree.
        indexes = list(cache.glob("*/sprig-run.bin"))
        check("warm-run-bounded-index", len(indexes) == 1, indexes)
        for index in indexes:
            index.write_bytes(b"truncated")
        restored = launch()
        check("warm-run-broken-index", restored == cold and not launch()[0], restored)
        stamp = leaf.stat().st_mtime_ns
        leaf.write_text('func number() -> Int:\n    return 202\n', encoding="utf-8")
        os.utime(leaf, ns=(stamp, stamp))
        edited = launch()
        check("warm-run-transitive-edit", edited[:2] == (True, 0) and "202" in str(edited[2]), edited)
        leaf.write_text('func number() -> Int:\n    return unknown\n', encoding="utf-8")
        bad = launch()
        check("warm-run-import-error", bad[1] == 1 and
              any(d["code"] == "SPR-NAME-UNRESOLVED" for d in bad[2]["diagnostics"]), bad)
        leaf.write_text('func number() -> Int:\n    return 1.divTrunc(0)\n', encoding="utf-8")
        fault = launch()
        warm_fault = launch()
        check("warm-run-frames", fault[:2] == (True, 1) and not warm_fault[0] and fault[1:] == warm_fault[1:]
              and "leaf.spr" in str(fault[2]["diagnostics"]), (fault, warm_fault))
        entry.write_text('func main() -> Unit:\n    print(1)\n', encoding="utf-8")
        silent = launch()
        warm_silent = launch()
        check("warm-run-uncalled-main-note", silent[:2] == (True, 0) and not warm_silent[0]
              and warm_silent[1:] == silent[1:] and "nothing was printed" in str(silent[2]), (silent, warm_silent))
        entry.write_text('import java.util.Date as Date\nprint(Date().getYear())\n', encoding="utf-8")
        warned, again = launch(), launch()
        check("warm-run-does-not-hide-warnings", warned[:2] == (True, 0) and warned == again
              and "SPR-JVM-DEPRECATED" in str(warned[2]["diagnostics"]), (warned, again))


        (work / "src").mkdir()
        entry = work / "src/main.spr"
        entry.write_text('import "@std/lists.spr" as lists\nprint(lists.first([7]))\n', encoding="utf-8")
        manifest = work / "sprig.toml"
        manifest.write_text('[project]\nname = "small"\nversion = "0.1.0"\nlanguage = "0.8"\n', encoding="utf-8")
        subprocess.run([str(SPRIG), "resolve", "--offline"], cwd=work, capture_output=True,
                       env=dict(os.environ, SPRIG_JAVAC_CACHE=str(cache)), check=True)
        project, warm = launch(), launch()
        check("warm-run-project-hit", project[:2] == (True, 0) and not warm[0] and project[1:] == warm[1:], (project, warm))
        manifest.write_text(manifest.read_text(encoding="utf-8").replace("0.1.0", "0.2.0"), encoding="utf-8")
        changed = launch()
        check("warm-run-rechecks-project", changed[1] != 0 and "LOCK" in str(changed[2]["diagnostics"]), changed)


def class_files(directory):
    """Every file under a classes directory, by relative path, with its bytes."""
    directory = Path(directory)
    if not directory.is_dir():
        return {}
    return {path.relative_to(directory).as_posix(): path.read_bytes()
            for path in sorted(directory.rglob("*")) if path.is_file()}


def runtime_classes_probe():
    """Programs carry the runtime classes compiled once per runtime and JDK, not once per program.

    scripts/build.py compiles them into build/runtime-classes. javac then compiles
    only a program's generated Java against them and copies them in, so the output
    is the same as when the runtime sources were compiled with every program.
    """
    shipped_dir = ROOT / "build" / "runtime-classes"
    stamp = read_runtime_stamp(shipped_dir)
    shipped = class_files(shipped_dir / "classes")
    check("runtime-classes-built", stamp.get("digest") == runtime_digest(ROOT / "runtime/src/main/java")
          and stamp.get("options") == "-encoding UTF-8 -proc:none -g"
          and len(shipped) > 40 and all(name.startswith("sprig/runtime/") and name.endswith(".class")
                                        for name in shipped), f"stamp={stamp} classes={len(shipped)}")
    compiler_classpath = os.pathsep.join(map(str, [ROOT / "build" / "sprig-compiler.jar",
                                                   ROOT / "build" / "deps" / ANTLR_NAME,
                                                   *sorted((ROOT / "build" / "deps" / "resolver").glob("*.jar"))]))
    with tempfile.TemporaryDirectory(prefix="sprig-runtime-classes-") as temp:
        temp = Path(temp)
        program = temp / "hello.spr"
        program.write_text('print("hello")\n', encoding="utf-8")

        out = temp / "out"
        built = run("build", program, "-d", out)
        check("runtime-classes-copied-into-build-output", built.returncode == 0
              and class_files(out / "classes" / "sprig" / "runtime") == {
                  name.removeprefix("sprig/runtime/"): data for name, data in shipped.items()}
              and list((out / "classes" / "sprig" / "user").glob("*.class")),
              built.stdout + built.stderr)

        def sprig_home(home, user, *args, cache=None):
            """The compiler with a fixture SDK home and user home; its runtime is home/runtime."""
            env = dict(os.environ, SPRIG_JAVAC_CACHE=str(cache) if cache else "off")
            return subprocess.run(["java", "-Dfile.encoding=UTF-8", f"-Dsprig.home={home}", f"-Duser.home={user}",
                                   "-cp", compiler_classpath, "sprig.compiler.cli.Main", *map(str, args)],
                                  capture_output=True, text=True, env=env)

        def fixture_home(name, runtime_classes=True, java=None):
            home = temp / name
            shutil.copytree(ROOT / "runtime/src/main/java", home / "runtime/src/main/java")
            if runtime_classes:
                shutil.copytree(shipped_dir, home / "build" / "runtime-classes")
            if java:
                stamp_file = home / "build" / "runtime-classes" / "sprig-runtime.properties"
                stamp_file.write_text(stamp_file.read_text(encoding="utf-8").replace(
                    "java=" + stamp["java"], "java=" + java), encoding="utf-8")
            user = temp / (name + "-user")
            user.mkdir()
            return home, user

        def entries(directory):
            return sorted(p.name for p in directory.iterdir() if p.is_dir()) if directory.is_dir() else []

        # A changed runtime source changes the javac cache key, and the changed runtime runs.
        home, user = fixture_home("edited")
        cache = temp / "edited-javac-cache"
        runtime_cache = user / ".sprig" / "cache" / "runtime"
        first = sprig_home(home, user, "run", program, cache=cache)
        check("runtime-classes-shipped-used", first.returncode == 0 and first.stdout == "hello\n"
              and len(entries(cache)) == 1 and not entries(runtime_cache),
              f"{first.stdout}{first.stderr} javac={entries(cache)} runtime={entries(runtime_cache)}")
        runtime_source = home / "runtime/src/main/java/sprig/runtime/SprigRuntime.java"
        text = runtime_source.read_text(encoding="utf-8")
        patched = text.replace("System.out.println(format(value));", 'System.out.println("patched " + format(value));')
        runtime_source.write_text(patched, encoding="utf-8")
        second = sprig_home(home, user, "run", program, cache=cache)
        third = sprig_home(home, user, "run", program, cache=cache)
        check("javac-cache-key-follows-runtime", patched != text and second.returncode == 0
              and second.stdout == "patched hello\n" and third.stdout == "patched hello\n"
              and len(entries(cache)) == 2 and len(entries(runtime_cache)) == 1,
              f"{second.stdout}{second.stderr}{third.stdout}{third.stderr} javac={entries(cache)} "
              f"runtime={entries(runtime_cache)}")

        # Classes another javac compiled are not copied: this JDK compiles the runtime
        # once into the user cache, byte for byte what build.py made with it.
        home, user = fixture_home("other-jdk", java="0-other")
        runtime_cache = user / ".sprig" / "cache" / "runtime"
        other = sprig_home(home, user, "build", program, "-d", temp / "other-out")
        cached = entries(runtime_cache)
        check("runtime-classes-other-jdk-cached", other.returncode == 0 and len(cached) == 1
              and class_files(runtime_cache / cached[0] / "classes") == shipped
              and class_files(temp / "other-out" / "classes" / "sprig" / "runtime") == {
                  name.removeprefix("sprig/runtime/"): data for name, data in shipped.items()},
              f"{other.stdout}{other.stderr} runtime={cached}")
        again = sprig_home(home, user, "run", program)
        check("runtime-classes-cache-reused", again.returncode == 0 and again.stdout == "hello\n"
              and entries(runtime_cache) == cached, f"{again.stdout}{again.stderr} runtime={entries(runtime_cache)}")

        # No precompiled classes and no writable cache: the runtime sources are
        # compiled with the program, as before, into the same output.
        home, _ = fixture_home("no-classes", runtime_classes=False)
        not_a_directory = temp / "home-is-a-file"
        not_a_directory.write_text("", encoding="utf-8")
        fallback = sprig_home(home, not_a_directory, "build", program, "-d", temp / "fallback-out")
        check("runtime-classes-compiled-with-program", fallback.returncode == 0
              and class_files(temp / "fallback-out" / "classes") == class_files(out / "classes"),
              fallback.stdout + fallback.stderr)
        doctor = json.loads(run("doctor", "--json").stdout)
        check("doctor-runtime-classes", Path(doctor.get("runtimeClasses") or "").resolve()
              == (shipped_dir / "classes").resolve(), str(doctor.get("runtimeClasses")))


def list_mutation_probe():
    """A function that changes the MutableList it walks behaves as it always has.

    map, filter and forEach walk a read-only List by index, which visits what
    its iterator would because nothing can change it. A MutableList, also one
    seen through a List-typed name, keeps its iterator: adding or removing
    usually fails with ConcurrentModificationException, and a removal that
    leaves the iterator at the new end stops the walk without one (the
    expected outputs below are what the iterator-only runtime printed).
    """
    cme = "ConcurrentModificationException"
    with tempfile.TemporaryDirectory(prefix="sprig-list-mutation-") as temp:
        helpers = ("func grown(items: MutableList[Int], x: Int) -> Int:\n"
                   "    items.append(x)\n"
                   "    return x\n\n"
                   "func dropFirstAtTwo(items: MutableList[Int], x: Int) -> Bool:\n"
                   "    if x == 2:\n"
                   "        items.removeAt(0)\n"
                   "    return true\n\n"
                   "let xs: MutableList[Int] = [1, 2, 3]\n"
                   "let view: List[Int] = xs\n")
        for name, lines, expected in (
                ("map-appends", ["print(xs.map(fn(x: Int) => grown(xs, x)))"], cme),
                ("filter-removes", ["print(xs.filter(fn(x: Int) => xs.remove(x)))"], cme),
                ("forEach-appends", ["xs.forEach(fn(x: Int) => xs.append(x))"], cme),
                ("view-map-appends", ["print(view.map(fn(x: Int) => grown(xs, x)))"], cme),
                ("view-filter-removes", ["print(view.filter(fn(x: Int) => xs.remove(x)))"], cme),
                ("view-forEach-appends", ["view.forEach(fn(x: Int) => xs.append(x))"], cme),
                # The filter walks the map's own result, so appending to xs is allowed.
                ("map-then-filter-appends",
                 ["print(xs.map(fn(x: Int) => x).filter(fn(x: Int) => grown(xs, x) > 0))", "print(xs)"],
                 "[1, 2, 3]\n[1, 2, 3, 1, 2, 3]\n"),
                ("snapshot-map-appends", ["print(xs.toList().map(fn(x: Int) => grown(xs, x)))", "print(xs)"],
                 "[1, 2, 3]\n[1, 2, 3, 1, 2, 3]\n"),
                ("filter-removal-ends-walk", ["print(xs.filter(fn(x: Int) => dropFirstAtTwo(xs, x)))", "print(xs)"],
                 "[1, 2]\n[2, 3]\n"),
                ("view-map-removal-ends-walk", ["print(view.map(fn(x: Int) => dropFirstAtTwo(xs, x)))"],
                 "[true, true]\n"),
                ("forEach-removal-ends-walk",
                 ["xs.forEach(fn(x: Int) => print(x.toString() + \" \" + dropFirstAtTwo(xs, x).toString()))"],
                 "1 true\n2 true\n")):
            program = Path(temp) / (name + ".spr")
            program.write_text(helpers + "\n".join(lines) + "\n", encoding="utf-8")
            proc = run("run", program, "--json")
            try:
                data = json.loads(proc.stdout)
            except json.JSONDecodeError:
                data = {}
            diagnostics = data.get("diagnostics", [])
            if expected == cme:
                check("list-mutation-" + name, proc.returncode == 1 and len(diagnostics) == 1
                      and diagnostics[0].get("code") == "SPR-RUNTIME-EXCEPTION"
                      and cme in diagnostics[0].get("message", ""), proc.stdout + proc.stderr)
            else:
                check("list-mutation-" + name, proc.returncode == 0 and not diagnostics
                      and (data.get("programOutput") or "").replace("\r\n", "\n") == expected,
                      proc.stdout + proc.stderr)


def data_value_probe():
    jar = ROOT / "build" / "sprig-compiler.jar"
    probe = ROOT / "tests" / "correctness" / "DataValueProbe.java"
    proc = subprocess.run(["java", "-cp", str(jar), str(probe)], capture_output=True, text=True, timeout=30)
    check("cycle-equality-and-hash", proc.returncode == 0, proc.stderr[:1200])


def javac_json_probe():
    with tempfile.TemporaryDirectory(prefix="sprig-json-probe-") as temp:
        jar = ROOT / "build" / "sprig-compiler.jar"
        probe = ROOT / "tests" / "correctness" / "JavacJsonProbe.java"
        compile_probe = subprocess.run(["javac", "-cp", str(jar), "-d", temp, str(probe)],
                                       capture_output=True, text=True, errors="replace")
        if compile_probe.returncode != 0:
            check("json-javac-diagnostic", False, compile_probe.stderr)
            return
        # A localized javac message must arrive as UTF-8 (JDK 19+ otherwise uses the ANSI code page).
        proc = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                               "-cp", os.pathsep.join([temp, str(jar)]), "JavacJsonProbe"],
                              capture_output=True, text=True, encoding="utf-8")
        try:
            data = json.loads(proc.stdout)
            diagnostics = data.get("diagnostics", [])
            valid = (proc.returncode == 0 and data.get("command") == "build"
                     and data.get("exitCode") == 1 and len(diagnostics) == 1
                     and diagnostics[0].get("code") == "SPR-JVM-COMPILE"
                     and diagnostics[0].get("uri") is None
                     and diagnostics[0].get("range") is None)
            check("json-javac-diagnostic", valid,
                  f"exit={proc.returncode}, stdout={proc.stdout!r}, stderr={proc.stderr!r}")
        except (json.JSONDecodeError, AttributeError) as exc:
            check("json-javac-diagnostic", False,
                  f"invalid JSON ({exc}), stdout={proc.stdout!r}, stderr={proc.stderr!r}")


def sealed_variant_lowering():
    """feature-status documents variants as a sealed interface with final cases."""
    with tempfile.TemporaryDirectory(prefix="sprig-sealed-") as work:
        source = Path(work) / "shape.spr"
        source.write_text("variant Shape:\n    Circle(radius: Float)\n    Point\n\nprint(Shape.Point)\n",
                          encoding="utf-8")
        out = Path(work) / "out"
        result = run("build", source, "--emit-java-only", "-d", out)
        generated = list(out.rglob("$Shape.java"))
        java = generated[0].read_text(encoding="utf-8") if generated else ""
        check("variant-lowers-to-sealed-interface", result.returncode == 0
              and "public sealed interface $Shape" in java
              and "final class Circle implements $Shape" in java
              and "final class Point implements $Shape" in java,
              f"exit={result.returncode} {result.stdout}{result.stderr}{java[:400]}")


def string_join_lowering():
    """String, Int, Int32, Float, Float32 and Bool join with Java's own concatenation.

    Each SprigRuntime.str call inlines the general formatter; in one long
    top-level block those copies exhausted HotSpot's inlining budget and left a
    later hot loop's checked arithmetic as real calls (about 5x slower). Other
    values still go through str, which renders lists, maps and errors.
    """
    with tempfile.TemporaryDirectory(prefix="sprig-join-") as work:
        source = Path(work) / "join.spr"
        source.write_text("func describe(count: Int, small: Int32, ratio: Float, narrow: Float32, ok: Bool,\n"
                          "             name: String, items: List[Int]) -> String:\n"
                          '    var text = "n=" + count + small + ratio + narrow + ok + name + " items=" + items\n'
                          "    text += count\n"
                          "    return text\n\n"
                          'print(describe(3, 4, 0.5, 1.5, true, "pen", [1, 2]))\n', encoding="utf-8")
        out = Path(work) / "out"
        result = run("build", source, "--emit-java-only", "-d", out)
        generated = list(out.rglob("$M_join.java"))
        java = generated[0].read_text(encoding="utf-8") if generated else ""
        joins = [line.strip() for line in java.splitlines() if "text = " in line]
        scalar_str = [name for name in ("count", "small", "ratio", "narrow", "ok", "name")
                      if f"SprigRuntime.str({name})" in java]
        check("string-join-scalars-use-java-concatenation", result.returncode == 0 and len(joins) == 2
              and not scalar_str and '"n=" + count' in java and "SprigRuntime.str(items)" in java
              and "(text + count)" in java,
              f"exit={result.returncode} str={scalar_str} {result.stdout}{result.stderr}{joins}")
        ran = run("run", source)
        check("string-join-scalars-render-as-print", ran.returncode == 0
              and ran.stdout.strip() == "n=340.51.5truepen items=[1, 2]3", f"{ran.stdout!r} {ran.stderr!r}")


def yield_values_never_start_with_a_parenthesis():
    """A branch value of an expression match must not follow `yield` with `(`.

    javac 17 (unlike javac 26) reads `yield (` followed by a comma at the first
    level of parentheses, as in `(SprigMutableMap.<String, Long>ofEntries(...)).keys()`,
    as a call of a method named yield and rejects the program (#154). Such a
    value is assigned to a local first; the long if expression's values are
    casts `((T) (...))` whose commas are nested deeper.
    """
    source = ("enum C:\n    A\n    B\n"
              "func keys(c: C) -> List[String]:\n    return match c:\n        case C.A:\n"
              '            ({"k": 4}).keys()\n        case C.B:\n            ["b"]\n'
              "func table(c: C) -> MutableMap[String, Int]:\n    return match c:\n        case C.A:\n"
              '            ({"k": 4})\n        case C.B:\n            {"j": 1}\n'
              "func size(c: C) -> Int:\n    return match c:\n        case C.A:\n"
              '            ({"k": 4}).size()\n        case C.B:\n            7\n'
              "let c = C.A\nlet top = match c:\n    case C.A:\n"
              '        ({"x": 1, "y": 2}).keys()\n    case C.B:\n        ["none"]\n'
              "print(keys(C.A))\nprint(table(C.A))\nprint(size(C.A))\nprint(top)\nprint(keys(C.B))\n")
    with tempfile.TemporaryDirectory(prefix="sprig-yield-") as work:
        path = Path(work) / "yields.spr"
        path.write_text(source, encoding="utf-8")
        out = Path(work) / "out"
        built = run("build", path, "--emit-java-only", "-d", out)
        generated = list(out.rglob("$M_yields.java"))
        java = generated[0].read_text(encoding="utf-8") if generated else ""
        check("yield-value-never-starts-with-parenthesis", built.returncode == 0 and "yield" in java
              and re.search(r"yield\s*\(", java) is None, re.findall(r"yield\s*\(.{0,60}", java))
        ran = run("run", path)
        check("yield-parenthesized-values-run", ran.returncode == 0 and
              ran.stdout == "[k]\n{k: 4}\n1\n[x, y]\n[b]\n", f"{ran.stdout!r} {ran.stderr!r}")


def string_equality_lowering():
    """== and != on two Strings call Objects.equals, also when both sides are non-null.

    SprigRuntime.equalsValue tests both operands for Double and Float before
    equals, and that cost showed in a loop comparing each code point of a text
    with a literal (#157). Other reference types keep equalsValue.
    """
    with tempfile.TemporaryDirectory(prefix="sprig-equality-") as work:
        source = Path(work) / "same.spr"
        source.write_text("func same(a: String, b: String, maybe: String?, items: List[String]) -> Bool:\n"
                          "    return a == b and maybe != a and items == [b]\n\n"
                          'print(same("x", "x", null, ["x"]))\n'
                          'print(same("x", "y", "x", ["y"]))\n', encoding="utf-8")
        out = Path(work) / "out"
        result = run("build", source, "--emit-java-only", "-d", out)
        generated = list(out.rglob("$M_same.java"))
        java = generated[0].read_text(encoding="utf-8") if generated else ""
        check("string-equality-uses-string-equals", result.returncode == 0
              and "(java.util.Objects.equals(a, b))" in java
              and "(!(java.util.Objects.equals(maybe, a)))" in java
              and "SprigRuntime.equalsValue(items, " in java,
              f"exit={result.returncode} {result.stdout}{result.stderr}{java[:600]}")
        ran = run("run", source)
        check("string-equality-runs", ran.returncode == 0 and ran.stdout == "true\nfalse\n",
              f"{ran.stdout!r} {ran.stderr!r}")


def run_program(name, source, expected):
    """Check, compile with javac and run one program; the output must match."""
    with tempfile.TemporaryDirectory(prefix="sprig-run-") as work:
        path = Path(work) / (name + ".spr")
        path.write_text(source, encoding="utf-8")
        ran = run("run", path)
        check(name, ran.returncode == 0 and ran.stdout == expected, f"{ran.stdout!r} {ran.stderr!r}")


def generic_compound_assignment():
    """A collection typed with a type parameter is raw in Java, so get() is an Object.

    `m[key] += 1` on a MutableMap[K, String] or MutableMap[K, Int] passed check and
    then failed in javac; the old value is now read as the element's concrete type.
    """
    run_program("generic-compound-assignment",
                "generic K:\n    func bump(m: MutableMap[K, String], key: K) -> Unit:\n        m[key] += 1\n\n"
                "generic K:\n    func count(m: MutableMap[K, Int], key: K) -> Unit:\n        m[key] += 1\n\n"
                "generic T:\n    class Names:\n        let names: MutableMap[T, String]\n\n"
                "        func tag(key: T) -> Unit:\n            names[key] += true\n\n"
                'let m: MutableMap[Int, String] = {1: "a"}\nbump[Int](m, 1)\nprint(m)\n'
                'let c: MutableMap[String, Int] = {"x": 1}\ncount[String](c, "x")\nprint(c)\n'
                'let n = Names[Int](names={2: "b"})\nn.tag(2)\nprint(n.names)\n',
                "{1: a1}\n{x: 2}\n{2: btrue}\n")


def java_to_string():
    """toString() works on an interface-typed Java value, and an overload with arguments stays Java's."""
    run_program("java-to-string",
                "import java.util.ArrayList as ArrayList\nimport java.math.BigInteger as BigInteger\n\n"
                'let xs = ArrayList[String]()\nxs.add("a")\nxs.add("b")\nlet head = xs.subList(0, 1)\n'
                'if head != null:\n    print("head " + head.toString())\n'
                "let big = BigInteger.valueOf(255)\nif big != null:\n    print(big.toString(16))\n    print(big.toString())\n",
                "head [a]\nff\n255\n")


def byte_order_mark():
    """A file saved as UTF-8 with a byte order mark is the same program (#247)."""
    program = 'print("with a mark")\nprint(missing)\n'
    with tempfile.TemporaryDirectory(prefix="sprig-bom-") as work:
        plain = Path(work) / "plain.spr"
        marked = Path(work) / "marked.spr"
        plain.write_bytes(program.encode("utf-8"))
        marked.write_bytes(b"\xef\xbb\xbf" + program.encode("utf-8"))
        results = []
        for path in (plain, marked):
            checked = run("check", "--json", path)
            try:
                found = [(d["code"], d["range"]["start"]) for d in json.loads(checked.stdout)["diagnostics"]]
            except (json.JSONDecodeError, KeyError, TypeError):
                found = checked.stdout + checked.stderr
            results.append(found)
        check("byte-order-mark-same-diagnostics",
              results[0] == results[1] == [("SPR-NAME-UNRESOLVED", {"line": 1, "character": 6})], results)
        runnable = Path(work) / "runnable.spr"
        runnable.write_bytes(b"\xef\xbb\xbf" + 'if true:\n    print("ran")\n'.encode("utf-8"))
        ran = run("run", runnable)
        check("byte-order-mark-runs", ran.returncode == 0 and ran.stdout == "ran\n", f"{ran.stdout!r} {ran.stderr!r}")
        formatted = run("fmt", "--check", runnable)
        check("byte-order-mark-formatter", formatted.returncode == 0, f"{formatted.stdout!r} {formatted.stderr!r}")
        # Only the start of a file may carry the mark; anywhere else it is a character the lexer rejects.
        inside = Path(work) / "inside.spr"
        inside.write_bytes('print(1)\n\ufeffprint(2)\n'.encode("utf-8"))
        rejected = run("check", "--json", inside)
        check("byte-order-mark-only-at-start", "SPR-LEX-CHAR" in diagnostic_codes(rejected), rejected.stdout)


def text_block_ranges():
    with tempfile.TemporaryDirectory(prefix="sprig-block-") as work:
        cases = [
            ('let s = """\n 🍃 \\q\n """\n', "SPR-LEX-STRING", (1, 3, 1, 5)),
            ('let s = """\n    \\u{D800}\n    """\n', "SPR-LEX-STRING", (1, 4, 1, 12)),
            ('let s = """\n\tbad\n    """\n', "SPR-LEX-TAB", (1, 0, 1, 1)),
            ('let s = """\n   text', "SPR-LEX-STRING", (0, 8, 0, 11)),
            ('let s = """\n 🍃\n   """\nprint(unknown)\n', "SPR-NAME-UNRESOLVED", (3, 6, 3, 13)),
            ('let s = """\n 🍃\n   """ + unknown\n', "SPR-NAME-UNRESOLVED", (2, 9, 2, 16)),
            ('let s: Int = """\n 🍃\n   """\n', "SPR-TYPE-ASSIGN", (0, 13, 2, 6)),
        ]
        commands, expected = [], []
        for group, newline in enumerate(("\n", "\r", "\r\n")):
            for i, (body, code, (a, b, c, d)) in enumerate(cases):
                source = Path(work) / f"bad{group}_{i}.spr"
                source.write_bytes(body.replace("\n", newline).encode())
                commands.append(["check", "--json", source])
                expected.append((f"text-block-range-{group}-{i}", [
                    (code, {"line": a, "character": b}, {"line": c, "character": d})]))
            source = Path(work) / f"good{group}.spr"
            source.write_bytes('print("""\n  A\n  B""" + "!")\n'.replace("\n", newline).encode())
            commands.append(["run", source])
            expected.append((f"text-block-lines-{group}", None))
        for (name, wanted), result in zip(expected, dispatch_many(commands, timeout=60), strict=True):
            if wanted is None:
                check(name, result.returncode == 0 and result.stdout == "A\nB!\n", result)
            else:
                found = [(e["code"], e["range"]["start"], e["range"]["end"])
                         for e in json.loads(result.stdout)["diagnostics"]]
                check(name, result.returncode != 0 and found == wanted, found)


def escape_reports_once():
    """An escape the language does not have is one diagnostic, at the escape (#249).

    The lexer used to give up at the opening quote and read the rest of the line as
    code, so one wrong escape was reported as an unterminated string plus whatever
    the remains of the line happened to look like."""
    with tempfile.TemporaryDirectory(prefix="sprig-escape-") as work:
        source = Path(work) / "escape.spr"
        source.write_text('print("it\\\'s", "fine")\nprint("caf\\u{E9} \\q", missing)\n', encoding="utf-8")
        checked = run("check", "--json", source)
        try:
            found = [(d["code"], d["range"]["start"], d["range"]["end"])
                     for d in json.loads(checked.stdout)["diagnostics"]]
        except (json.JSONDecodeError, KeyError, TypeError):
            found = checked.stdout + checked.stderr
        # One per literal, each over its escape; the rest of both lines is read as written.
        check("escape-reported-once-at-the-escape", found == [
            ("SPR-LEX-STRING", {"line": 0, "character": 9}, {"line": 0, "character": 11}),
            ("SPR-LEX-STRING", {"line": 1, "character": 17}, {"line": 1, "character": 19}),
        ], found)
        unclosed = Path(work) / "unclosed.spr"
        unclosed.write_text('let text = "a\\qb\nprint(text)\n', encoding="utf-8")
        still = run("check", "--json", unclosed)
        messages = [d["message"] for d in json.loads(still.stdout)["diagnostics"]]
        check("escape-in-an-unclosed-string-is-unterminated", messages == ["Unterminated string literal"], messages)


# Each file under tests/semantics that a local var's check must not reach, with the
# line of its one use that needs the check (#251).
VAR_NARROWING_REJECTED = {
    "ends_at_assignment": 6, "assignment_does_not_narrow": 5, "compound_ends": 7,
    "loop_assigns": 8, "while_assigns": 8, "while_condition": 7, "nested_loop": 8,
    "continue_assigns": 12, "break_assigns": 11,
    "branch_assigns": 8, "elif_assigns": 8, "else_assigns": 10, "match_assigns": 15,
    "try_assigns_catch": 15, "try_assigns_finally": 14, "catch_assigns_finally": 15,
    "leaving_branch_in_try": 17, "leaving_branch_in_catch": 17, "leaving_branch_before_finally": 16,
    "module_var": 9, "field": 11,
    "nested_branch_assigns": 12, "finally_assigns": 13, "catch_assigns": 13, "inner_finally_assigns": 15,
    "assigned_in_pass": 10,
}


def local_var_narrowing_rejections():
    """A check on a local var ends where an assignment can reach the use (#251).

    The semantic cases assert the code; a wrong program that is rejected for another
    reason, or on another line, would still pass there. Here each file has exactly one
    diagnostic, on the line of the use, so every other read in it is an accepted one."""
    for name, line in VAR_NARROWING_REJECTED.items():
        checked = run("check", "--json", ROOT / "tests" / "semantics" / f"var_narrowing_{name}.spr")
        try:
            found = [(d["code"], d["range"]["start"]["line"] + 1) for d in json.loads(checked.stdout)["diagnostics"]]
        except (json.JSONDecodeError, KeyError, TypeError):
            found = checked.stdout + checked.stderr
        check(f"local-var-narrowing-rejects-{name.replace('_', '-')}", found == [("SPR-TYPE-NULLABLE", line)], found)


def main():
    byte_order_mark()
    local_var_narrowing_rejections()
    text_block_ranges()
    escape_reports_once()
    sealed_variant_lowering()
    yield_values_never_start_with_a_parenthesis()
    string_join_lowering()
    string_equality_lowering()
    generic_compound_assignment()
    java_to_string()
    null_assignment = run("check", "--json", CASES / "java_nonnull_null.spr")
    check("java-null-rejected", null_assignment.returncode != 0 and
          diagnostic_codes(null_assignment) == ["SPR-TYPE-NULL"] and
          "NullPointerException" not in null_assignment.stdout + null_assignment.stderr,
          f"exit={null_assignment.returncode}, {null_assignment.stdout}{null_assignment.stderr}")
    nullable_call = run("check", "--json", CASES / "jvm_null.spr")
    check("java-platform-nullable-checks", nullable_call.returncode != 0 and
          diagnostic_codes(nullable_call) == ["SPR-TYPE-NULLABLE"])
    narrowed = run("run", CASES / "java_nullable_narrowing.spr")
    # The fixture prints the length of the JVM line separator: 2 (CRLF) on Windows.
    check("java-null-check-narrows-result", narrowed.returncode == 0
          and narrowed.stdout.strip() == str(len(os.linesep)),
          f"exit={narrowed.returncode}, {narrowed.stdout}{narrowed.stderr}")
    java_nullable = run("run", CASES / "java_reference_nullable_assignment.spr")
    check("java-reference-result-assigns-to-explicit-nullable", java_nullable.returncode == 0 and
          len(java_nullable.stdout.strip()) == 10,
          f"exit={java_nullable.returncode}, {java_nullable.stdout}{java_nullable.stderr}")
    default_effect = run("check", "--json", CASES / "default_checked_exception.spr")
    check("field-default-effect-propagates", default_effect.returncode != 0 and
          diagnostic_codes(default_effect) == ["SPR-FLOW-THROWS"])
    multiple_effects = run("check", "--json", CASES / "default_multiple_effects.spr")
    check("same-default-effect-reported-once-per-constructor",
          diagnostic_codes(multiple_effects) == ["SPR-FLOW-THROWS"], multiple_effects.stdout)
    override = run("run", CASES / "default_explicit_override.spr")
    check("explicit-constructor-field-skips-default-effect", override.returncode == 0 and
          override.stdout.strip() == "1", f"exit={override.returncode}, {override.stdout}{override.stderr}")
    for fixture in ("unit_field.spr", "unit_param.spr"):
        output = run("check", "--json", CASES / fixture)
        check(f"{fixture}-front-end", output.returncode != 0 and
              diagnostic_codes(output) == ["SPR-TYPE-UNIT"],
              f"exit={output.returncode}, {output.stdout}{output.stderr}")
    unit_collection = run("check", "--json", CASES / "unit_collection.spr")
    check("unit-collection-type-rejected-without-cascade",
          unit_collection.returncode != 0 and diagnostic_codes(unit_collection) == ["SPR-TYPE-UNIT"],
          unit_collection.stdout + unit_collection.stderr)
    fake = run("check", CASES / "fake_generic.spr")
    # v0.8: non-generic types with type arguments report the dedicated
    # generic-arity code instead of the old placeholder TYPE-MISMATCH.
    check("non-generic-type-arguments-rejected", fake.returncode != 0 and
          diagnostic_codes(run("check", "--json", CASES / "fake_generic.spr")) ==
          ["SPR-TYPE-GENERIC-ARITY"] * 3)
    lambda_effect = run("check", "--json", CASES / "jvm_lambda_checked.spr")
    check("checked-exception-in-lambda-rejected-before-javac", lambda_effect.returncode != 0 and
          diagnostic_codes(lambda_effect) == ["SPR-FLOW-THROWS"],
          f"exit={lambda_effect.returncode}, {lambda_effect.stdout}{lambda_effect.stderr}")
    inferred = run("run", CASES / "match_inferred_case.spr")
    check("match-inferred-case-runs", inferred.returncode == 0 and inferred.stdout.strip() == "7",
          f"exit={inferred.returncode}, {inferred.stdout}{inferred.stderr}")

    for command, fixture, name in (
        ("check", CASES / "java_nonnull_null.spr", "json-static-error"),
        ("build", CASES / "jvm_lambda_checked.spr", "json-checked-lambda-error"),
        ("run", CASES / "default_runtime.spr", "json-runtime-error"),
        ("check", CASES / "recursive_visitor.spr", "json-check-success"),
        ("build", CASES / "recursive_visitor.spr", "json-build-success"),
        ("run", CASES / "recursive_visitor.spr", "json-run-success"),
    ):
        _, data = json_result(name, command, fixture,
                              expect_success=name.endswith("success"),
                              expected_code=("SPR-RUNTIME-ERROR" if name == "json-runtime-error"
                                             else "SPR-FLOW-THROWS" if name == "json-checked-lambda-error"
                                             else None))
        if name == "json-runtime-error":
            check("json-runtime-failure-exit", data.get("exitCode") == 1)
        if name == "json-run-success":
            check("json-run-carries-program-output", data.get("programOutput", "").strip() == "14")

    data_value_probe()
    javac_json_probe()
    javac_cache_probe()
    javac_cache_classpath_directory_probe()
    warm_run_probe()
    runtime_classes_probe()
    list_mutation_probe()

    print(f"correctness regressions: {passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
