"""Debug real generated classes through JDI. Also check maps in the run cache."""
from pathlib import Path
import json
import os
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
SPRIG = HERE.parents[1] / "bin" / ("sprig.cmd" if os.name == "nt" else "sprig")
PROGRAM = """func scale(value: Int) -> Int:
    func inner(n: Int) -> Int:
        return n * 12345678901
    return inner(value)

print(scale(2))
"""


def source_name():
    # java.exe reads both the source path and the generated class name in
    # the ANSI code page. Keep a non-ASCII breakpoint test on Windows too.
    for name in ("調試", "café", "Ωμέγα", "Привет", "בדיקה", "اختبار", "시험", "ไทย"):
        if os.name != "nt" or name.encode("mbcs", "replace").decode("mbcs") == name:
            return name + ".spr"
    raise AssertionError("No non-ASCII fixture fits the Windows code page")


def main():
    with tempfile.TemporaryDirectory(prefix="sprig debug ") as temp:
        root = Path(temp)
        source = root / source_name()
        source.write_text(PROGRAM, encoding="utf-8")
        built = json.loads(subprocess.check_output(
            [SPRIG, "build", "--json", "-d", root, source], cwd=root, timeout=60))
        subprocess.run(["java", "--add-modules", "jdk.jdi", HERE / "DebugProbe.java",
                        built["mainClass"], source.name], cwd=root, check=True, timeout=45)

        source = root / "scale.spr"
        cache = root / "cache"
        env = dict(os.environ, SPRIG_JAVAC_CACHE=str(cache))
        # An extra blank line does not change the generated Java here.
        for gap in ("", "\n"):
            source.write_text(PROGRAM.replace("print", gap + "print"), encoding="utf-8")
            result = subprocess.check_output([SPRIG, "run", source], cwd=root, env=env, timeout=60)
            assert result.strip() == b"24691357802", result
        entries = list(cache.glob("*/classes/**/$M_scale.class"))
        assert len(entries) == 2, entries
        maps = [p.read_bytes().split(b"SMAP\n")[-1] for p in entries]
        assert any(b"\n6#1:" in m for m in maps) and any(b"\n7#1:" in m for m in maps), maps
        print("run cache keeps source line changes")


if __name__ == "__main__":
    main()
