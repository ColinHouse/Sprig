"""Run a corpus of independent CLI calls in one test-only JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]


def check_many(paths, *, timeout, syntax_only=False):
    flags = ["--syntax-only"] if syntax_only else []
    return command_many([["check", *flags, path] for path in paths], timeout=timeout)


def command_many(commands, *, timeout):
    """Run ordered --json commands. Program execution still uses a fresh child JVM."""
    lines = []
    for command in commands:
        args = [*map(str, command), "--json"]
        if any(any(c in arg for c in "\r\n\0") for arg in args):
            raise ValueError("batch arguments cannot contain line breaks or NUL")
        lines.append("\0".join(args) + "\n")
    build = ROOT / "build"
    classpath = os.pathsep.join(map(str, [build / "sprig-compiler.jar",
                                         build / "deps/*", build / "deps/resolver/*"]))
    with tempfile.TemporaryDirectory(prefix="sprig-check-batch-") as classes:
        subprocess.run(["javac", "-proc:none", "-cp", classpath, "-d", classes,
                        Path(__file__).with_name("CheckBatch.java")], check=True, timeout=60)
        args = ["java", "-Dfile.encoding=UTF-8", "-XX:TieredStopAtLevel=1",
                "-Xlog:disable", "-Xlog:all=warning:stderr", "-XX:+DisplayVMOutputToStderr",
                f"-Dsprig.home={ROOT}", "-cp", classes + os.pathsep + classpath,
                "sprig.compiler.cli.CheckBatch", str(timeout)]
        # Also bound the whole process in case it stalls outside a check.
        result = subprocess.run(args, input="".join(lines),
                                capture_output=True, text=True, encoding="utf-8",
                                timeout=max(120, timeout * 2, len(commands) * 2))
        if result.returncode or result.stderr:
            raise AssertionError(f"CLI batch exited {result.returncode}: {result.stderr}")
        fields = result.stdout.split("\0")
        if len(fields) != 2 * len(commands) + 1 or fields[-1]:
            raise AssertionError(f"expected {len(commands)} command results, got {len(fields) // 2}")
        return [subprocess.CompletedProcess([*command, "--json"], int(status), output, "")
                for command, output, status in zip(commands, fields[:-1:2], fields[1::2], strict=True)]
