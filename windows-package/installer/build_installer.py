"""Упаковать проверенный Windows ZIP L2Dex в установщик Inno Setup."""
import argparse
import hashlib
from pathlib import Path, PurePosixPath
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile


PROJECT = Path(__file__).resolve().parents[2]
REQUIRED = {"control_panel.bat", "libs/controlpanel.jar", "install.ps1", "start_all.bat"}


def unpack(source, directory):
    seen = set()
    with zipfile.ZipFile(source) as archive:
        for entry in archive.infolist():
            name = PurePosixPath(entry.filename)
            normalized = name.as_posix().casefold()
            if (name.is_absolute() or ".." in name.parts or ":" in entry.filename or "\\" in entry.filename
                    or not name.parts or normalized in seen or stat.S_ISLNK(entry.external_attr >> 16)):
                raise ValueError("Небезопасный путь или повтор файла в ZIP.")
            seen.add(normalized)
            output = directory.joinpath(*name.parts)
            if entry.is_dir():
                output.mkdir(parents=True, exist_ok=True)
            else:
                output.parent.mkdir(parents=True, exist_ok=True)
                with archive.open(entry) as stream, output.open("xb") as target:
                    shutil.copyfileobj(stream, target)
    if not REQUIRED <= seen:
        raise ValueError("В ZIP нет панели №228 или стандартных скриптов запуска.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zip", required=True, type=Path)
    parser.add_argument("--source-commit", required=True)
    parser.add_argument("--iscc", default="ISCC.exe")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    archive = args.zip.resolve(strict=True)
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    subprocess.run([sys.executable, str(PROJECT / "tools/ci/check_windows_release.py"), str(archive),
                    "--source-commit", args.source_commit], check=True)
    with tempfile.TemporaryDirectory(prefix="l2dex-setup-") as temp:
        payload = Path(temp) / "payload"
        unpack(archive, payload)
        subprocess.run([args.iscc, "/Qp", "/DPayload=" + str(payload), "/DOutputFolder=" + str(out),
                        str(Path(__file__).with_name("L2Dex.iss"))], check=True)
    for path in (archive, out / "L2Dex-Setup.exe"):
        with path.open("rb") as contents:
            checksum = hashlib.file_digest(contents, "sha256").hexdigest()
        print(f"{checksum}  {path.name}")
        if path.parent == out and path.suffix == ".exe":
            path.with_suffix(".exe.sha256").write_text(f"{checksum}  {path.name}\n", encoding="ascii")


if __name__ == "__main__":
    main()
