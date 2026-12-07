"""A command's standard output read as JSON; when it is not JSON, the failure says what it was.

`json.loads(result.stdout)` on its own reports where the text stopped being
JSON and nothing else. An intermittent failure then leaves "line 1 column 7
(char 6)" and no way to see the line (#267). A suite that reads `--json`
output calls `json_output(result)` instead:

    sys.path.insert(0, str(ROOT / "tests" / "support"))
    from json_output import json_output  # noqa: E402
"""
import json
import shlex

LIMIT = 12_000  # characters of one stream kept in a report: its beginning and its end


def _text(stream):
    if isinstance(stream, (bytes, bytearray)):
        return bytes(stream).decode("utf-8", errors="replace")
    return stream


def _stream(name, text):
    if text is None:
        return f"{name}: not captured"
    if not text:
        return f"{name}: empty"
    if len(text) > LIMIT:
        head, tail = text[:LIMIT * 2 // 3], text[-(LIMIT // 3):]
        text = f"{head}\n... {len(text) - len(head) - len(tail)} characters omitted ...\n{tail}"
    return f"--- {name} ---\n{text.rstrip()}"


def _report(error, result, stdout):
    args = getattr(result, "args", None)
    command = shlex.join(map(str, args)) if isinstance(args, (list, tuple)) else str(args)
    lines = [str(error), f"command: {command} (exit status {getattr(result, 'returncode', None)})"]
    if stdout:
        # json counts lines by "\n" alone; repr shows a carriage return, a BOM or a control character.
        lines.append(f"line {error.lineno}: {stdout.split(chr(10))[error.lineno - 1][:500]!r}")
    lines.append(_stream("standard output", stdout))
    lines.append(_stream("standard error", _text(getattr(result, "stderr", None))))
    return "\n".join(lines)


def json_output(result):
    """The JSON that a finished command (subprocess.run with captured output) printed on standard output.

    Output that is not JSON raises the decoder's own error, with the command, its
    exit status and both streams added to the message.
    """
    stdout = _text(result.stdout)
    try:
        return json.loads(stdout)
    except json.JSONDecodeError as error:
        error.args = (_report(error, result, stdout),)
        raise
