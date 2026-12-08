"""Shared deterministic local HTTP fixture using the normal streaming Sprig CLI."""
from contextlib import contextmanager
import http.client
import os
from pathlib import Path
import queue
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
SPRIG = ROOT / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")


def command(project, *args):
    result = subprocess.run([str(SPRIG), *map(str, args)], cwd=project, capture_output=True,
                            text=True, encoding="utf-8", timeout=90)
    assert result.returncode == 0, result.stdout + result.stderr
    return result.stdout


@contextmanager
def server(project, build=None, entry=None, arguments=()):
    args = [str(SPRIG), "run"]
    if entry:
        args.append(entry)
    if arguments:
        args += ["--", *map(str, arguments)]
    proc = subprocess.Popen(args, cwd=project, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8")
    lines = queue.Queue()
    captured = []

    def reader():
        for line in proc.stdout:
            captured.append(line)
            lines.put(line)
        lines.put(None)

    thread = threading.Thread(target=reader, daemon=True)
    thread.start()
    port = None
    try:
        # The application reports its bound ephemeral port only after start().
        while True:
            try:
                line = lines.get(timeout=30)
            except queue.Empty:
                raise AssertionError("server readiness timeout: " + "".join(captured))
            assert line is not None, "server exited: " + "".join(captured)
            if line.startswith("PORT="):
                port = int(line.removeprefix("PORT="))
                yield "http://127.0.0.1:" + str(port)
                break
    finally:
        if os.name == "nt":
            # Terminating sprig.cmd alone would orphan the compiler and program JVMs.
            subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], capture_output=True)
            # taskkill returns once TerminateProcess was issued to each process of the
            # tree, not once they have gone; the program's listening socket is closed
            # during its teardown a moment later. Give that teardown a bounded time, so
            # the caller's orphan check sees a server that is still alive, not one that
            # is still dying.
            deadline = time.time() + 5
            while port is not None and time.time() < deadline:
                with socket.socket() as probe:
                    probe.settimeout(1)
                    if probe.connect_ex(("127.0.0.1", port)) != 0:
                        break
                time.sleep(0.1)
        else:
            proc.terminate()
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)
        proc.stdout.close()
        thread.join(timeout=2)


def request(base, path, method="GET", body=None, headers=None):
    data = body.encode("utf-8") if isinstance(body, str) else body
    req = urllib.request.Request(base + path, data=data, headers=headers or {}, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=5)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, response.headers, response.read().decode("utf-8")


def chunked(base, path, parts):
    """A POST whose body goes out in chunks, so the request declares no length."""
    connection = http.client.HTTPConnection("127.0.0.1", int(base.rsplit(":", 1)[1]), timeout=5)
    try:
        connection.request("POST", path, body=iter(parts), headers={"Transfer-Encoding": "chunked"},
                           encode_chunked=True)
        response = connection.getresponse()
        return response.status, response.headers, response.read().decode("utf-8")
    finally:
        connection.close()


def declared_only(base, path, length):
    """The head of a POST that declares a body of `length` bytes; the body is never sent."""
    with socket.create_connection(("127.0.0.1", int(base.rsplit(":", 1)[1])), timeout=10) as connection:
        connection.sendall(f"POST {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: {length}\r\n\r\n"
                           .encode("ascii"))
        response = http.client.HTTPResponse(connection, method="POST")
        response.begin()
        return response.status, response.read().decode("utf-8")
