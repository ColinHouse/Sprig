#!/usr/bin/env python3
"""Black-box Sprig HTTP contract against a deterministic loopback server."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import json
import socket
import subprocess
import os
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
LIBRARY = ROOT / "libraries" / "sprig-http"


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def handle_error(self, *_args):
        pass

    def reply(self, status, body=b"", headers=()):
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body)))
        # This server answers HTTP/1.0 and closes the connection after every response.
        # The JDK client goes by the Connection header alone: without it, it kept each
        # connection for the next request and could write that request after the close.
        # It sends a GET again by itself, but a POST or PATCH failed now and then with
        # "HTTP transport failure (IOException)".
        self.send_header("Connection", "close")
        self.end_headers()
        if body:
            try:
                self.wfile.write(body)
            except (ConnectionAbortedError, ConnectionResetError, BrokenPipeError):
                pass  # the client gave up first (the timeout case); Windows reports it as an error

    def do_GET(self):
        if self.path == "/unicode":
            self.reply(200, "雪✓".encode("utf-8"), [("Content-Type", "text/plain; charset=utf-8")])
        elif self.path.startswith("/query?"):
            self.reply(200, self.path.encode("ascii"))
        elif self.path == "/loop":
            self.reply(303, b"", [("Location", "loop")])
        elif self.path == "/origin":
            self.reply(301, b"", [("Location", self.server.other + "/request-header")])
        elif self.path == "/status":
            self.reply(418, b"still a response")
        elif self.path == "/headers":
            self.reply(200, b"headers", [("X-Repeat", "one"), ("X-Repeat", "two")])
        elif self.path == "/request-header":
            self.reply(200, self.headers.get("X-Request", "missing").encode("utf-8"))
        elif self.path == "/empty":
            self.reply(204)
        elif self.path == "/invalid-utf8":
            self.reply(200, b"\xff")
        elif self.path == "/slow":
            time.sleep(0.35)
            self.reply(200, b"late")
        elif self.path == "/redirect":
            self.reply(302, b"redirect", [("Location", "/unicode")])
        else:
            self.reply(200, b"get")

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        if self.path == "/keep":
            return self.reply(307, b"", [("Location", "post")])
        if self.path == "/change":
            return self.reply(303, b"", [("Location", "/unicode")])
        if self.path == "/external":
            return self.reply(308, b"", [("Location", self.server.other + "/post")])
        self.reply(200, body, [("X-Echo", self.headers.get("X-Request", "missing"))])

    def do_PATCH(self):
        self.reply(200, b"patch")


SOURCE = '''import "@http/http.spr" as http
import "@std/text.spr" as text
import "@std/process.spr" as process

let base = process.argument(0)
let refused = process.argument(1)
let basic = http.get(base + "/unicode", [], 2000)
print(basic.status == 200)
print(basic.body)
let status = http.get(base + "/status", [], 2000)
print(status.status == 418)
print(status.body)
let custom_headers: List[http.Header] = [http.Header(name="X-Request", value="arrived")]
let header_response = http.get(base + "/request-header", custom_headers, 2000)
print(header_response.body)
let post = http.post_text(base + "/post", "你好 🪴", custom_headers, 2000)
print(post.body)
var post_header = false
for header in post.headers:
    if header.name == "x-echo" and header.value == "arrived":
        post_header = true
print(post_header)
let repeated_response = http.get(base + "/headers", [], 2000)
let repeated: MutableList[String] = []
for header in repeated_response.headers:
    if header.name == "x-repeat":
        repeated.append(header.value)
print(text.join(repeated.toList(), ","))
let empty = http.get(base + "/empty", [], 2000)
print(empty.status == 204)
print("empty=" + empty.body)
let redirect = http.get(base + "/redirect", [], 2000)
print(redirect.status == 302)
print(redirect.body)
assert(repeated_response.header("X-RePeAt") == "one")
assert(repeated_response.header("missing") == null)
assert(http.encode_component("a Z&=+%雪/_.~-") == "a%20Z%26%3D%2B%25%E9%9B%AA%2F_.~-")
let queries = [http.Query(name="a+b", value=" &=%雪"), http.Query(name="a+b", value="")]
let encoded = http.with_query(base + "/query?first=1#here", queries)
let target = "/query?first=1&a%2Bb=%20%26%3D%25%E9%9B%AA&a%2Bb="
assert(encoded == base + target + "#here")
assert(http.get(encoded, [], 2000).body == target)
assert(http.with_query(base, []) == base)
assert(http.with_query(base + "/#", [http.Query(name="id", value="42")]) == base + "/?id=42#")
func follow(path: String, hops: Int) -> String throws Error:
    return http.send(http.Request(method="GET", url=base + path, headers=custom_headers, body=null, timeout_ms=2000, max_redirects=hops)).body
func submit(path: String) -> String throws Error:
    return http.send(http.Request(method="POST", url=base + path, headers=custom_headers, body="text", timeout_ms=2000, max_redirects=1)).body
assert(follow("/redirect", 1) == "雪✓")
assert(follow("/origin", 1) == "missing")
assert(submit("/keep") == "text")
assert(submit("/change") == "雪✓")
try:
    submit("/external")
    assert(false)
catch problem: Error:
    assert(problem.message.contains("origin"))
try:
    follow("/loop", 2)
    assert(false)
catch problem: Error:
    assert(problem.message.contains("limit"))
try:
    follow("/redirect", -1)
    assert(false)
catch problem: Error:
    assert(problem.message.contains("max_redirects"))
let patched = http.send(http.Request(method="PATCH", url=base + "/custom", headers=[], body=null, timeout_ms=2000))
print(patched.status == 200)
print(patched.body)
var invalid_uri = false
try:
    http.get("file:///etc/passwd", [], 2000)
catch problem: Error:
    invalid_uri = problem.message == "HTTP URL must be an absolute http or https URI with a host"
print(invalid_uri)
var malformed_uri = false
try:
    http.get("http://[", [], 2000)
catch problem: Error:
    malformed_uri = problem.message == "Invalid HTTP URI"
print(malformed_uri)
# A port above 65535 is no port: an Error, where the client's own
# IllegalArgumentException once left the call.
var invalid_port = false
try:
    http.get("http://127.0.0.1:99999/", [], 2000)
catch problem: Error:
    invalid_port = problem.message == "HTTP URL port must be at most 65535: 99999"
print(invalid_port)
var invalid_utf8 = false
try:
    http.get(base + "/invalid-utf8", [], 2000)
catch problem: Error:
    invalid_utf8 = problem.message == "HTTP response body is not valid UTF-8"
print(invalid_utf8)
var timed_out = false
try:
    http.get(base + "/slow", [], 40)
catch problem: Error:
    timed_out = problem.message == "HTTP request timed out"
print(timed_out)
var invalid_timeout = false
try:
    http.get(base + "/", [], 0)
catch problem: Error:
    invalid_timeout = problem.message == "HTTP timeout_ms must be greater than zero"
print(invalid_timeout)
var https_accepted = false
try:
    http.get("https://127.0.0.1:" + process.argument(2) + "/refused", [], 1000)
catch problem: Error:
    https_accepted = text.starts_with(problem.message, "HTTP transport failure (")
print(https_accepted)
var connection_failed = false
try:
    http.get(refused, [], 1000)
catch problem: Error:
    connection_failed = text.starts_with(problem.message, "HTTP transport failure (")
print(connection_failed)
# status is an Int, the integer type of everything else: a list of statuses is a List[Int].
let codes: List[Int] = [basic, status, empty, patched].map(fn(response: http.Response) => response.status)
print(codes)
'''


def run(cwd, *args):
    return subprocess.run([str(SPRIG), *map(str, args)], cwd=cwd,
                          text=True, encoding="utf-8", capture_output=True)


def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    other = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.other = f"http://127.0.0.1:{other.server_port}"
    second = threading.Thread(target=other.serve_forever, daemon=True)
    second.start()
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        refused_port = probe.getsockname()[1]
    try:
        with tempfile.TemporaryDirectory(prefix="sprig-http-") as temp:
            project = Path(temp)
            (project / "src").mkdir()
            (project / "sprig.toml").write_text(
                '[project]\nname = "http-consumer"\nversion = "0.1.0"\nlanguage = "0.8"\n\n'
                '[[dependency]]\nname = "http"\npath = "' + str(LIBRARY).replace("\\", "\\\\") + '"\n',
                encoding="utf-8")
            (project / "src/main.spr").write_text(SOURCE, encoding="utf-8")
            resolved = run(project, "resolve")
            assert resolved.returncode == 0, (resolved.stdout, resolved.stderr)
            base = f"http://127.0.0.1:{server.server_port}"
            refused = f"http://127.0.0.1:{refused_port}/refused"
            result = run(project, "run", "src/main.spr", "--", base, refused, str(refused_port))
            assert result.returncode == 0, (result.stdout, result.stderr)
            expected = [
                "true", "雪✓", "true", "still a response", "arrived", "你好 🪴", "true",
                "one,two", "true", "empty=", "true", "redirect", "true", "patch",
                "true", "true", "true", "true", "true", "true", "true", "true",
                "[200, 418, 204, 200]",
            ]
            assert result.stdout.splitlines() == expected, repr(result.stdout)
            api = json.loads(run(project, "api", "@http/http.spr", "--json").stdout)
            response = next(d for d in api["declarations"] if d["name"] == "Response")
            status_type = next(f["type"] for f in response["fields"] if f["name"] == "status")
            assert status_type == "Int", status_type
            probe = ROOT / "tests/http/RedirectTest.java"
            classes = ROOT / "build/classes"
            subprocess.run(["javac", "-cp", classes, "-d", project, probe], check=True)
            subprocess.run(["java", "-cp", os.pathsep.join(map(str, (project, classes))),
                            "sprig.runtime.http.RedirectTest"], check=True)
            print("http: local loopback and redirect policy passed")
    finally:
        other.shutdown()
        other.server_close()
        second.join(timeout=2)
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


if __name__ == "__main__":
    main()
