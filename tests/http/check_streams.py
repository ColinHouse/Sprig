"""Scoped HTTP and SSE in both directions. Loopback sockets only."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import json
import shutil
import sys
import tempfile
import threading
import time
import urllib.request

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "web"))
from http_support import ROOT, command, request, server


class Feed(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        assert self.path == "/binary"
        body = self.rfile.read(int(self.headers["Content-Length"]))
        self.send_response(200)
        self.send_header("X-Body", "binary")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/ack":
            self.server.ack.set()
            self.send_response(204)
            self.end_headers()
            return
        if self.path == "/redirect":
            self.send_response(307)
            self.send_header("Location", "/events")
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("X-line", "ready")
        self.end_headers()
        if self.path == "/lines":
            self.wfile.write("hi\r雪\r\n\nbye".encode())
        elif self.path == "/events":
            self.wfile.write("\ufeff: hello\r\nid: 42\nevent: one\ndata: a\ndata: 雪\n\n".encode())
            # No second event until the first has been handled by the client.
            if not self.server.ack.wait(10):
                return
            # The stream may outlive the budget for receiving the headers.
            time.sleep(2.2)
            self.wfile.write(b"id: ignored\x00id\ndata:\n\nid\ndata: ok\n\n" b"data: incomplete")
        elif self.path == "/oversize":
            self.wfile.write(b"data: 1\ndata: 2\n\n")
        elif self.path == "/invalid":
            self.wfile.write(b"\xf0\x9f\n")
        elif self.path in self.server.closed:
            if self.path != "/headers":
                self.wfile.write(b"start\n")
            self.connection.settimeout(12)
            try:
                closed = self.connection.recv(1) == b""
            except ConnectionError:
                closed = True
            if closed:
                self.server.closed[self.path].set()
        else:
            raise AssertionError(self.path)


def check_client(project):
    with ThreadingHTTPServer(("127.0.0.1", 0), Feed) as host:
        host.ack = threading.Event()
        host.closed = {p: threading.Event() for p in ("/stop", "/throw", "/headers", "/idle", "/cancel")}
        thread = threading.Thread(target=host.serve_forever, daemon=True)
        thread.start()
        try:
            output = command(project, "run", "src/client.spr", "--", f"http://127.0.0.1:{host.server_port}")
            assert output == "client passed\n", output
            for path, closed in host.closed.items():
                assert closed.wait(4), f"{path} response was left open"
        finally:
            host.ack.set()
            host.shutdown()
            thread.join(5)
    print("HTTP client: binary, event framing, timeouts, cancellation and close passed")


def check_server(project):
    with server(project, entry="src/events.spr") as base:
        data = b"\x00\xff\x80\x01"
        with urllib.request.urlopen(base + "/binary", data=data, timeout=5) as reply:
            assert reply.headers["Content-Type"] == "application/octet-stream"
            assert reply.headers["X-Body"] == "binary"
            assert reply.read() == data
        api = json.loads(request(base, "/openapi.json")[2])["paths"]
        assert "application/octet-stream" in api["/binary"]["post"]["requestBody"]["content"]
        assert "text/event-stream" in api["/stream"]["get"]["responses"]["200"]["content"]
        assert request(base, "/text", "POST", data)[0] == 400
        assert request(base, "/binary", "POST", b"123456789")[0] == 413
        with urllib.request.urlopen(base + "/stream", timeout=5) as stream:
            assert stream.headers["Content-Type"].startswith("text/event-stream")
            assert stream.headers["Cache-Control"] == "no-cache"
            assert stream.headers["X-Test"] == "events"
            assert stream.readline() == b"event: news\n"
            assert stream.readline() == b"id: 7\n"
            assert stream.readline() == b"data: a\n"
            assert stream.readline() == "data: 雪\n".encode()
            assert stream.readline() == b"\n"
            # An ordinary request served during this open stream releases the writer.
            assert request(base, "/safe")[0] == 503
            assert request(base, "/ack")[2] == "ok"
            assert stream.read() == b"data: last\n\n"
        assert request(base, "/safe")[2] == "data: safe\n\ndata: also safe\n\n"
    print("HTTP server: binary, body limit, incremental flush and safe event fields passed")
    with server(project, entry="src/events.spr") as base:
        output = command(project, "run", "src/together.spr", "--", base)
        assert output == "together passed\n", output
    print("Sprig client and server: two-way binary and SSE passed")


def main():
    with tempfile.TemporaryDirectory(prefix="sprig streams ") as folder:
        project = Path(folder)
        (project / "src").mkdir()
        manifest = '[project]\nname = "streams"\nversion = "0.1.0"\nlanguage = "0.8"\nentry = "src/client.spr"\n'
        for name in ("http", "web"):
            package = ROOT / "libraries" / ("sprig-" + name)
            manifest += f'\n[[dependency]]\nname = "{name}"\npath = {json.dumps(str(package))}\n'
        (project / "sprig.toml").write_text(manifest, encoding="utf-8")
        for name in ("client", "events", "together"):
            shutil.copyfile(HERE / (name + ".spr"), project / "src" / (name + ".spr"))
        command(project, "resolve", "--offline")
        check_client(project)
        check_server(project)


if __name__ == "__main__":
    main()
