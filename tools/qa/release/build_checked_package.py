"""Build the Windows package from a clean Git revision and record its provenance."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[3]
PACKAGE = "L2Mobius-Interlude-Server.zip"
REQUIRED = {
    "libs/LoginServer.jar", "libs/GameServer.jar", "db_installer/DatabaseInstaller.jar",
    "game/config/Database.ini", "login/config/Database.ini", "game/config/Custom/Phantom.ini",
    "VERSIONS.txt",
}
BAD_SUFFIX = {
    ".pem", ".key", ".pfx", ".p12", ".bak", ".dump", ".lck", ".log",
    ".l2j", ".7z", ".rar", ".zip", ".exe", ".dll",
}
BAD_NAME = {"hexid.txt", ".env", "id_rsa", "id_ed25519"}
BAD_DIR = {".git", "backups", "mariadb", "geodata", "log"}
WINDOWS_DEV = re.compile(r"(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?\Z", re.I)


def sha256(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def audit(archive, expected_commit=None):
    files, seen = {}, set()
    with ZipFile(archive) as z:
        for record in z.infolist():
            name = record.orig_filename.rstrip("/")
            parts = name.split("/")
            low = name.casefold()
            kind = stat.S_IFMT(record.external_attr >> 16)
            if kind not in (0, stat.S_IFDIR if record.is_dir() else stat.S_IFREG) or any(
                not p or p in {".", ".."} or p.endswith((".", " "))
                or WINDOWS_DEV.fullmatch(p)
                or any(c in '<>:"\\|?*' or ord(c) < 32 for c in p)
                for p in parts
            ) or low in seen:
                raise ValueError(f"unsafe or duplicate package path: {name!r}")
            seen.add(low)
            if record.is_dir():
                continue
            leaf = parts[-1].casefold()
            ext = Path(leaf).suffix
            if (leaf in BAD_NAME or ext in BAD_SUFFIX
                    or (any(p.casefold() in BAD_DIR for p in parts[:-1])
                        and low != "game/data/geodata/readme.txt")
                    or (ext == ".sql" and not low.startswith("db_installer/sql/"))):
                raise ValueError(f"unexpected package file: {name!r}")
            checks = {"GrokApiKey": {""}} if leaf == "phantom.ini" else {}
            if leaf == "database.ini":
                checks["Password"] = {"", "l2j_local"}
            if checks or ext == ".sql":
                if record.file_size > 2 * 1024 * 1024:
                    raise ValueError(f"oversized configuration/schema: {name!r}")
                body = z.read(record).decode("utf-8-sig")
                for key, allowed in checks.items():
                    values = re.findall(rf"(?im)^[ \t]*{key}[ \t]*=([^\r\n]*)", body)
                    if len(values) != 1 or values[0].strip() not in allowed:
                        raise ValueError(f"unexpected {key} configuration in {name!r}")
                if ext == ".sql" and re.search(r"(?im)^\s*--\s+(MariaDB|MySQL) dump\b", body):
                    raise ValueError(f"database dump in {name!r}")
            with z.open(record) as stream:
                files[name] = {"size": record.file_size, "sha256": sha256(stream)}
    if any(not files.get(path, {}).get("size") for path in REQUIRED):
        raise ValueError("required files missing or empty")
    if expected_commit is not None:
        with ZipFile(archive) as z:
            versions = z.read("VERSIONS.txt").decode("utf-8-sig").splitlines()
        sources = [line.partition(":")[2].strip() for line in versions if line.startswith("Source commit ")]
        if sources != [expected_commit]:
            raise ValueError("source commit in VERSIONS.txt does not match the archived checkout")
    return files


def output(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True).strip()


def build(revision, out):
    if revision.startswith("-"):
        raise ValueError("revision cannot start with '-'")
    sha = output("git", "-C", str(ROOT), "rev-parse", "--verify", revision + "^{commit}")
    out.mkdir(parents=True, exist_ok=True)
    release = out / f"L2Dex-{sha[:12]}"
    if release.exists():
        raise ValueError(f"destination exists: {release}")
    java_home = os.environ.get("JAVA_HOME")
    java = shutil.which("java") if not java_home else str(
        Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
    )
    ant = shutil.which("ant")
    if not java or not ant:
        raise ValueError("Java 27 and Ant are required")
    version = output(java, "-version")
    if not re.search(r'version "27(?:[.+-]|")', version):
        raise ValueError("expected Java 27")
    with tempfile.TemporaryDirectory(prefix=".release-", dir=out) as name:
        work = Path(name)
        archive, source, stage = work / "source.zip", work / "source", work / "output"
        subprocess.run(["git", "-C", str(ROOT), "archive", "--format=zip", "-o", str(archive), sha], check=True)
        with ZipFile(archive) as committed:
            committed.extractall(source)
        subprocess.run([ant, "-f", "L2J_Mobius_CT_0_Interlude/build.xml", "jar"], cwd=source, check=True)
        status = subprocess.run(
            [sys.executable, "windows-package/build-packages.py", "--out", str(stage), "--source-commit", sha], cwd=source
        ).returncode
        package = stage / PACKAGE
        # The existing packager reports 2 when the attachment-size limit is exceeded.
        if status not in (0, 2) or not package.is_file():
            raise ValueError(f"Windows packager failed: {status}")
        files = audit(package, sha)
        with package.open("rb") as stream:
            checksum = sha256(stream)
        manifest = {"schema": 1, "source_commit": sha, "java": version, "ant": output(ant, "-version"),
                    "archive": PACKAGE, "archive_sha256": checksum, "files": files}
        (stage / "release-manifest.json").write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n",
                                                    encoding="utf-8")
        stage.rename(release)
    return release


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--commit", default="HEAD")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    try:
        print(build(args.commit, args.out.resolve()))
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Release failed: {error}\n")
