#!/usr/bin/env python3
"""Assemble the fresh-install Windows zip from a completed `ant jar` build.

Usage (from anywhere):
  python3 windows-package/build-packages.py
  python3 windows-package/build-packages.py --out /workspace/l2-windows-package

Writes L2Mobius-Interlude-Server.zip (compiled server + installer scripts,
no Java/MariaDB, no geodata, no NCSoft client, no hexid.txt).
Geodata ships separately: see build-geodata.py (zip parts) and install_geodata.bat.
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import stat
import sys
import tempfile
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
DIST = REPO / "L2J_Mobius_CT_0_Interlude" / "dist"
BUILD_DIST = REPO / "build" / "dist"
PKG = Path(__file__).resolve().parent
DEFAULT_OUT = Path("/workspace/l2-windows-package")

ROOT_SCRIPTS = (
    "install.bat",
    "install.ps1",
    "install_geodata.bat",
    "install_geodata.ps1",
    "geodata-manifest.txt",
    "start_all.bat",
    "control_panel.bat",
    "control_panel_process.ps1",
    "start_db.bat",
    "start_login.bat",
    "start_game.bat",
    "stop_all.bat",
    "stop_all.ps1",
    "make_gm.bat",
    "apply_preset.bat",
    "apply_preset.ps1",
    "apply_preset.sh",
    "db_console.bat",
    "backup_db.bat",
    "backup_db.ps1",
    "backup_db.sh",
    "start_game.sh",
    "README_RU.txt",
    "VERSIONS.txt",
)
OVERLAY_FILES = (
    "game/config/Database.ini",
    "game/config/GeoEngine.ini",
    "game/config/ipconfig.xml",
    "game/java.cfg",
    "login/config/Database.ini",
)
SKIP_SUFFIXES = {".lck"}
SKIP_NAMES = {"hexid.txt"}


def copy_tree(src: Path, dst: Path) -> None:
    dst.mkdir(parents=True, exist_ok=True)
    for dirpath, dirnames, filenames in os.walk(src):
        rel = Path(dirpath).relative_to(src)
        # skip log file contents; recreate empty log dirs later
        dirnames[:] = [d for d in dirnames if d != "log"]
        target_dir = dst / rel
        target_dir.mkdir(parents=True, exist_ok=True)
        for name in filenames:
            if name in SKIP_NAMES or Path(name).suffix in SKIP_SUFFIXES:
                continue
            if name.endswith(".log") or name.endswith(".log.0"):
                continue
            shutil.copy2(Path(dirpath) / name, target_dir / name)


def write_zip(stage: Path, dest: Path) -> None:
    if dest.exists():
        dest.unlink()
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for root, dirs, files in os.walk(stage):
            dirs.sort()
            rel_root = Path(root).relative_to(stage)
            if rel_root != Path(".") and not files and not dirs:
                zf.writestr(rel_root.as_posix() + "/", b"")
            for name in sorted(files):
                path = Path(root) / name
                arc = (rel_root / name).as_posix() if rel_root != Path(".") else name
                zf.write(path, arc)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT, help="Directory for the zip")
    ap.add_argument("--source-commit", help="Full checkout SHA recorded in the packaged VERSIONS.txt")
    ap.add_argument("--release-tag", help="Release tag to record")
    args = ap.parse_args()
    if args.source_commit and not re.fullmatch(r"[a-f0-9]{40}", args.source_commit):
        ap.error("--source-commit must be a full lowercase Git SHA")
    if args.release_tag and not args.source_commit:
        ap.error("--release-tag requires --source-commit")
    if args.release_tag is not None and (not args.release_tag or not args.release_tag.isprintable()):
        ap.error("--release-tag must be a printable single-line value")
    out_dir = args.out.expanduser().resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    jars = {
        "libs/GameServer.jar": BUILD_DIST / "libs" / "GameServer.jar",
        "libs/LoginServer.jar": BUILD_DIST / "libs" / "LoginServer.jar",
        "libs/ControlPanel.jar": BUILD_DIST / "libs" / "ControlPanel.jar",
        "db_installer/DatabaseInstaller.jar": BUILD_DIST / "db_installer" / "DatabaseInstaller.jar",
    }
    missing = [str(p) for p in jars.values() if not p.is_file()]
    if missing:
        print("Missing built jars. Run: cd L2J_Mobius_CT_0_Interlude && JAVA_HOME=<jdk27> ant jar", file=sys.stderr)
        for m in missing:
            print("  ", m, file=sys.stderr)
        return 1
    if not DIST.is_dir():
        print(f"Mobius dist not found: {DIST}", file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory(prefix="l2-win-pkg-") as tmp:
        stage = Path(tmp) / "L2Mobius-Interlude"
        stage.mkdir()
        for name in ("login", "game", "libs", "images", "backup", "db_installer"):
            src = DIST / name
            if not src.is_dir():
                print(f"Missing dist/{name}", file=sys.stderr)
                return 1
            copy_tree(src, stage / name)
        for rel, src in jars.items():
            dest = stage / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dest)
        for rel in OVERLAY_FILES:
            src = PKG / rel
            if not src.is_file():
                print(f"Missing overlay {src}", file=sys.stderr)
                return 1
            dest = stage / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dest)
        for name in ROOT_SCRIPTS:
            src = PKG / name
            if not src.is_file():
                print(f"Missing script {src}", file=sys.stderr)
                return 1
            shutil.copy2(src, stage / name)
        if args.source_commit:
            versions = stage / "VERSIONS.txt"
            lines = versions.read_bytes().decode("utf-8").splitlines()
            for index, line in enumerate(lines):
                if line.startswith("Source commit :"):
                    lines[index] = f"Source commit : {args.source_commit}"
                elif line.startswith("Server        :") and args.release_tag:
                    lines[index] = f"Server        : fork Sjkeeeee/l2-interlude-server, {args.release_tag}"
            versions.write_bytes(("\r\n".join(lines) + "\r\n").encode("utf-8"))
        docs = REPO / "docs" / "L2jMobius-README.md"
        if docs.is_file():
            (stage / "docs").mkdir(exist_ok=True)
            shutil.copy2(docs, stage / "docs" / "L2jMobius-README.md")
        for logdir in (stage / "game" / "log", stage / "login" / "log"):
            logdir.mkdir(parents=True, exist_ok=True)
        # safety
        hexid = stage / "game" / "config" / "hexid.txt"
        if hexid.exists():
            hexid.unlink()
        zip_path = out_dir / "L2Mobius-Interlude-Server.zip"
        write_zip(stage, zip_path)
        size = zip_path.stat().st_size
        print(f"Wrote {zip_path} ({size} bytes, {size / (1024 * 1024):.1f} MiB)")
        if size > 25 * 1024 * 1024:
            print("WARNING: zip is over the 25 MB chat attachment limit", file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
