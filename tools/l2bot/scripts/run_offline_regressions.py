#!/usr/bin/env python3
"""Run the complete l2bot regression suite with the pinned public aCis fixture."""

import importlib.metadata
import os
from pathlib import Path
import subprocess
import sys


ACIS_REVISION = "55ff8a4ec7e186d9816cd549246b4cf1f59c9f12"
L2BOT = Path(__file__).resolve().parents[1]
ROOT = L2BOT.parents[1]
ACIS = L2BOT / "server" / "acis"
ACIS_DATA = ACIS / "aCis_datapack" / "data"
MOBIUS_DATA = ROOT / "L2J_Mobius_CT_0_Interlude" / "dist" / "game" / "data"


def git(directory, *args):
    return subprocess.check_output(
        ["git", "-C", str(directory), *args],
        text=True,
        encoding="utf-8",
        stderr=subprocess.DEVNULL,
    ).strip()


def main():
    if sys.version_info < (3, 11):
        print("Нужен Python 3.11 или новее.", file=sys.stderr)
        return 2
    try:
        # git -C can find the parent checkout; validate the fixture repository itself.
        fixture_root = Path(git(ACIS, "rev-parse", "--show-toplevel")).resolve()
        revision = git(ACIS, "rev-parse", "HEAD")
        dirty = git(ACIS, "status", "--porcelain", "--untracked-files=normal")
        if fixture_root != ACIS.resolve() or revision != ACIS_REVISION or dirty:
            raise ValueError("Нужен чистый отдельный aCis на закреплённой ревизии.")
        if not ACIS_DATA.is_dir() or not (ACIS / "aCis_gameserver" / "java").is_dir():
            raise ValueError("Нужны и датапак aCis, и его исходники Java.")
        if not (MOBIUS_DATA / "scripts").is_dir():
            raise ValueError("Нет датапака Mobius из этого checkout.")
        repo_revision = git(ROOT, "rev-parse", "HEAD")
        dependencies = ", ".join(
            f"{name}={importlib.metadata.version(name)}"
            for name in ("PyYAML", "cryptography")
        )
    except importlib.metadata.PackageNotFoundError:
        print("Установите зависимости: python -m pip install -e tools/l2bot", file=sys.stderr)
        return 2
    except (OSError, subprocess.CalledProcessError, ValueError) as error:
        print(f"Не удалось подготовить офлайн-прогон: {error}", file=sys.stderr)
        print(f"Ожидается tools/l2bot/server/acis на ревизии {ACIS_REVISION}.", file=sys.stderr)
        return 2

    env = dict(os.environ, L2_DATAPACK=str(ACIS_DATA), L2_MOBIUS_DATAPACK=str(MOBIUS_DATA))
    env["PYTHONPATH"] = str(L2BOT / "src")
    env.pop("L2_GEODATA", None)
    print(f"L2Dex {repo_revision}; aCis {revision}; Python {sys.version.split()[0]}; {dependencies}", flush=True)
    return subprocess.call(
        [sys.executable, "-m", "unittest", "discover", "-v", "-s", "tests"],
        cwd=L2BOT,
        env=env,
    )


if __name__ == "__main__":
    sys.exit(main())
