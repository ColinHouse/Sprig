#!/usr/bin/env python3
"""Portable stage-0 build. Requires Python 3 and JDK 21+ on PATH."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parent / 'internal'))
from download_retry import with_retries  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
ANTLR_NAME = 'antlr-4.13.2-complete.jar'
ANTLR_SHA256 = 'eae2dfa119a64327444672aff63e9ec35a20180dc5b8090b7a6ab85125df4d76'


def run(*args, cwd=ROOT):
    subprocess.run([str(arg) for arg in args], cwd=cwd, check=True)


def runtime_digest(source_dir):
    """The runtime digest RuntimeClasses records: every .java file's relative path, length and bytes, in path order."""
    digest = hashlib.sha256()
    files = sorted((path.relative_to(source_dir).as_posix(), path)
                   for path in Path(source_dir).rglob('*.java') if path.is_file())
    for name, path in files:
        data = path.read_bytes()
        digest.update(f'{name}\0{len(data)}\0'.encode('utf-8'))
        digest.update(data)
    return digest.hexdigest()


def read_runtime_stamp(directory):
    """The key=value lines of a runtime-classes directory's stamp, or {} without one."""
    stamp = Path(directory) / 'sprig-runtime.properties'
    if not stamp.is_file() or not (Path(directory) / 'classes').is_dir():
        return {}
    return dict(line.split('=', 1) for line in stamp.read_text(encoding='utf-8').splitlines()
                if '=' in line and not line.startswith('#'))


# Standard output belongs to the command: `--json` prints one JSON document on it
# and `sprig lsp` speaks JSON-RPC on it. A JVM writes the warnings of its own
# logging there by default, and its own output too (a thread dump, a printed
# flag). The first option turns its logging off, the second turns warnings and
# errors on again on standard error, the third sends its own output there.
JVM_MESSAGES = '-Xlog:disable -Xlog:all=warning:stderr -XX:+DisplayVMOutputToStderr'


def write_launchers(home, packaged=False):
    """Both launchers locate their home from their own path, including spaces."""
    bindir = home / 'bin'
    bindir.mkdir(parents=True, exist_ok=True)
    unix_cp = '$HERE/lib/*' if packaged else '$HERE/build/sprig-compiler.jar:$HERE/build/deps/' + ANTLR_NAME + ':$HERE/build/deps/resolver/*'
    windows_cp = '%SPRIG_HOME%\\lib\\*' if packaged else '%SPRIG_HOME%\\build\\sprig-compiler.jar;%SPRIG_HOME%\\build\\deps\\' + ANTLR_NAME + ';%SPRIG_HOME%\\build\\deps\\resolver\\*'
    # A Sprig command ends before the C2 JIT pays off, so the compiler JVM uses
    # C1 alone. `sprig lsp` lives for an editor session and keeps tiered
    # compilation (the default, passed so the argument count stays fixed).
    # A distinct cache per compiler and installation. Only the process that
    # creates the leaf directory can train the archive. Readers never request
    # AutoCreate: on an incompatible file that option can print a VM warning.
    compiler = home / ('lib' if packaged else 'build') / 'sprig-compiler.jar'
    stamp = hashlib.sha256(compiler.read_bytes()).hexdigest()[:24]
    # LF even when built on Windows: an SDK archive is portable.
    unix = """#!/bin/sh
set -eu
HERE="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
JIT=-XX:TieredStopAtLevel=1
if [ "${1:-}" = lsp ]; then JIT=-XX:+TieredCompilation; fi
COMMAND=${1:-}
set -- -cp "@CP@" -Dsprig.home="$HERE" sprig.compiler.cli.Main "$@"
BASE=${XDG_CACHE_HOME:-${HOME:+$HOME/.cache}}
case "$BASE" in
    *:*) ;; # A colon separates multiple JVM archives.
    /*)
        if [ "${SPRIG_JAVAC_CACHE:-}" != off ] && ID=$(printf '%s' "$HERE" | cksum 2>/dev/null); then
            DIR="$BASE/sprig/cli/@STAMP@-${ID%% *}"
            if [ -s "$DIR/compiler.jsa" ]; then
                set -- -Xshare:auto "-XX:SharedArchiveFile=$DIR/compiler.jsa" '-Xlog:cds*=off:stderr' "$@"
            else
                case "$COMMAND" in
                    check|build|run|test)
                        if (umask 077; mkdir -p "$BASE/sprig/cli" && mkdir "$DIR") 2>/dev/null; then
                            set -- -Xshare:auto -XX:+AutoCreateSharedArchive "-XX:SharedArchiveFile=$DIR/compiler.jsa" '-Xlog:cds*=off:stderr' "$@"
                        fi ;;
                esac
            fi
        fi ;;
esac
exec java -Dfile.encoding=UTF-8 "$JIT" @MESSAGES@ "$@"
"""
    unix = unix.replace('@STAMP@', stamp).replace('@MESSAGES@', JVM_MESSAGES).replace(
        '@CP@', unix_cp)
    (bindir / 'sprig').write_text(unix, encoding='utf-8', newline='\n')
    (bindir / 'sprig').chmod(0o755)
    # Delayed expansion would strip '!' from arguments and paths. Keep %*
    # outside command groups and forward it once, without CALL re-expansion.
    windows = r"""@echo off
setlocal DisableDelayedExpansion
for %%I in ("%~dp0..") do set "SPRIG_HOME=%%~fI"
set "SPRIG_JIT=-XX:TieredStopAtLevel=1"
if /i "%~1"=="lsp" set "SPRIG_JIT=-XX:+TieredCompilation"
if /i "%SPRIG_JAVAC_CACHE%"=="off" goto plain
if not defined LOCALAPPDATA goto plain
set "SPRIG_ID=%SPRIG_HOME::=-%"
set "SPRIG_ID=%SPRIG_ID:\=-%"
set "SPRIG_CDS=%LOCALAPPDATA%\sprig\cli\@STAMP@-%SPRIG_ID%"
if exist "%SPRIG_CDS%\compiler.jsa" goto read
if /i "%~1"=="run" goto create
if /i "%~1"=="test" goto create
if /i "%~1"=="build" goto create
if /i not "%~1"=="check" goto plain
:create
mkdir "%SPRIG_CDS%" 2>nul || goto plain
@JAVA@ -Xshare:auto -XX:+AutoCreateSharedArchive "-XX:SharedArchiveFile=%SPRIG_CDS%\compiler.jsa" "-Xlog:cds*=off:stderr" @MAIN@
exit /b %errorlevel%
:read
@JAVA@ -Xshare:auto "-XX:SharedArchiveFile=%SPRIG_CDS%\compiler.jsa" "-Xlog:cds*=off:stderr" @MAIN@
exit /b %errorlevel%
:plain
@JAVA@ @MAIN@
exit /b %errorlevel%
"""
    windows = windows.replace('@STAMP@', stamp).replace('@JAVA@',
        'java -Dfile.encoding=UTF-8 %SPRIG_JIT% ' + JVM_MESSAGES).replace('@MAIN@',
        '-cp "' + windows_cp + '" "-Dsprig.home=%SPRIG_HOME%" sprig.compiler.cli.Main %*')
    (bindir / 'sprig.cmd').write_bytes(windows.replace('\n', '\r\n').encode('utf-8'))


def main():
    for tool in ('java', 'javac', 'jar'):
        if not shutil.which(tool):
            raise RuntimeError('JDK 21+ required on PATH: missing ' + tool)
    antlr = Path(os.environ.get('ANTLR_JAR', ROOT / 'build/deps' / ANTLR_NAME)).resolve()
    if not antlr.is_file():
        print('Downloading pinned ANTLR 4.13.2...', flush=True)
        antlr.parent.mkdir(parents=True, exist_ok=True)
        temporary = antlr.with_suffix('.download')
        try:
            with_retries(lambda: urllib.request.urlretrieve('https://repo.maven.apache.org/maven2/org/antlr/antlr4/4.13.2/antlr4-4.13.2-complete.jar', temporary))
            if hashlib.sha256(temporary.read_bytes()).hexdigest() != ANTLR_SHA256:
                raise RuntimeError('Downloaded ANTLR JAR checksum mismatch')
            temporary.replace(antlr)
        finally:
            temporary.unlink(missing_ok=True)
    actual = hashlib.sha256(antlr.read_bytes()).hexdigest()
    if actual != ANTLR_SHA256:
        raise RuntimeError(f'ANTLR checksum mismatch: expected {ANTLR_SHA256}, got {actual}')
    installed_antlr = ROOT / 'build/deps' / ANTLR_NAME
    if antlr != installed_antlr.resolve():
        installed_antlr.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(antlr, installed_antlr)
    run(sys.executable, ROOT / 'scripts/internal/fetch-resolver.py')
    resolver = sorted((ROOT / 'build/deps/resolver').glob('*.jar'))
    if not resolver:
        raise RuntimeError('No pinned resolver libraries were fetched')
    build = ROOT / 'build'
    for directory in ('gen', 'classes'):
        shutil.rmtree(build / directory, ignore_errors=True)
        (build / directory).mkdir(parents=True)
    shutil.rmtree(build / 'runtime-classes', ignore_errors=True)
    (build / 'sprig-compiler.jar').unlink(missing_ok=True)
    print('Generating ANTLR parser...', flush=True)
    run('java', '-jar', antlr, '-Dlanguage=Java', '-visitor', '-no-listener', '-package', 'sprig.compiler.parser', '-o', build / 'gen', 'SprigLexer.g4', cwd=ROOT / 'grammar')
    run('java', '-jar', antlr, '-Dlanguage=Java', '-visitor', '-no-listener', '-package', 'sprig.compiler.parser', '-lib', build / 'gen', '-o', build / 'gen', 'SprigParser.g4', cwd=ROOT / 'grammar')
    sources = sorted(file for directory in (build / 'gen', ROOT / 'compiler/src/main/java', ROOT / 'runtime/src/main/java') for file in directory.rglob('*.java'))
    # javac argument-file quoting handles checkout paths with spaces on every OS.
    (build / 'sources.txt').write_text('\n'.join('"' + file.as_posix().replace('"', '\\"') + '"' for file in sources) + '\n', encoding='utf-8')
    print('Compiling compiler + runtime...', flush=True)
    run('javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:-options', '-cp', os.pathsep.join(str(file) for file in [antlr, *resolver]), '-d', build / 'classes', '@' + str(build / 'sources.txt'))
    resources = ROOT / 'compiler/src/main/resources'
    if resources.is_dir():
        shutil.copytree(resources, build / 'classes', dirs_exist_ok=True)
    # Only an exact clean release tag labels its artifact as a prerelease.
    catalog_file = build / 'classes/sprig/compiler/tooling/catalog.properties'
    catalog = catalog_file.read_text(encoding='utf-8')
    version = next(line.split('=', 1)[1] for line in catalog.splitlines() if line.startswith('compilerVersion='))
    try:
        tag = subprocess.check_output(['git', 'describe', '--exact-match', '--tags', 'HEAD'], cwd=ROOT, stderr=subprocess.DEVNULL, text=True).strip()
        clean = not subprocess.check_output(['git', 'status', '--porcelain'], cwd=ROOT, text=True).strip()
    except (OSError, subprocess.CalledProcessError):
        tag, clean = '', False
    if tag == 'v' + version and clean:
        catalog = '\n'.join('releaseStatus=prerelease; ' + tag if line.startswith('releaseStatus=') else line for line in catalog.splitlines()) + '\n'
        catalog_file.write_text(catalog, encoding='utf-8')
    run('jar', '--create', '--file', build / 'sprig-compiler.jar', '-C', build / 'classes', '.')
    # Every program's output carries the runtime classes. They are compiled
    # once here, by the compiler's own javac invocation, and copied into each
    # program's output; the SDK ships them as lib/runtime-classes.
    print('Compiling runtime classes...', flush=True)
    run('java', '-cp', os.pathsep.join(str(file) for file in [build / 'sprig-compiler.jar', antlr, *resolver]),
        'sprig.compiler.cli.RuntimeClasses', ROOT / 'runtime/src/main/java', build / 'runtime-classes')
    write_launchers(ROOT)
    cli = ROOT / 'bin' / ('sprig.cmd' if os.name == 'nt' else 'sprig')
    run(cli, 'version')
    print('Built Sprig stage-0 compiler: ' + str(cli))


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        print('Build failed: ' + str(error), file=sys.stderr)
        sys.exit(1)
