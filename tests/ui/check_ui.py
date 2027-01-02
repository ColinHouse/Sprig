"""Exercise typed events over real loopback HTTP, without a browser or a CDN."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from http.client import HTTPConnection
from pathlib import Path
import json
import re
import shutil
import sys
import tempfile
from urllib.parse import urlencode, urlsplit

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests/web"))
from http_support import command, server


def fetch(base, path="/", cookie="", form=None, **headers):
    port = urlsplit(base).port
    if cookie:
        headers["Cookie"] = cookie
    body = None
    if form is not None:
        headers.setdefault("Origin", base)
        headers.setdefault("Content-Type", "application/x-www-form-urlencoded")
        body = urlencode(form) if isinstance(form, dict) else form
    with closing(HTTPConnection("127.0.0.1", port, timeout=8)) as conn:
        conn.request("POST" if body is not None else "GET", path, body, headers)
        response = conn.getresponse()
        return response.status, response.headers, response.read().decode("utf-8")


def page(base, cookie=""):
    status, headers, html = fetch(base, cookie=cookie)
    assert status == 200 and headers.get_content_type() == "text/html", (status, html[:200])
    assert "no-store" in headers["Cache-Control"]
    # no-referrer would send Origin: null on a real same-origin POST.
    assert headers["Referrer-Policy"] == "same-origin"
    assert "frame-ancestors 'none'" in headers["Content-Security-Policy"]
    if not cookie:
        assert "HttpOnly" in headers["Set-Cookie"] and "SameSite=Strict" in headers["Set-Cookie"]
        cookie = headers["Set-Cookie"].split(";")[0]
    actions = re.findall(r'<form [^>]*action="(/event/[^"]+)"', html)
    return cookie, html, actions


def counter(project):
    with server(project, entry="src/counter.spr") as base:
        cookie, html, actions = page(base)
        assert "<title>Counter &amp; &lt;events&gt;</title>" in html
        assert "Count 0" in html and len(actions) == 2
        other = page(base)[0]
        assert other != cookie
        assert fetch(base, Host="other.example")[0] == 403
        icon_status, _, icon = fetch(base, "/favicon.ico")
        assert icon_status == 204 and not icon
        assert fetch(base, "/docs")[0] == 404
        assert fetch(base, "/openapi.json")[0] == 404
        assert fetch(base, "/ui.css")[1].get_content_type() == "text/css"
        assert "clipboard" in fetch(base, "/ui.js")[2]
        files = re.findall(r'href="(/download/[^"]+)"', html)
        assert len(files) == 3 and "Save &lt;CSV&gt;" in html
        link, bad, broken = files
        state, headers, body = fetch(base, broken, cookie)
        assert state == 500 and "Content-Disposition" not in headers and "private source path" not in body
        assert fetch(base, link)[0] == 403
        assert fetch(base, link, other)[0] == 409
        assert fetch(base, link, cookie, Origin="http://other.example")[0] == 403
        assert fetch(base, link + "99", cookie)[0] == 400
        state, headers, data = fetch(base, link, cookie)
        assert state == 200 and data == "count\r\n0\r\n"
        assert headers["Content-Disposition"] == 'attachment; filename="totals.csv"'
        assert headers.get_content_type() == "text/csv" and headers["X-Content-Type-Options"] == "nosniff"
        assert "no-store" in headers["Cache-Control"]
        state, headers, data = fetch(base, bad, cookie)
        assert state == 200 and data == "ok" and headers.get_content_type() == "text/plain"
        assert "X" not in headers and headers["Content-Disposition"] == 'attachment; filename="download.txt"'
        add = actions[1]
        assert fetch(base, add, form={})[0] == 403
        assert fetch(base, add, other, {})[0] == 409
        assert fetch(base, add, cookie, {}, Origin="http://other.example")[0] == 403
        assert fetch(base, add, cookie, {}, Origin="null")[0] == 403
        assert fetch(base, add, cookie, "x=%ff")[0] == 400
        assert fetch(base, add.rsplit("/", 1)[0] + "/99", cookie, {})[0] == 400
        assert fetch(base, add, cookie, "x=1", **{"Content-Type": "text/plain"})[0] == 400
        assert fetch(base, add, cookie)[0] == 404
        with ThreadPoolExecutor(2) as pool:
            both = list(pool.map(lambda _: fetch(base, add, cookie, {}), range(2)))
        assert sorted(x[0] for x in both) == [303, 409], both
        assert next(headers for status, headers, _ in both if status == 303)["Location"] == "/"
        assert fetch(base, add, cookie, {})[0] == 409
        assert fetch(base, link, cookie)[0] == 409
        _, html, actions = page(base, cookie)
        updated = re.search(r'href="(/download/[^"]+)"', html)[1]
        assert fetch(base, updated, cookie)[2] == "count\r\n1\r\n"
        assert "Count 1" in html and "Count 0" in page(base, other)[1]
        assert fetch(base, actions[0], cookie, {})[0] == 303
        assert "Count 0" in page(base, cookie)[1]


def action_for(html, caption):
    for action, body in re.findall(r'<form [^>]*action="(/event/[^"]+)"[^>]*>(.*?)</form>', html, re.S):
        if ('type="search"' in body if caption == "search" else
                re.search(r'<button type="submit"[^>]*>' + re.escape(caption) + r'(?: \d+)?</button>', body)):
            return action
    raise AssertionError(f"missing {caption!r} form in {html[:700]}")


def board(project):
    with server(project) as base:
        cookie, html, _ = page(base)
        assert "Gateboard" in html and "sample.log" in html and "Sample data" in html and "8m 42s" in html
        assert "Gradle plugin" in html and "Java interop" in html and "Slower 5" in html
        assert 'open><summary>' in html
        def send(caption, args=None):
            nonlocal html
            action = action_for(html, caption)
            status, _, result = fetch(base, action, cookie, args or {})
            assert status == 303, (status, result[:500])
            html = page(base, cookie)[1]

        send("Failed")
        assert "generic argument bound" in html and "Project dependencies</span>" not in html
        send("All")
        send("search", {"q": "grADLe"})
        assert "Gradle plugin</span>" in html and "Java interop</span>" not in html
        send("search", {"q": "not a gate"})
        assert "No gates match" in html
        send("search", {"q": ""})
        send("Duration ↓")
        assert html.index("Java interop</span>") < html.index("Gradle plugin</span>")
        send("Open log", {"log": "invalid"})
        assert 'role="alert"' in html and "No timed gates" in html and "sample.log" in html

        attack = '<script>alert(2)</script>'
        raw = ("test: 2 jobs in parallel (2 at a time), then 1 serial\r\n"
               "== Native files == ok (11.2s)\r\n"
               "FAIL: runtime emoji.spr (1.5s)\r\n" + attack + "\n  こんにちは 🌿\n"
               "-- serial group (1 jobs, one at a time) --\n"
               "== Gradle & <plugin> == ok (42.7s)\n"
               "summary: 42 gates/cases passed, 1 failed\nfailed: runtime emoji.spr\n"
               "slowest:\n     42.7s  Gradle & <plugin>\nwall time: 65.2s with --jobs 2\n")
        send("Open log", {"log": raw, "log.file": 'test "<run>".log'})
        assert "sample.log" not in html and "Sample data" not in html and "test &quot;&lt;run&gt;&quot;.log" in html
        assert attack not in html and "&lt;script&gt;alert(2)&lt;/script&gt;" in html and "こんにちは 🌿" in html
        assert "1m 05s" in html and "Gradle &amp; &lt;plugin&gt;" in html and ">42</span>" in html
        assert "All 3" in html and "Failed 1" in html and "slowest:" not in html and "serial group" not in html
        assert html.index("Gradle &amp; &lt;plugin&gt;</span>") < html.index("Native files</span>")
        before = ("2026-12-30T14:05:01.1234567Z == Native files == ok (9.1s)\n"
                  "== Gradle & <plugin> == ok (50.7s)\nwall time: 69.2s with --jobs 2\n")
        send("Compare", {"log": before, "log.file": "prior.log"})
        assert "+2.1s" in html and "−8.0s" in html and "Slower 1" in html and "prior.log" in html
        send("Slower")
        assert "Native files</span>" in html and "Gradle &amp; &lt;plugin&gt;</span>" not in html
        send("Compare", {"log": "== not a measurement == ok (-9.9s)"})
        assert "No timed gates" in html and "prior.log" in html
        send("Open log", {"log": "== file with spaces == ok (0.0s)\nline\n"})
        assert "Incomplete log" in html and "0.0s" in html and "prior.log" not in html
        send("Open log", {"log": "== x == ok (1.0s)\n== x == FAIL (1.1s)"})
        assert "more than once" in html and "file with spaces" in html

        # Narrow screens show four bars and wide screens at most eighteen.
        # The chart label must be true at both sizes, and the table keeps all rows.
        send("Open log", {"log": "".join(f"== Gate {i} == ok ({i}.0s)\n" for i in range(1, 22))})
        assert "Slowest gates" in html and "All 21" in html
        assert html.count('class="ui-stack bar"') == 18 and "Gate 1</span>" in html


def main():
    with tempfile.TemporaryDirectory(prefix="sprig ui ") as folder:
        root = Path(folder)
        project = root / "examples/gateboard"
        (project / "src").mkdir(parents=True)
        (project / "sprig.toml").write_text('[project]\nname="counter"\nversion="0.1.0"\nlanguage="0.8"\n'
            'source="src"\nentry="src/counter.spr"\n[[dependency]]\nname="ui"\npath="../../libraries/sprig-ui"\n')
        shutil.copy(ROOT / "tests/ui/counter.spr", project / "src/counter.spr")
        for name in ["sprig-ui", "sprig-web"]:
            library = ROOT / "libraries" / name
            if library.exists():
                shutil.copytree(library, root / "libraries" / name, ignore=shutil.ignore_patterns("sprig.lock", "sprig-build"))
        command(project, "resolve", "--offline")
        counter(project)
        shutil.copy(ROOT / "examples/gateboard/sprig.toml", project / "sprig.toml")
        shutil.copytree(ROOT / "examples/gateboard/src", project / "src", dirs_exist_ok=True)
        shutil.copytree(ROOT / "examples/gateboard/tests", project / "tests")
        shutil.copy(ROOT / "tests/ui/controls_test.spr", project / "tests")
        command(project, "resolve", "--offline")
        result = json.loads(command(project, "test", "--offline", "--json"))
        assert result["summary"] == {"passed": 2, "failed": 0, "total": 2}, result
        outputs = {Path(row["path"]).name: row["programOutput"].splitlines() for row in result["tests"]}
        assert "5 passed, 0 failed" in outputs["controls_test.spr"], outputs
        assert outputs["sorting_test.spr"] == [
            "ok exact UTF-8 limit after line ending conversion",
            "ok reverse keeps every filter and query",
            "ok sorting twice keeps filters and dismisses errors",
            "3 passed, 0 failed",
        ], outputs
        board(project)
    print("UI passed: headless sessions, nested components, typed actions, session isolation, stale pages, HTML escaping and Gateboard logs")


if __name__ == "__main__":
    main()
