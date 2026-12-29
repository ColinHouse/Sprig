"""Run a corpus of independent check --json calls in one test-only JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]


def check_many(paths, *, timeout, syntax_only=False):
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
        if syntax_only:
            args.append("--syntax-only")
        # Also bound the whole process in case it stalls outside a check.
        result = subprocess.run(args, input="".join(f"{p}\n" for p in paths),
                                capture_output=True, text=True, encoding="utf-8",
                                timeout=max(120, timeout * 2))
        if result.returncode or result.stderr:
            raise AssertionError(f"check batch exited {result.returncode}: {result.stderr}")
        fields = result.stdout.split("\0")
        if len(fields) != 2 * len(paths) + 1 or fields[-1]:
            raise AssertionError(f"expected {len(paths)} check results, got {len(fields) // 2}")
        return [subprocess.CompletedProcess(["check", path], int(status), output, "")
                for path, output, status in zip(paths, fields[:-1:2], fields[1::2], strict=True)]
