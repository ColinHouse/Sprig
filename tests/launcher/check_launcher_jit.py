#!/usr/bin/env python3
"""The launchers' JVM options: the JIT a command gets, and where the JVM's own messages go.

Short commands start with the C1 JIT; `sprig lsp` keeps tiered compilation. A
stand-in `java` first on PATH records the arguments the platform launcher
passes, so that part checks the launcher itself without starting a JVM.

Standard output is a contract: `--json` prints one JSON document on it, a
program's output is the program's, and `sprig lsp` speaks JSON-RPC on it. A
JVM writes the warnings of its own logging and its own output there unless it
is told otherwise, and one such line made `check --json` unreadable (#267). The
second part starts real JVMs that are made to print both, and reads each stream.
"""
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests" / "support"))
from json_output import json_output  # noqa: E402

LAUNCHER = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
C1 = "-XX:TieredStopAtLevel=1"
# In this order: the first turns the JVM's logging off (its default is warnings
# on standard output), the second turns warnings on again on standard error.
OWN_MESSAGES = ["-Xlog:disable", "-Xlog:all=warning:stderr", "-XX:+DisplayVMOutputToStderr"]

# Two ways to make a JVM print something of its own on every start, given to
# the `java` launcher of each JVM through JDK_JAVA_OPTIONS:
# a young generation whose initial size is above its maximum is a warning of
# the JVM's logging ("[0.004s][warning][gc,ergo] NewSize (65536k) is greater
# than ..."), and the JVM goes on with the larger size;
# -XX:+PrintCommandLineFlags prints one line of flags on the JVM's own output.
LOGGED_WARNING = ("-XX:NewSize=64m -XX:MaxNewSize=32m",
                  re.compile(r"^\[[^\]]*\]\[warning *\]\[gc,ergo *\] NewSize ", re.MULTILINE))
OWN_OUTPUT = ("-XX:+PrintCommandLineFlags", re.compile(r"^-XX:.*-XX:\+PrintCommandLineFlags", re.MULTILINE))


def java_arguments(fake_bin, *args):
    env = dict(os.environ, PATH=str(fake_bin) + os.pathsep + os.environ.get("PATH", ""))
    result = subprocess.run([str(LAUNCHER), *args], env=env, capture_output=True, text=True, timeout=60)
    assert result.returncode == 0 and not result.stderr, (args, result.stdout, result.stderr)
    return result.stdout.split()


def sends_own_messages_to_standard_error(arguments):
    """The three options, in their order, before the main class."""
    positions = [arguments.index(option) if option in arguments else -1 for option in OWN_MESSAGES]
    return (-1 not in positions and positions == sorted(positions)
            and positions[-1] < arguments.index("sprig.compiler.cli.Main"))


def started(*args, cwd, options):
    """One launcher run whose JVMs (the compiler's, and a program's) all get `options`."""
    env = {name: value for name, value in os.environ.items() if name not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    env["JDK_JAVA_OPTIONS"] = options
    return subprocess.run([str(LAUNCHER), *args], cwd=cwd, env=env, capture_output=True, text=True,
                          encoding="utf-8", timeout=300)


def check_real_jvms(work):
    (work / "case.spr").write_text('print("hello")\n', encoding="utf-8")
    for what, (options, printed) in (("a warning of the JVM's logging", LOGGED_WARNING),
                                     ("the JVM's own output", OWN_OUTPUT)):
        def shown(result):
            return (what, result.args[1:], result.returncode, result.stdout, result.stderr)

        # The compiler's JVM: standard output is the JSON document and nothing else.
        checked = started("check", "case.spr", "--json", cwd=work, options=options)
        assert json_output(checked)["diagnostics"] == [] and checked.returncode == 0, shown(checked)
        # The JVM did print it, on standard error: a JDK that stops printing it
        # needs another way to cause it, or these checks would pass on nothing.
        assert len(printed.findall(checked.stderr)) == 1, shown(checked)

        # A program's JVM: standard output is what the program printed.
        ran = started("run", "case.spr", cwd=work, options=options)
        assert ran.returncode == 0 and ran.stdout == "hello\n", shown(ran)
        assert len(printed.findall(ran.stderr)) == 2, shown(ran)  # the compiler's JVM, then the program's
        captured = started("run", "case.spr", "--json", cwd=work, options=options)
        envelope = json_output(captured)
        assert envelope["programOutput"].replace("\r\n", "\n") == "hello\n", shown(captured)
        assert len(printed.findall(envelope.get("programErrorOutput", "").replace("\r\n", "\n"))) == 1, shown(captured)


def check_cds(work):
    """Create at most one archive, even when the first checks race with the LSP."""
    work = work.resolve()
    (work / "case.spr").write_text("print(42)\n", encoding="utf-8")
    env = {k: v for k, v in os.environ.items() if k not in (
        "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "SPRIG_JAVAC_CACHE")}
    base = work / "cache with spaces"
    cache_var = "LOCALAPPDATA" if os.name == "nt" else "XDG_CACHE_HOME"
    env[cache_var] = str(base)

    def launch(args):
        proc = subprocess.run([str(LAUNCHER), *args], cwd=work, env=env,
                              input="", capture_output=True, text=True, timeout=90)
        assert not proc.stderr, (args, proc.stdout, proc.stderr)
        if args[0] == "lsp":
            # EOF without shutdown is allowed to return a nonzero status.
            assert not proc.stdout, proc.stdout
        else:
            assert proc.returncode == 0 and not json_output(proc)["diagnostics"], proc
        return proc

    def parallel():
        with ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(launch, [["check", "case.spr", "--json"]] * 3 + [["lsp", "--stdio"]]))

    # Dynamic AppCDS needs a base archive. Some JDKs (including Temurin on
    # Intel macOS) ship without one. Exercise the real launcher's fallback,
    # then run all the archive checks on a private image of the same JDK.
    probe = subprocess.run(["java", "-Xshare:on", "-version"], env=env, capture_output=True, timeout=60)
    if probe.returncode != 0:
        fallback = work / "without base"
        env[cache_var] = str(fallback)
        parallel()
        assert not list(fallback.rglob("*.jsa")), probe.stderr
        print("launcher CDS: check and LSP started without a base archive")
        image = work / "runtime"
        subprocess.run(["jlink", "--add-modules", "java.se,jdk.compiler,jdk.httpserver,jdk.zipfs,jdk.unsupported",
                        "--generate-cds-archive", "--output", str(image)], env=env, check=True, timeout=300)
        env["JAVA_HOME"] = str(image)
        env["PATH"] = str(image / "bin") + os.pathsep + env["PATH"]
        env[cache_var] = str(base)
    parallel()
    archives = list((base / "sprig/cli").rglob("*.jsa"))
    assert len(archives) == 1 and archives[0].stat().st_size > 0, archives
    parallel()
    # JDK 21 publishes a read-only archive. Only change the temporary fixture.
    archives[0].chmod(0o600)
    archives[0].write_bytes(b"stale archive")
    parallel()
    # An existing file instead of a cache directory also works when running as root.
    blocked = work / "no directory"
    blocked.write_bytes(b"keep")
    env[cache_var] = str(blocked)
    parallel()
    assert blocked.read_bytes() == b"keep"
    if os.name != "nt" and os.getuid() != 0:
        readonly = work / "readonly"
        readonly.mkdir(mode=0o555)
        try:
            env[cache_var] = str(readonly)
            parallel()
            assert not list(readonly.iterdir())
        finally:
            readonly.chmod(0o700)
    env[cache_var] = str(work / "disabled")
    env["SPRIG_JAVAC_CACHE"] = "off"
    launch(["run", "case.spr", "--json"])
    assert not list((work / "disabled").rglob("*.jsa"))
    print("launcher CDS: parallel cold, warm, corrupt, unwritable and disabled starts passed")


def main():
    with tempfile.TemporaryDirectory(prefix="sprig-fake-java-") as temp:
        fake = Path(temp)
        if os.name == "nt":
            (fake / "java.cmd").write_bytes(b"@echo %*\r\n")
        else:
            script = fake / "java"
            script.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n', encoding="utf-8", newline="\n")
            script.chmod(0o755)
        for command in ("version", "check", "run", "test", "fmt"):
            arguments = java_arguments(fake, command)
            assert C1 in arguments and arguments[-1] == command, (command, arguments)
            assert sends_own_messages_to_standard_error(arguments), (command, arguments)
        server = java_arguments(fake, "lsp", "--stdio")
        assert C1 not in server and "-XX:+TieredCompilation" in server, server
        assert server[-3:] == ["sprig.compiler.cli.Main", "lsp", "--stdio"], server
        assert sends_own_messages_to_standard_error(server), server
    print("launcher JIT: short commands use C1 only; the language server keeps tiered compilation")
    with tempfile.TemporaryDirectory(prefix="sprig-jvm-messages-") as temp:
        check_real_jvms(Path(temp))
        check_cds(Path(temp))
    print("JVM messages: a logged warning and the JVM's own output reach standard error from the compiler's JVM "
          "and from a program's; standard output stays the JSON document or the program's output")


if __name__ == "__main__":
    main()
