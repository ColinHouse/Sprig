#!/usr/bin/env python3
"""The build's pinned downloads: when one is asked for again, and what is checked.

scripts/build.py and scripts/internal/fetch-resolver.py download three files and
check each against a pinned checksum. scripts/internal/download_retry.py decides
whether a refused download is asked for again.

1. download_retry.with_retries, called with downloads that fail in chosen ways
   and a sleep that only records: HTTP 429 and 5xx are asked again after a
   pause, a few times; every other failure is raised at once.
2. A copy of fetch-resolver.py in a directory of its own, against a local server
   and a distribution made here and pinned by its own checksums: a refused
   download is fetched again, a missing or wrong one is not, and files that are
   already there (as after a cache restore in CI) are checked against their
   pins before they are used.
3. A copy of build.py refuses an ANTLR JAR that is already there with the wrong
   bytes.

Nothing here reaches the network or the repository's build directory, and no
check is run a second time when it fails."""
import contextlib
import email.message
import email.utils
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts" / "internal"))
import download_retry  # noqa: E402

FAILURES = []
COUNT = 0


def check(name, ok, detail=""):
    """Names are ASCII and details are written in ASCII: standard output may be a console's code page."""
    global COUNT
    COUNT += 1
    print(("pass " if ok else "FAIL ") + name)
    if not ok:
        FAILURES.append(ascii(f"{name}: {detail}")[1:-1])


# ----------------------------------------------------------------------
# 1. with_retries
# ----------------------------------------------------------------------

ADDRESS = "https://repo.example.org/maven2/org/example/thing/1.0/thing-1.0.jar"


def refusal(code, reason="Reason", **headers):
    message = email.message.Message()
    for name, value in headers.items():
        message[name.replace("_", "-")] = value
    return urllib.error.HTTPError(ADDRESS, code, reason, message, None)


class Download:
    """Fails with the given errors in turn, then returns b"bytes"."""

    def __init__(self, *failures):
        self.failures = list(failures)
        self.calls = 0

    def __call__(self):
        self.calls += 1
        if self.failures:
            raise self.failures.pop(0)
        return b"bytes"


def attempt(download, jitter=0.0, **options):
    """with_retries with a sleep that records: (result or the exception, pauses, reports)."""
    pauses, reports = [], []
    try:
        result = download_retry.with_retries(download, sleep=pauses.append, jitter=lambda: jitter,
                                             report=reports.append, **options)
    except Exception as error:  # the checks below name the exception they expect
        result = error
    return result, pauses, reports


def check_with_retries():
    first, second, third = download_retry.PAUSES
    check("pauses-are-three-and-grow", len(download_retry.PAUSES) == 3 and 0 < first < second < third,
          download_retry.PAUSES)

    download = Download()
    result, pauses, reports = attempt(download)
    check("success-is-one-request", result == b"bytes" and download.calls == 1 and not pauses and not reports,
          (result, download.calls, pauses, reports))

    download = Download(refusal(429, "Too Many Requests"))
    result, pauses, reports = attempt(download)
    check("429-is-asked-again", result == b"bytes" and download.calls == 2 and pauses == [first],
          (result, download.calls, pauses))
    check("report-names-host-file-status-and-wait",
          len(reports) == 1 and all(part in reports[0] for part in
                                    ("repo.example.org", "thing-1.0.jar", "429", "Too Many Requests",
                                     f"{first} s", "request 2 of 4")), reports)

    for code in (500, 502, 503, 504, 599):
        download = Download(refusal(code))
        result, pauses, _ = attempt(download)
        check(f"{code}-is-asked-again", result == b"bytes" and download.calls == 2 and pauses == [first],
              (result, download.calls, pauses))

    download = Download(refusal(503), refusal(429), refusal(500))
    result, pauses, reports = attempt(download)
    check("three-refusals-then-the-file", result == b"bytes" and download.calls == 4
          and pauses == [first, second, third] and len(reports) == 3, (result, download.calls, pauses))

    download = Download(*[refusal(429, "Too Many Requests") for _ in range(10)])
    result, pauses, reports = attempt(download)
    check("gives-up-after-four-requests", isinstance(result, urllib.error.HTTPError) and result.code == 429
          and download.calls == 4 and pauses == [first, second, third], (result, download.calls, pauses))

    for code in (400, 401, 403, 404, 410, 418):
        download = Download(refusal(code))
        result, pauses, reports = attempt(download)
        check(f"{code}-is-raised-at-once", isinstance(result, urllib.error.HTTPError) and result.code == code
              and download.calls == 1 and not pauses and not reports, (result, download.calls, pauses))

    # No network, a refused connection, a timeout: the build says so immediately.
    for name, error in (("no-network", urllib.error.URLError("nodename nor servname provided")),
                        ("connection-refused", ConnectionRefusedError(61, "Connection refused")),
                        ("timeout", TimeoutError("timed out"))):
        download = Download(error)
        result, pauses, reports = attempt(download)
        check(f"{name}-is-raised-at-once", result is error and download.calls == 1 and not pauses and not reports,
              (result, download.calls, pauses))

    # The checksum is checked by the caller; wrong bytes are never fetched again.
    mismatch = RuntimeError("Pinned library SHA-256 mismatch: thing-1.0.jar")
    download = Download(mismatch)
    result, pauses, _ = attempt(download)
    check("checksum-mismatch-is-raised-at-once", result is mismatch and download.calls == 1 and not pauses,
          (result, download.calls, pauses))

    # Retry-After, as seconds or as a date, replaces the planned pause.
    download = Download(refusal(429, Retry_After="2"))
    result, pauses, _ = attempt(download)
    check("retry-after-seconds-is-the-pause", result == b"bytes" and pauses == [2], pauses)

    download = Download(refusal(503, Retry_After="0"))
    result, pauses, _ = attempt(download)
    check("retry-after-zero-still-waits-a-second", result == b"bytes" and pauses == [1], pauses)

    # The date has whole seconds and the clock moves between writing and reading it.
    later = email.utils.formatdate(time.time() + 90, usegmt=True)
    download = Download(refusal(429, Retry_After=later))
    result, pauses, _ = attempt(download)
    check("retry-after-date-is-the-pause", result == b"bytes" and len(pauses) == 1 and 45 <= pauses[0] <= 91, pauses)

    earlier = email.utils.formatdate(time.time() - 300, usegmt=True)
    download = Download(refusal(429, Retry_After=earlier))
    result, pauses, _ = attempt(download)
    check("retry-after-date-in-the-past-waits-a-second", result == b"bytes" and pauses == [1], pauses)

    # A date whose offset no clock has: Python 3.12 and 3.13 raise OverflowError for it, 3.14 a ValueError.
    absurd = "Mon, 01 Jan 2029 00:00:00 +99999999999999999999"
    for name, value in (("word", "soon"), ("empty", ""), ("negative", "-5"), ("fraction", "1.5"),
                        ("superscript-digit", "\u00b2"), ("absurd-date", absurd)):
        download = Download(refusal(429, Retry_After=value))
        result, pauses, _ = attempt(download)
        check(f"retry-after-{name}-falls-back-to-the-plan", result == b"bytes" and pauses == [first],
              (result, pauses))

    # A server that asks for longer than the build waits is not asked again.
    limit = download_retry.LONGEST_WAIT
    download = Download(refusal(429, Retry_After=str(limit + 1)))
    result, pauses, reports = attempt(download)
    check("retry-after-beyond-the-limit-is-raised-at-once",
          isinstance(result, urllib.error.HTTPError) and download.calls == 1 and not pauses
          and len(reports) == 1 and str(limit + 1) in reports[0] and "not asked again" in reports[0],
          (result, download.calls, pauses, reports))
    download = Download(refusal(429, Retry_After=str(limit)))
    result, pauses, _ = attempt(download)
    check("retry-after-at-the-limit-is-waited", result == b"bytes" and pauses == [limit], pauses)
    # A number too long for a float, and one too long for Python to convert at all.
    for digits in (400, 5000):
        download = Download(refusal(429, Retry_After="9" * digits))
        result, pauses, reports = attempt(download)
        check(f"retry-after-of-{digits}-digits-is-raised-at-once",
              isinstance(result, urllib.error.HTTPError) and result.code == 429 and download.calls == 1
              and not pauses and len(reports) == 1 and "not asked again" in reports[0],
              (result, download.calls, pauses, reports))

    # The pause is spread, so jobs refused together do not come back together;
    # it is never shorter than planned or than the server asked.
    download = Download(refusal(429), refusal(429, Retry_After="10"))
    result, pauses, _ = attempt(download, jitter=1.0)
    check("pause-is-spread-upwards-only", result == b"bytes" and pauses == [first * 1.5, 15.0], pauses)
    spread = []
    for _ in range(20):
        download_retry.with_retries(Download(refusal(429)), sleep=spread.append, report=lambda message: None)
    check("default-jitter-keeps-the-pause-within-half-again", len(spread) == 20
          and all(first <= pause < first * 1.5 for pause in spread) and len(set(spread)) > 1, spread)

    # A caller may plan other pauses; none means one request.
    download = Download(refusal(503), refusal(503))
    result, pauses, _ = attempt(download, pauses=(7,))
    check("pauses-are-a-parameter", isinstance(result, urllib.error.HTTPError) and download.calls == 2
          and pauses == [7], (result, download.calls, pauses))
    download = Download(refusal(503))
    result, pauses, _ = attempt(download, pauses=())
    check("no-pauses-is-one-request", isinstance(result, urllib.error.HTTPError) and download.calls == 1
          and not pauses, (result, download.calls, pauses))

    # An error without headers or an address (urllib allows both) is still handled.
    bare = urllib.error.HTTPError(None, 503, "Service Unavailable", None, None)
    download = Download(bare)
    result, pauses, reports = attempt(download)
    check("error-without-headers-or-address", result == b"bytes" and pauses == [first] and "503" in reports[0],
          (result, pauses, reports))


def check_report():
    """A plain line; in GitHub Actions a warning annotation, so a retried download shows on the run."""
    def printed(message, actions):
        """What report writes to a standard output that, like a legacy console, encodes ASCII only."""
        saved = os.environ.pop("GITHUB_ACTIONS", None)
        if actions:
            os.environ["GITHUB_ACTIONS"] = "true"
        raw = io.BytesIO()
        output = io.TextIOWrapper(raw, encoding="ascii", errors="strict", newline="\n")
        try:
            with contextlib.redirect_stdout(output):
                download_retry.report(message)
            output.flush()
        finally:
            os.environ.pop("GITHUB_ACTIONS", None)
            if saved is not None:
                os.environ["GITHUB_ACTIONS"] = saved
        return raw.getvalue().decode("ascii")

    check("report-is-one-plain-line", printed("asked again", False) == "asked again\n", printed("asked again", False))
    annotated = printed("asked again", True)
    check("report-is-a-warning-in-actions", annotated.startswith("::warning title=") and annotated.endswith("::asked again\n")
          and annotated.count("\n") == 1, annotated)
    # A reason phrase comes from the server: it cannot end the workflow command or start another,
    # and one the console cannot encode does not stop the build while it reports.
    hostile = printed("50% off\r\n::error::injected", True)
    check("report-escapes-workflow-command-data", hostile.count("\n") == 1 and "%25" in hostile
          and "%0D%0A::error::injected" in hostile, hostile)
    try:
        foreign = printed("answered HTTP 503 (Service indisponible \u00e0 Paris \u4e2d)", False)
    except UnicodeError as error:
        foreign = repr(error)
    check("report-writes-what-the-console-cannot-encode-as-escapes",
          foreign == "answered HTTP 503 (Service indisponible \\xe0 Paris \\u4e2d)\n", foreign)


# ----------------------------------------------------------------------
# 2. fetch-resolver.py against a local server
# ----------------------------------------------------------------------

class Site:
    """A local HTTP server: files by path, and for a path the refusals to answer first."""

    def __init__(self):
        self.files = {}
        self.refusals = {}
        self.requests = []
        site = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                site.requests.append(self.path)
                headers = {}
                if site.refusals.get(self.path):
                    status, headers = site.refusals[self.path].pop(0)
                    body = b"refused"
                elif self.path in site.files:
                    status, body = 200, site.files[self.path]
                else:
                    status, body = 404, b"not here"
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


INSIDE = b"library inside the distribution " * 64
OUTSIDE = b"library fetched on its own " * 8
LICENSES = {"LICENSE": b"license text\n", "NOTICE": b"notice text\n", "inside.license": b"license of inside\n"}


def distribution():
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as archive:
        archive.writestr("dist-1.0/lib/inside-1.0.jar", INSIDE)
        archive.writestr("dist-1.0/lib/unused-1.0.jar", b"not listed, not extracted")
        archive.writestr("dist-1.0/lib/inside.license", LICENSES["inside.license"])
        archive.writestr("dist-1.0/LICENSE", LICENSES["LICENSE"])
        archive.writestr("dist-1.0/NOTICE", LICENSES["NOTICE"])
    return data.getvalue()


class Checkout:
    """scripts/internal of a checkout with only the fetch script, its retry module and a pin file for `site`."""

    def __init__(self, directory, site, sha512=None):
        self.root = Path(directory)
        internal = self.root / "scripts" / "internal"
        internal.mkdir(parents=True)
        for name in ("fetch-resolver.py", "download_retry.py"):
            shutil.copy2(ROOT / "scripts" / "internal" / name, internal / name)
        archive = distribution()
        site.files = {"/dist-1.0-bin.zip": archive, "/outside-1.0.jar": OUTSIDE}
        (internal / "resolver-libraries.json").write_text(json.dumps({
            "distribution": "dist-1.0",
            "url": site.base + "/dist-1.0-bin.zip",
            "sha512": sha512 or hashlib.sha512(archive).hexdigest(),
            "jars": {"inside-1.0.jar": hashlib.sha256(INSIDE).hexdigest(),
                     "outside-1.0.jar": hashlib.sha256(OUTSIDE).hexdigest()},
            "external": {"outside-1.0.jar": site.base + "/outside-1.0.jar"},
        }), encoding="utf-8")
        self.resolver = self.root / "build" / "deps" / "resolver"

    def fetch(self, **variables):
        # The plain report, and no proxy between this process and 127.0.0.1.
        env = {name: value for name, value in os.environ.items() if name != "GITHUB_ACTIONS"}
        env["no_proxy"] = env["NO_PROXY"] = "127.0.0.1"
        env.update(variables)
        return subprocess.run([sys.executable, str(self.root / "scripts/internal/fetch-resolver.py")],
                              capture_output=True, text=True, encoding="utf-8", env=env)

    def complete(self):
        return ((self.resolver / "inside-1.0.jar").read_bytes() == INSIDE
                and (self.resolver / "outside-1.0.jar").read_bytes() == OUTSIDE
                and sorted(path.name for path in self.resolver.glob("*.jar")) == ["inside-1.0.jar", "outside-1.0.jar"]
                and all((self.resolver / "legal" / name).read_bytes() == text for name, text in LICENSES.items()))


def check_fetch_resolver():
    refused_once = {"/dist-1.0-bin.zip": [(429, {"Retry-After": "1"})], "/outside-1.0.jar": [(503, {"Retry-After": "1"})]}
    site = Site()
    try:
        with tempfile.TemporaryDirectory(prefix="sprig build downloads ") as directory:
            checkout = Checkout(directory, site)
            site.refusals = {path: list(answers) for path, answers in refused_once.items()}
            started = time.monotonic()
            result = checkout.fetch()
            seconds = time.monotonic() - started
            output = result.stdout + result.stderr
            check("refused-downloads-are-fetched-again", result.returncode == 0 and checkout.complete(), output)
            check("each-file-was-asked-for-twice", site.requests == ["/dist-1.0-bin.zip", "/dist-1.0-bin.zip",
                                                                    "/outside-1.0.jar", "/outside-1.0.jar"], site.requests)
            check("each-refusal-is-reported", "answered HTTP 429" in result.stdout and "answered HTTP 503" in result.stdout
                  and result.stdout.count("request 2 of 4") == 2, output)
            # Retry-After: 1 gives a pause of 1 to 1.5 s, printed as 1 or 2; the plan's first pause prints as 5 to 8.
            check("the-server's-wait-was-used", len(re.findall(r"request 2 of 4 in [12] s\.", result.stdout)) == 2
                  and seconds >= 2.0, (seconds, output))

            # What a cache restore leaves: every file present. Nothing is downloaded, and
            # that is decided by the files' checksums, not by their presence.
            site.requests.clear()
            result = checkout.fetch()
            check("present-files-need-no-download", result.returncode == 0 and site.requests == [] and checkout.complete(),
                  (result.stdout + result.stderr, site.requests))
            # The script finds its retry module itself, also when Python leaves the script's directory off the path.
            result = checkout.fetch(PYTHONSAFEPATH="1")
            check("fetch-resolver-runs-with-pythonsafepath", result.returncode == 0 and site.requests == [],
                  (result.stdout + result.stderr, site.requests))
            site.requests.clear()
            (checkout.resolver / "inside-1.0.jar").write_bytes(INSIDE + b"changed")
            result = checkout.fetch()
            check("a-present-jar-with-other-bytes-is-replaced", result.returncode == 0 and checkout.complete()
                  and site.requests == ["/dist-1.0-bin.zip", "/outside-1.0.jar"], (result.stdout + result.stderr, site.requests))
            site.requests.clear()
            (checkout.resolver / "legal" / "LICENSE").unlink()
            result = checkout.fetch()
            check("a-missing-license-is-fetched", result.returncode == 0 and checkout.complete()
                  and site.requests == ["/dist-1.0-bin.zip", "/outside-1.0.jar"], (result.stdout + result.stderr, site.requests))
            site.requests.clear()
            (checkout.resolver / "other-2.0.jar").write_bytes(b"from another version")
            result = checkout.fetch()
            check("an-unlisted-jar-is-refused", result.returncode != 0 and "Unexpected resolver JARs" in result.stderr
                  and site.requests == [], (result.stdout + result.stderr, site.requests))

        with tempfile.TemporaryDirectory(prefix="sprig build downloads ") as directory:
            checkout = Checkout(directory, site)
            site.requests.clear()
            del site.files["/dist-1.0-bin.zip"]
            result = checkout.fetch()
            check("a-missing-file-is-asked-for-once", result.returncode != 0 and site.requests == ["/dist-1.0-bin.zip"]
                  and "HTTP Error 404" in result.stderr and "request 2" not in result.stdout + result.stderr
                  and not list(checkout.resolver.glob("*.jar")), (result.stdout + result.stderr, site.requests))

        with tempfile.TemporaryDirectory(prefix="sprig build downloads ") as directory:
            checkout = Checkout(directory, site, sha512="0" * 128)
            site.requests.clear()
            result = checkout.fetch()
            check("wrong-bytes-are-asked-for-once", result.returncode != 0 and site.requests == ["/dist-1.0-bin.zip"]
                  and "SHA-512 mismatch" in result.stderr and not list(checkout.resolver.glob("*.jar")),
                  (result.stdout + result.stderr, site.requests))
    finally:
        site.close()


# ----------------------------------------------------------------------
# 3. build.py and an ANTLR JAR that is already there
# ----------------------------------------------------------------------

def check_build_refuses_wrong_antlr():
    sys.path.insert(0, str(ROOT / "scripts"))
    import build  # noqa: E402
    with tempfile.TemporaryDirectory(prefix="sprig build downloads ") as directory:
        root = Path(directory)
        (root / "scripts" / "internal").mkdir(parents=True)
        shutil.copy2(ROOT / "scripts" / "build.py", root / "scripts" / "build.py")
        shutil.copy2(ROOT / "scripts" / "internal" / "download_retry.py", root / "scripts" / "internal" / "download_retry.py")
        present = root / "build" / "deps" / build.ANTLR_NAME
        present.parent.mkdir(parents=True)
        present.write_bytes(b"restored, but not the pinned JAR")
        env = {name: value for name, value in os.environ.items() if name != "ANTLR_JAR"}
        result = subprocess.run([sys.executable, str(root / "scripts" / "build.py")],
                                capture_output=True, text=True, encoding="utf-8", env=env)
        check("a-present-antlr-jar-with-other-bytes-fails-the-build",
              result.returncode == 1 and "ANTLR checksum mismatch: expected " + build.ANTLR_SHA256 in result.stderr
              and "Downloading" not in result.stdout, result.stdout + result.stderr)
        check("nothing-was-built-from-it", sorted(path.name for path in (root / "build").iterdir()) == ["deps"]
              and not (root / "bin").exists(), sorted(path.name for path in root.rglob("*")))
        result = subprocess.run([sys.executable, str(root / "scripts" / "build.py")],
                                capture_output=True, text=True, encoding="utf-8", env=dict(env, PYTHONSAFEPATH="1"))
        check("build-runs-with-pythonsafepath", result.returncode == 1 and "ANTLR checksum mismatch" in result.stderr,
              result.stdout + result.stderr)


def main():
    check_with_retries()
    check_report()
    check_fetch_resolver()
    check_build_refuses_wrong_antlr()
    print(f"build downloads: {COUNT - len(FAILURES)} checks passed, {len(FAILURES)} failed")
    for failure in FAILURES:
        print("  " + failure)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
