"""Compile tracked Mobius datapack Java sources without running a server."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[2]
INTERLUDE = ROOT / "L2J_Mobius_CT_0_Interlude"
SCRIPTS = INTERLUDE / "dist" / "game" / "data" / "scripts"
LIBRARIES = INTERLUDE / "dist" / "libs"
SERVER_JAR = ROOT / "build" / "dist" / "libs" / "GameServer.jar"


def main():
    if not SERVER_JAR.is_file():
        print(
            "GameServer.jar not found. Run "
            "ant -f L2J_Mobius_CT_0_Interlude/build.xml jar first.",
            file=sys.stderr,
        )
        return 2

    home = os.environ.get("JAVA_HOME")
    executable = "javac.exe" if os.name == "nt" else "javac"
    javac = str(Path(home) / "bin" / executable) if home else executable
    try:
        # Use the index so locally installed/generated scripts are never included.
        paths = subprocess.check_output(
            ["git", "ls-files", "-z", "--", SCRIPTS.relative_to(ROOT).as_posix()],
            cwd=ROOT,
        ).split(b"\0")
        sources = []
        for raw in paths:
            if not raw.endswith(b".java"):
                continue
            path = ROOT / os.fsdecode(raw)
            relative = path.relative_to(ROOT).as_posix()
            if path.resolve() != path or not path.is_file() or any(
                c in relative for c in ('"', "\\", "\n", "\r")
            ):
                raise ValueError(f"Not a regular, supported tracked source: {relative!r}")
            sources.append(f'"{relative}"\n')
        if not sources:
            raise ValueError("No tracked datapack Java sources found.")

        # Use an argument file to fit the complete source list on Windows too.
        with tempfile.TemporaryDirectory(prefix="l2dex-datapack-javac-") as directory:
            output = Path(directory)
            argfile = output / "sources.txt"
            argfile.write_text("".join(sources), encoding="utf-8")
            classpath = os.pathsep.join((str(SERVER_JAR), str(LIBRARIES / "*")))
            result = subprocess.run(
                [javac, "--release", "27", "-proc:none", "-encoding", "UTF-8",
                 "-cp", classpath, "-sourcepath", str(SCRIPTS), "-d", directory, f"@{argfile}"],
                cwd=ROOT,
            )
            if result.returncode:
                return result.returncode
            count = sum(1 for _ in output.rglob("*.class"))
            if not count:
                raise ValueError("javac produced no class files.")
            print(f"Compiled {len(sources)} tracked datapack Java sources ({count} classes).")
            return 0
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Could not check datapack Java: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
