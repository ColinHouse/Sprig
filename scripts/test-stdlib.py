#!/usr/bin/env python3
"""Focused JVM behavior contracts for the small practical standard layer."""
import argparse
import os
from pathlib import Path
import stat
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]

def check_automation(launcher):
    """Only touch the sandbox, including when checking links out of the tree."""
    import sys
    with tempfile.TemporaryDirectory(prefix="sprig automation ") as temp:
        base = Path(temp).resolve()
        tree = base / "tree"
        target = base / "outside"
        target.mkdir()
        tree.mkdir()
        (tree / "nested").mkdir()
        (target / "keep").write_text("keep", encoding="utf-8")
        try:
            (tree / "link").symlink_to(target, target_is_directory=True)
        except (NotImplementedError, OSError):
            if os.name != "nt":
                raise
        # Exercise the root guard through its *non-mutating* entry point.
        classes = ROOT / "build/classes"
        subprocess.run(["javac", "-cp", classes, "-d", base, ROOT / "tests/stdlib/RemovalGuard.java"], check=True)
        subprocess.run(["java", "-cp", os.pathsep.join(map(str, (base, classes))),
                        "sprig.runtime.host.RemovalGuard"], cwd=base, check=True)
        result = subprocess.run(
            [launcher, "run", str(ROOT / "tests/stdlib/automation.spr"), "--",
             str(base), sys.executable], cwd=base,
            env=dict(os.environ, SPRIG_PARENT_TEST="inherited", SPRIG_TEST_TMPDIR=str(base)),
            text=True, encoding="utf-8", capture_output=True, timeout=40)
        assert result.returncode == 0, (result.stdout, result.stderr)
        assert not tree.exists() and (target / "keep").read_text(encoding="utf-8") == "keep"
        assert not list(base.glob("sprig-process-*")), list(base.iterdir())


def check_process_io(launcher):
    """Standard input, standard error and exit status of @std/process.spr, through real pipes."""
    import json
    source = str(ROOT / 'tests/stdlib/process_io.spr')

    def run(mode, *extra, stdin=b'', as_json=False):
        command = [launcher, 'run', source] + (['--json'] if as_json else []) + ['--', mode, *extra]
        result = subprocess.run(command, cwd=ROOT, input=stdin, capture_output=True)
        # Bytes in, bytes out: line endings and UTF-8 are part of the contract.
        return result.returncode, result.stdout.decode('utf-8').replace('\r\n', '\n'), \
            result.stderr.decode('utf-8').replace('\r\n', '\n')

    # read_line: LF and CRLF end a line, text is UTF-8, the last line needs no ending, null at the end.
    code, out, err = run('line', stdin='first\r\n第二行 😀\n\nlast'.encode('utf-8'))
    assert (code, err) == (0, ''), (code, out, err)
    assert out.splitlines() == [
        '1 [first] 5: 102 105 114 115 116',
        '2 [第二行 😀] 5: 31532 20108 34892 32 128512',
        '3 [] 0:',
        '4 [last] 4: 108 97 115 116',
        'end after 4', 'true', '0',
    ], repr(out)
    code, out, err = run('line')
    assert (code, out.splitlines(), err) == (0, ['end after 0', 'true', '0'], ''), (code, out, err)
    # read_lines: every remaining line, no element for the final line ending, then nothing left.
    code, out, err = run('lines', stdin=b'a\nb\r\n\nc\n')
    assert (code, out.splitlines(), err) == (0, ['4', '[a]', '[b]', '[]', '[c]', '0'], ''), (code, out, err)
    code, out, err = run('lines', stdin=b'a\rb')  # a lone CR ends a line too
    assert (code, out.splitlines(), err) == (0, ['2', '[a]', '[b]', '0'], ''), (code, out, err)
    # read_all after read_line: the rest, with its line endings unchanged (13 10 is CR LF).
    code, out, err = run('rest', stdin=b'head\r\ntail\r\nx')
    assert (code, out.splitlines(), err) == (0, ['[head]', '7: 116 97 105 108 13 10 120'], ''), (code, out, err)
    # Bytes that are not UTF-8 are an Error, never a replacement character.
    code, out, err = run('lines', stdin=b'ok\n\xff\xfe\n')
    assert code == 1 and out == '' and 'Cannot read standard input: it is not valid UTF-8' in err, (code, out, err)

    # print_error goes to standard error; exit flushes and sets the status the run command forwards.
    code, out, err = run('fail')
    assert (code, out, err) == (3, 'before\n', 'problem: 说明 😀\n'), (code, out, err)
    code, out, err = run('ok')
    assert (code, out, err) == (0, 'done\n', 'note\n'), (code, out, err)
    code, out, err = run('status', '255')
    assert (code, out, err) == (255, '', ''), (code, out, err)
    code, out, err = run('status', '300')
    assert code == 1 and 'SPR-RUNTIME-EXCEPTION' in err \
        and 'Exit status must be between 0 and 255: 300' in err, (code, out, err)

    # --json: standard error is carried next to programOutput, and standard input is empty.
    code, out, err = run('fail', as_json=True)
    envelope = json.loads(out)
    assert code == 3 and envelope['exitCode'] == 3, (code, out, err)
    assert envelope['programOutput'].replace('\r\n', '\n') == 'before\n', envelope
    assert envelope['programErrorOutput'].replace('\r\n', '\n') == 'problem: 说明 😀\n', envelope
    assert [d['code'] for d in envelope['diagnostics']] == ['SPR-PROGRAM-EXIT'], envelope
    code, out, err = run('lines', stdin=b'not delivered\n', as_json=True)
    envelope = json.loads(out)
    assert code == 0 and envelope['programOutput'].replace('\r\n', '\n') == '0\n0\n', (code, out, err)
    assert 'programErrorOutput' not in envelope, envelope

def check_atomic_write(launcher):
    """atomic_write_utf8 keeps the permissions of the file it replaces, gives a new file the
    permissions write_utf8 gives it (the umask's), and writes through a symbolic link: the
    link stays and its target is replaced atomically (#209). Windows has no POSIX permissions
    and needs privileges for links, so there only the written text is checked."""
    posix = os.name != 'nt'
    with tempfile.TemporaryDirectory(prefix='sprig std atomic ') as work:
        root = Path(work)
        real = root / 'real'
        real.mkdir()
        plain, fresh = root / 'plain.txt', root / 'fresh.txt'
        kept = {}   # a file the write replaces -> the permissions it must keep
        links = {}  # a link the write goes through -> the file it must reach
        if posix:
            for path, mode in ((root / 'shared.txt', 0o664), (root / 'private.txt', 0o600),
                               (root / 'script.sh', 0o755), (real / 'target.txt', 0o644),
                               (real / 'chained.txt', 0o604)):
                path.write_text('old', encoding='utf-8')
                path.chmod(mode)
                kept[path] = mode
            (root / 'link.txt').symlink_to(Path('real') / 'target.txt')
            links[root / 'link.txt'] = real / 'target.txt'
            (real / 'middle.txt').symlink_to('chained.txt')
            (root / 'chain.txt').symlink_to(Path('real') / 'middle.txt')
            links[root / 'chain.txt'] = real / 'chained.txt'
            (root / 'dangling.txt').symlink_to(Path('real') / 'missing.txt')
            links[root / 'dangling.txt'] = real / 'missing.txt'
        paths = [plain, fresh] + [path for path in kept if path.parent == root] + list(links)
        # A umask that no default shares: a new file gets rw-r----- (0640), so it can be told
        # apart from both rw------- and rw-r--r--, and a kept 0664 or 0604 cannot come from it.
        result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/atomic_write.spr'), '--', *map(str, paths)],
                                cwd=ROOT, text=True, encoding='utf-8', capture_output=True,
                                preexec_fn=(lambda: os.umask(0o027)) if posix else None)
        assert result.returncode == 0 and result.stdout == '', (result.stdout, result.stderr)
        for path in [plain, fresh, *kept, *links.values()]:
            assert path.read_text(encoding='utf-8') == 'written ✓', path
        leftovers = [path.name for path in root.rglob('*') if path.name.endswith('.tmp')]
        assert leftovers == [], leftovers
        if not posix:
            return

        def mode(path):
            return stat.S_IMODE(os.lstat(path).st_mode)
        assert mode(plain) == 0o640, oct(mode(plain))
        assert mode(fresh) == mode(plain), oct(mode(fresh))
        for path, expected in kept.items():
            assert not path.is_symlink() and mode(path) == expected, (path, oct(mode(path)))
        for link, reached in links.items():
            assert link.is_symlink() and reached.is_file() and not reached.is_symlink(), (link, reached)
        assert os.readlink(root / 'link.txt') == str(Path('real') / 'target.txt')
        assert (real / 'middle.txt').is_symlink()
        # A dangling link's target is created as a new file, as write_utf8 creates it.
        assert mode(real / 'missing.txt') == 0o640, oct(mode(real / 'missing.txt'))

def check_read_only_target(launcher):
    """A rename needs only the directory's write permission, yet atomic_write_utf8 does not
    replace a file the process may not write: like write_utf8, it fails with "access denied"
    and writes nothing, also when a symbolic link leads to that file. Windows needs privileges
    for links, so there only the file itself is checked. A process that may write a read-only
    file anyway (root, as in some CI containers) cannot show the failure and skips the check."""
    posix = os.name != 'nt'
    with tempfile.TemporaryDirectory(prefix='sprig std read-only ') as work:
        root = Path(work)
        locked = root / 'locked.txt'
        targets = [locked]
        if posix:
            (root / 'real').mkdir()
            targets.append(root / 'real' / 'locked target.txt')
            (root / 'locked link.txt').symlink_to(Path('real') / 'locked target.txt')
        for path in targets:
            path.write_text('old', encoding='utf-8')
            path.chmod(0o444 if posix else stat.S_IREAD)
        try:
            if os.access(locked, os.W_OK):
                print('stdlib: read-only target check skipped: this process may write a read-only file')
                return
            # atomic_write.spr writes the first path with write_utf8 and the others atomically.
            paths = [locked, locked] + ([root / 'locked link.txt'] if posix else [])
            result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/atomic_write.spr'), '--',
                                     *map(str, paths)],
                                    cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
            assert result.returncode == 0, (result.stdout, result.stderr)
            assert result.stdout.splitlines() == [f'cannot write {path}: access denied' for path in paths], \
                result.stdout
            for path in targets:
                assert path.read_text(encoding='utf-8') == 'old', path
                if posix:
                    assert stat.S_IMODE(os.lstat(path).st_mode) == 0o444, path
            if posix:
                assert (root / 'locked link.txt').is_symlink()
            leftovers = [path.name for path in root.rglob('*') if path.name.endswith('.tmp')]
            assert leftovers == [], leftovers
        finally:
            for path in targets:
                path.chmod(stat.S_IREAD | stat.S_IWRITE)

def check_host_errors(launcher):
    """A path no file system can hold, a replacement the pattern cannot serve, a date out of
    range and too many decimals are Errors with messages of their own; each once left the
    standard module as a Java exception that catch problem: Error does not catch."""
    with tempfile.TemporaryDirectory(prefix='sprig std host errors ') as work:
        (Path(work) / 'ok.txt').write_text('still here', encoding='utf-8')
        result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/host_errors.spr')], cwd=work,
                                text=True, encoding='utf-8', capture_output=True)
        assert result.returncode == 0, (result.stdout, result.stderr)
        bad = 'bad\x00name.txt'
        assert result.stdout.splitlines() == [
            f'read: cannot read {bad}: it is not a valid path',
            f'read lines: cannot read {bad}: it is not a valid path',
            f'write: cannot write {bad}: it is not a valid path',
            f'atomic write: cannot write {bad}: it is not a valid path',
            f'make directory: cannot create directory {bad}: it is not a valid path',
            f'copy from: cannot copy {bad} to copy.txt: the source is not a valid path',
            f'copy to: cannot copy ok.txt to {bad}: the target is not a valid path',
            f'move from: cannot move {bad} to moved.txt: the source is not a valid path',
            f'move to: cannot move ok.txt to {bad}: the target is not a valid path',
            f'remove: cannot remove {bad}: it is not a valid path',
            f'list: cannot list {bad}: it is not a valid path',
            f'walk: cannot list {bad}: it is not a valid path',
            f'join base: cannot join {bad} and x: the base is not a valid path',
            f'join child: cannot join data and {bad}: the child is not a valid path',
            f'normalize: cannot normalize {bad}: it is not a valid path',
            f'file name: cannot take the file name of {bad}: it is not a valid path',
            f'absolute: cannot make {bad} absolute: it is not a valid path',
            'false false false true',
            'still here',
            # regex.replace_all: four replacements Java refuses, then one it takes
            'true', 'true', 'true', 'true', 'ok [a]bc',
            'plus days: date out of range: 2026-01-01 plus 500000000000 days',
            'minus days: date out of range: 2026-01-01 plus -500000000000 days',
            'plus every day: date out of range: 2026-01-01 plus 9223372036854775807 days',
            'plus a day: ok 2027-01-01',
            'fixed 3000000000: fixed decimals must be at most 100: 3000000000',
            'fixed 2147483647: fixed decimals must be at most 100: 2147483647',
            'fixed 101: fixed decimals must be at most 100: 101',
            'fixed 100: ok 102',
        ], repr(result.stdout)


def check_parent_through_link(launcher):
    """Where a file goes is decided as the system decides it: "linkdir/.." is the parent of
    the directory the link leads to, not the directory that holds the link. The parent check
    once removed ".." from the text first and then looked in the wrong place, so a write
    through a relative link inside a linked directory failed, and so did a target written
    with such a "..". Windows needs privileges for links, so this runs on POSIX systems."""
    if os.name == 'nt':
        return
    with tempfile.TemporaryDirectory(prefix='sprig std link parent ') as work:
        root = Path(work).resolve()
        (root / 'real' / 'deep').mkdir(parents=True)
        (root / 'real' / 'other').mkdir()
        (root / 'ok.txt').write_text('copied', encoding='utf-8')
        (root / 'spare.txt').write_text('moved', encoding='utf-8')
        (root / 'linkdir').symlink_to(Path('real') / 'deep')
        (root / 'real' / 'deep' / 'hop.txt').symlink_to(Path('..') / 'other' / 'reached.txt')
        result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/link_parent.spr'), '--', str(root)],
                                cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
        assert result.returncode == 0, (result.stdout, result.stderr)
        assert result.stdout.splitlines() == [
            'write: ok', 'copy: ok', 'move: ok', 'atomic write: ok',
            'write beside the link: cannot write ROOT/linkdir/../missing/x.txt: the parent directory does not exist',
        ], result.stdout
        other = root / 'real' / 'other'
        assert {path.name: path.read_text(encoding='utf-8') for path in other.iterdir()} == {
            'written.txt': 'written', 'copied.txt': 'copied', 'moved.txt': 'moved', 'reached.txt': 'reached'}
        assert (root / 'real' / 'deep' / 'hop.txt').is_symlink() and not (root / 'spare.txt').exists()
        assert not (root / 'other').exists() and not (root / 'missing').exists()


def check_process_cancel(launcher):
    """A task cancelled inside process.run leaves nothing running: the process it started is
    stopped together with that process's own children, as when a run times out. Only the
    process itself was stopped once, and its children went on. POSIX only: the check reads
    a process id that a shell wrote."""
    if os.name == 'nt':
        return
    import time
    with tempfile.TemporaryDirectory(prefix='sprig std process cancel ') as work:
        pid_file = Path(work) / 'sleep.pid'
        result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/process_cancel.spr'), '--', str(pid_file)],
                                cwd=ROOT, text=True, encoding='utf-8', capture_output=True, timeout=120)
        assert result.returncode == 0, (result.stdout, result.stderr)
        assert result.stdout.splitlines() == ['cancelled: true', '2'], result.stdout
        pid = int(pid_file.read_text(encoding='utf-8'))

        def running():
            try:
                os.kill(pid, 0)
            except ProcessLookupError:
                return False
            except PermissionError:
                return True
            # A stopped process stays in the table until its parent has collected it.
            state = subprocess.run(['ps', '-o', 'stat=', '-p', str(pid)], capture_output=True, text=True).stdout.strip()
            return bool(state) and not state.startswith('Z')
        try:
            deadline = time.monotonic() + 10
            while running() and time.monotonic() < deadline:
                time.sleep(0.05)
            assert not running(), f'the sleep started by the cancelled run is still running (pid {pid})'
        finally:
            if running():
                os.kill(pid, 9)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--launcher', type=Path, default=ROOT / 'bin' / ('sprig.cmd' if os.name == 'nt' else 'sprig'))
    options = parser.parse_args()
    launcher = str(options.launcher.resolve())
    with tempfile.TemporaryDirectory(prefix='sprig std space ') as work:
        environment = dict(os.environ, SPRIG_HOST_TEST='host environment ✓')
        environment.pop('SPRIG_HOST_UNSET_TEST', None)
        host = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/host.spr'), '--', str(Path(work) / 'nested')], cwd=ROOT, env=environment, text=True, encoding='utf-8', capture_output=True)
        expected = '你好\nSprig\ntrue\ntrue\n1\n3\n3\ntrue\ntrue\ntrue\nhost environment ✓\n1\ntrue\ntrue\ntrue\ntrue\ntrue\ntrue\ntrue\n'
        assert host.returncode == 0, host.stderr
        assert host.stdout == expected, repr(host.stdout)
        assert (Path(work) / 'nested/héllo.txt').read_text(encoding='utf-8') == '你好\nSprig'
    with tempfile.TemporaryDirectory(prefix='sprig std file errors ') as work:
        data = Path(work) / 'data'
        (data / 'sub').mkdir(parents=True)
        (data / 'ok.txt').write_text('café', encoding='utf-8')
        (data / 'input.bin').write_bytes(b'\xff\xfe\x00bad')
        (data / 'exists.txt').write_text('x', encoding='utf-8')
        errors = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/file_errors.spr')], cwd=work, text=True, encoding='utf-8', capture_output=True)
        assert errors.returncode == 0, errors.stderr
        assert errors.stdout.splitlines() == [
            'read ok: ok café',
            'read missing: cannot read data/missing.txt: no such file',
            'read directory: cannot read data: it is a directory',
            'read invalid: cannot read data/input.bin: not valid UTF-8',
            'read lines missing: cannot read data/missing.txt: no such file',
            'write missing parent: cannot write data/no-such-dir/out.txt: the parent directory does not exist',
            'write directory: cannot write data/sub: it is a directory',
            'atomic missing parent: cannot write data/no-such-dir/out.txt: the parent directory does not exist',
            'make dir over file: cannot create directory data/exists.txt: a file with that name already exists',
            'copy missing: cannot copy data/missing.txt to data/copy.txt: the source does not exist',
            'copy onto existing: cannot copy data/ok.txt to data/exists.txt: the target already exists',
            "copy into missing dir: cannot copy data/ok.txt to data/nowhere/copy.txt: the target's parent directory does not exist",
            'copy directory: cannot copy data/sub to data/copy2: the source is a directory',
            'move missing: cannot move data/missing.txt to data/moved.txt: the source does not exist',
            'remove missing: cannot remove data/missing.txt: no such file',
            'remove directory: cannot remove data/sub: it is a directory',
            'list missing: cannot list data/missing: no such directory',
            'list file: cannot list data/ok.txt: it is not a directory',
            'walk missing: cannot list data/missing: no such directory',
            'file name of root: cannot take the file name of /: a root has none',
            '2',
        ], repr(errors.stdout)
    check_atomic_write(launcher)
    check_read_only_target(launcher)
    check_parent_through_link(launcher)
    check_host_errors(launcher)
    check_process_cancel(launcher)
    result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/json.spr')], cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    expected = '{"ok":true,"nested":[null,12.50,"a\\nb",{"x":-2e3}]}\n"你好"\nrejected trailing comma\nrejected duplicate key\nrejected leading zero\nrejected trailing text\n'
    assert result.returncode == 0, result.stderr
    assert result.stdout == expected, repr(result.stdout)
    edges = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/json_edges.spr')], cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert edges.returncode == 0, edges.stderr
    lines = edges.stdout.splitlines()
    assert lines[0] == 'invalid JSON rejected=19'
    assert lines[1] == '[-0,0.0,1E+2,-9223372036854775809]'
    import json
    assert json.loads(lines[2]) == '\b\f\t\r\n\x00/\\"'
    independently_built_depth_128 = '[' * 128 + 'null' + ']' * 128
    assert lines[3:11] == [
        'true',
        'parse depth 128 accepted=128',
        f'depth-128 output length={len(independently_built_depth_128)}',
        'parse depth 129 rejected=true',
        f'serialize depth 128 accepted={len(independently_built_depth_128)}',
        'serialize depth 129 rejected=true',
        'supplementary pair="' + json.loads('"\\ud83d\\ude00"') + '"',
        'escaped duplicate rejected=true',
    ]
    assert lines[11] == 'large exponent=1e9999'
    assert lines[12:14] == ['serializer rejected invalid number', 'serializer rejected duplicate keys']
    # A token cut short by the end of the text fails at its own offset; one that
    # ends exactly at the end is read. 東 makes the offsets code points.
    assert lines[14:] == [
        'JSON at code point offset 0: expected true',
        'JSON at code point offset 1: expected null',
        'JSON at code point offset 5: expected false',
        'JSON at code point offset 5: expected ]',
        'JSON at code point offset 4: expected :',
        'JSON at code point offset 6: expected }',
        'JSON at code point offset 5: expected true',
        'JSON at code point offset 0: expected true',
        'JSON at code point offset 2: expected ]',
        'parsed true',
        'parsed [null]',
        'parsed {"東":false}',
    ], repr(lines[14:])
    lookup = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/json_lookup.spr')], cwd=ROOT,
                            text=True, encoding='utf-8', capture_output=True)
    assert lookup.returncode == 0, (lookup.stdout, lookup.stderr)
    assert lookup.stdout.splitlines() == [
        'Missing', 'Found:null', 'Found:false', 'Found:0', 'Found:""',
        'Found:{"x":1}', 'Found:"值"', 'Missing', 'object unchanged',
        'wrong-kind=5', 'duplicate lookup rejected=2', 'parser duplicates unchanged']
    math_result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/math.spr')],
                                 cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert math_result.returncode == 0, (math_result.stdout, math_result.stderr)
    assert math_result.stdout.splitlines() == [
        '0', '17', '17', '3', '7', '-1', '0', '1', '10', '0', '5',
        '1', '-2', '-2', '1', '0', '1', '3', '1000',
        '3037000499', '3037000499', '3037000498',
        'clamp rejected', 'division rejected', 'negative sqrt rejected',
    ], repr(math_result.stdout)
    lists_result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/lists.spr')],
                                  cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert lists_result.returncode == 0, (lists_result.stdout, lists_result.stderr)
    assert lists_result.stdout.splitlines() == [
        'water', 'bread', 'tea', 'coffee', 'cake',
        'tea', 'coffee', 'water', 'cake', 'bread',
        'drink 3 750', 'food 2 650',
        '[-0.0, 0.0, 1.0, 2.5, NaN]',
        '3', 'NaN 1', '0.0 2', 'NaN 1',
        '0', '0', '16',
        # find: first match in list order, null when none, stops at the match
        'bread', 'true', '5', '2',
        # any, all: empty-list answers and where each stops
        'true', 'false', 'false', 'true', '2',
        'true', 'false', 'true', 'false', '2',
        # count, sum, sum_by
        '3', '0', '6', '0', '1400', '0',
        # sorted: a new list, input unchanged, the order of MutableList.sort()
        '[apple, apple, fig, pear]', '[pear, apple, fig, apple]', '[-0.0, 0.0, 1.0, 2.5, NaN]', '0',
        # rethrows: a throwing lambda makes the helper call throw; the first
        # bad value ends the try block
        '850', '2', '[100, 300, 450]', '850', '100', 'true', 'caught not a number: x',
        # max, min: null for an empty list, the order of sorted, the first of equal
        # items (Decimal 2.50 and 2.5 compare equal, as do 1 and 1.0)
        '9', '2', 'pear', 'apple', 'true', 'NaN', '-0.0', '0.0', '-0.0', '2.50', '1',
        # max_by, min_by: largest and smallest key, the first of equal keys, one
        # key call per item, null for an empty list, rethrows
        'cake water', 'cake tea', 'true', '12', '3', '-0.0', '450', 'caught not a number: x',
        # flat_map, flatten: every result in order, an empty result adds nothing, rethrows
        '[tea, drink, cake, food]', '[]', '[1, 2, 3]', '[]', '[3, 4, 1]', 'caught not a number: x',
        # filter_map, compact: null results are left out and the element type is not nullable
        '[300, 100]', '400', '[]', '[tea, water]', '2', '[]', 'caught not a number: x',
    ], repr(lists_result.stdout)
    maps_result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/maps.spr')],
                                 cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert maps_result.returncode == 0, (maps_result.stdout, maps_result.stderr)
    assert maps_result.stdout.splitlines() == [
        # entries: insertion order, values that need no null check
        'tea=13', 'rice=4', '0',
        # get_or
        '12', '0',
        # get_or_put: one bucket per key, make only for a missing key, rethrows
        '{t: [tea, toast, tart], r: [rice]}', '2', '1', 'caught no default {tea: 1}',
        # add_int
        '3', '1', '0', '{tea: 3, milk: 0}',
        # nullable values: a stored null is an entry and a value, and is not replaced
        'a holds null', 'b=2', 'null', '7', 'null', '5', '{a: null, b: 5}',
    ], repr(maps_result.stdout)
    helpers_result = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/helpers.spr')],
                                    cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert helpers_result.returncode == 0, (helpers_result.stdout, helpers_result.stderr)
    assert helpers_result.stdout.splitlines() == [
        # nulls.or_else and nulls.require, then counting through nullable map reads
        'fallback', 'set', 'set', 'rejected: name is required', '12',
        '{tea: 2, rice: 1}', '0',
        # nulls.or_else_with: the fallback runs for null only, once, and rethrows
        'set', '0', 'loaded', '1', '42', 'set', 'caught no default after 2',
        # nulls.or_throw: the error is made for null only, and is the one thrown
        'set', '0', 'caught name: name is missing made 1',
        # text.pad_left and text.pad_right: repeated fill cut to fit, widths in code points
        '[007]', '[ab...]', '[xyxyxyxabc]', '[abc123]', '[long]', '[same]', '[a]', '[a]',
        '[😀😀東] 3',
        # text.is_ascii_digit, then text.is_ascii_letter
        'true', 'true', 'false', 'false', 'false', 'false', 'false',
        'true', 'true', 'false', 'false', 'false', 'false',
        # text.escape_html: the five special characters, & first so nothing is
        # escaped twice in one call; an entity in the input is escaped again
        '&lt;a href=&quot;/q?a=1&amp;b=2&quot;&gt;Tom&#39;s&lt;/a&gt;', '&amp;amp;', '[] [東😀 é\t/=;]',
        # test.equal_int, equal_bool and equal_text report both values
        'sum: expected 4, got 5',
        'flag: expected true, got false',
        r'body: expected "a\nb", got "a\r\nb\t\"q\"\\"',
        '  at line 1, column 2',
        'pair: expected [[1, 2], [3, 0]], got [[1, 2], [3, 4]]',
        '  at [1][1]: expected 0, got 4',
        'pair: expected [1, 2], got [1]',
        '  at [1]: expected 2, got <missing> (sizes 2 and 1)',
        'pair: expected {a: 2}, got {a: 1}',
        '  at ["a"]: expected 2, got 1',
        'pair: expected {a: 1}, got {b: 1}',
        '  at ["a"]: expected 1, got <missing>',
        'pair: expected {a: 2}, got {a: 2, b: 3}',
        '  at ["b"]: expected <missing>, got 3 (sizes 1 and 2)',
        'pair: expected Point(x=1), got Point(x=1)',
        '  same display; class instances compare by identity',
        'pair: expected Bytes(2), got Bytes(2)',
        '  at [1]: expected 254, got 255',
        'pair: expected Bytes(3), got Bytes(2)',
        '  at [2]: expected 2, got <missing> (sizes 3 and 2)',
        'pair: expected Received(blocks=[Block(payload=Bytes(2))]), got Received(blocks=[Block(payload=Bytes(2))])',
        '  at blocks[0].payload[1]: expected 254, got 255',
        'pair: expected Datum(x=NaN), got Datum(x=NaN)',
        '  at x: NaN compares unequal to itself',
        r'body: expected "title\n🌱ac", got "title\n🌱ab"',
        '  at line 2, column 3',
    ], repr(helpers_result.stdout)
    check_process_io(launcher)
    check_automation(launcher)
    with tempfile.TemporaryDirectory(prefix='sprig std batteries ') as scratch:
        batteries = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/batteries.spr'), '--', scratch],
                                   cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    assert batteries.returncode == 0, (batteries.stdout, batteries.stderr)
    assert batteries.stdout.splitlines() == [
        # sets: insertion order, membership, add/remove report change, algebra
        '[pear, apple, fig]', '3', 'true', 'false', 'true', 'false', 'true', 'false', '[apple, fig, plum]',
        '[3, 1, 2, 4]', '[3, 2]', '[1]', '0',
        # random: same seed same draws, bounds, a permutation, choice, checked bounds, UUID text
        'true', 'true', 'true', '[1, 2, 3, 4, 5]', '5', 'only',
        'caught next_int bound must be positive: 0', 'caught choice needs a non-empty list', '36', 'true',
        # regex
        'true', 'false', '66', 'true', '[66, 99]', 'a-b-c', 'host:ada', '[a, b, c]', 'caught invalid pattern',
        # regex groups: the first match's groups (null for one that took no part,
        # [] without groups, null for no match), every match's groups, the crawler's hrefs
        '[ada, host, null]', '[null, b]', '[]', 'true', '[你好, 😀東]', '[[a, 1], [b, 2]]', '0',
        'caught invalid pattern', 'caught invalid pattern',
        'link [guide.html]', 'link [https://sprig.dev]', 'link []',
        # dates
        '2026-10-06', 'false', '2026-11-05', '2025-12-31', '87', '-87', '2', '2026 10 6', '10',
        'caught not a date: yesterday',
        # lists: first/last, take/drop, reversed, distinct, index_of, enumerate, zip
        'pear', 'apple', 'true', '[pear, apple]', '[pear, apple, fig, apple]', '[apple]', '[]',
        '[apple, fig, apple, pear]', '[pear, apple, fig]', '2', '-1', '0:a', '1:b', 'a=1', 'b=2',
        'caught take count must not be negative: -1',
        # text: strip_prefix/strip_suffix, fixed rounds half away from zero
        'lock', 'sprig.lock', 'sprig', '3', '1.01', '3.00', '-1.3', 'caught fixed decimals must not be negative: -1',
        # files: read_lines splits like text.lines; walk is sorted and recursive
        '[one, two, three]', '/a.txt', '/b.txt', '/deep/c.txt',
        # time: sleep waits at least the given time on the monotonic clock
        'true', 'caught sleep millis must not be negative: -1',
    ], repr(batteries.stdout)
    runner = subprocess.run([launcher, 'run', str(ROOT / 'tests/stdlib/runner.spr')],
                            cwd=ROOT, text=True, encoding='utf-8', capture_output=True)
    # A failed check does not stop the program; finish() ends it with status 1.
    assert runner.returncode == 1, (runner.returncode, runner.stdout, runner.stderr)
    assert runner.stdout.splitlines() == [
        'ok adds', 'ok parses', 'ok compares lists', 'ok compares text',
        'FAIL fails on purpose: sum: expected 5, got 4',
        'FAIL sees the parse error: not a number: x',
        'ok rejects text', 'FAIL expected an error: no Error was thrown',
        'ok runs a child', 'ok keeps the old name',
        '7 passed, 3 failed',
    ], repr(runner.stdout)
    assert 'not reached' not in runner.stdout
    practical_outputs = []
    for timezone in ('UTC', 'Pacific/Honolulu'):
        with tempfile.TemporaryDirectory(prefix='sprig std practical ') as work:
            env = dict(os.environ, TZ=timezone)
            result = subprocess.run(
                [launcher, 'run', str(ROOT / 'tests/stdlib/practical.spr'), '--',
                 str(Path(work) / 'files'), str(ROOT)], cwd=ROOT, env=env,
                text=True, encoding='utf-8', capture_output=True)
            assert result.returncode == 0, (timezone, result.stdout, result.stderr)
            lines = result.stdout.splitlines()
            assert lines == [
                'true', 'true', 'true', 'true', '你好 Sprig', 'true', 'true', '你好 Sprig',
                'true', 'true', 'keep', '原子写入 ✓', 'true', 'keep', 'true', 'true', 'true', 'true',
                '', 'only', 'a::::c', '东✓😀✓é', 'ab',
                '1970-01-01T00:00:00Z', '1969-12-31T23:59:59.999Z',
                '1709210096789', '2024-02-29T12:34:56.789Z', 'true', 'true', 'true', 'true'
            ], (timezone, repr(lines))
            practical_outputs.append(lines)
    assert practical_outputs[0] == practical_outputs[1], practical_outputs
    print('stdlib: UTF-8/path/file operations/temp file, file failure messages, atomic writes (permissions, links, read-only targets), parents through a linked directory, host exceptions as Errors, the children of a cancelled run, UTC parse/format across timezones, text.join, list/null/text helpers, test checks and runner, process input/output/exit/run, sets/random/regex/dates and recursive JSON contracts passed')

if __name__ == '__main__':
    main()
