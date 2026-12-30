"""Run a corpus of independent CLI calls in one test-only JVM."""
import base64
from concurrent.futures import ThreadPoolExecutor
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
    return dispatch_many([[*args, "--json"] for args in commands], timeout=timeout)


def dispatch_many(commands, *, timeout, jobs=1):
    """Batch independent CLI commands, retaining status, both streams and input order."""
    if not commands:
        return []
    if jobs < 1:
        raise ValueError("jobs must be positive")
    lines = []
    for command in commands:
        args = list(map(str, command))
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
        jobs = min(jobs, len(commands))

        def worker(index):
            chunk = lines[index::jobs]
            result = subprocess.run(args, input="".join(chunk), capture_output=True, text=True,
                                    encoding="utf-8", timeout=max(120, timeout * 2, len(chunk) * 2))
            if result.returncode or result.stderr:
                raise AssertionError(f"CLI batch exited {result.returncode}: {result.stderr}")
            records = result.stdout.splitlines()
            if len(records) != len(chunk):
                raise AssertionError(f"expected {len(chunk)} command results, got {len(records)}")
            return records

        with ThreadPoolExecutor(max_workers=jobs) as pool:
            chunks = list(pool.map(worker, range(jobs)))

    def decode(stream):
        return base64.b64decode(stream, validate=True).decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")

    output = []
    for i, command in enumerate(commands):
        status, stdout, stderr = chunks[i % jobs][i // jobs].split("\t")
        output.append(subprocess.CompletedProcess(command, int(status), decode(stdout), decode(stderr)))
    return output
