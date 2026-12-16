#!/usr/bin/env python3
"""Read-only comparison of base-table dumps from an isolated MariaDB stand."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys


class CheckError(Exception):
    pass


DB_NAME = re.compile(r"l2dex_test_[A-Za-z0-9_]{1,53}\Z")
IDENTIFIER = re.compile(r"[A-Za-z0-9_]{1,64}\Z")
HEX_DIGEST = re.compile(r"[0-9a-f]{64}\Z")
FORMAT = 1


def command(args, executable, *options):
    return [
        executable, "--no-defaults", "--protocol=TCP", "--host=127.0.0.1",
        "--port=" + str(args.port), "--user=" + args.user, *options,
    ]


def private_datadir(path):
    if path.is_symlink() or path.parent.is_symlink():
        raise CheckError("a direct private stand datadir is required")
    p = path.resolve(strict=True)
    s, d = p.stat(), p.parent.stat()
    if not stat.S_ISDIR(s.st_mode) or s.st_uid != os.getuid():
        raise CheckError("datadir must be owned by the current Linux user")
    if d.st_uid != os.getuid() or stat.S_IMODE(d.st_mode) != 0o700:
        raise CheckError("datadir parent must be owned by you and have mode 0700")
    return p


def check_stand(args):
    result = read(command(args, "mariadb", "--batch", "--skip-column-names", "--raw",
                          "--execute=SELECT @@datadir, @@port, @@bind_address"),
                  "stand identity")
    values = result.rstrip(b"\n").split(b"\t")
    if (len(values) != 3 or Path(os.fsdecode(values[0])).resolve() != args.datadir
            or values[1] != str(args.port).encode() or values[2] != b"127.0.0.1"):
        raise CheckError("server is not the expected isolated loopback stand")


def read(cmd, label):
    # Avoid exposing server error text (which may contain connection or row details).
    env = {k: v for k, v in os.environ.items() if not k.startswith(("MYSQL_", "MARIADB_"))}
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=False,
                          env=env, timeout=120)
    if proc.returncode:
        raise CheckError(f"{label} failed (exit {proc.returncode})")
    return proc.stdout


def tables(args):
    result = read(
        command(args, "mariadb", "--batch", "--skip-column-names",
                "--raw", "--database=" + args.database, "--execute="
                "SELECT TABLE_NAME FROM information_schema.TABLES "
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' "
                "ORDER BY BINARY TABLE_NAME"),
        "table inventory",
    )
    try:
        names = result.decode("ascii").splitlines()
    except UnicodeError:
        raise CheckError("unsupported table name") from None
    if not names or len(set(names)) != len(names) or not all(IDENTIFIER.fullmatch(n) for n in names):
        raise CheckError("test schema must contain at least one base table and use ASCII identifiers")
    return names


def check_tables(args):
    names = tables(args)
    hashes = {}
    for name in names:
        common = ("--single-transaction", "--skip-lock-tables", "--skip-comments",
                  "--skip-dump-date", "--hex-blob")
        def dump(label, *options):
            return read(command(args, "mariadb-dump", *common,
                                *options, args.database, name), f"{name}: {label}")

        schema = dump("schema dump", "--no-data")
        data = dump("data dump", "--no-create-info", "--skip-triggers",
                    "--skip-extended-insert")
        row_prefix = f"INSERT INTO `{name}` VALUES ".encode("ascii")
        lines = data.split(b"\n")
        rows = sorted(line for line in lines if line.startswith(row_prefix))
        header = [line for line in lines if not line.startswith(row_prefix)]
        # Fail closed if our dump format did not recognise actual INSERT statements.
        if any(line.startswith(b"INSERT ") for line in header):
            raise CheckError(f"{name}: unexpected row dump format")
        h = hashlib.sha256()
        for block in (schema, b"\n".join(header), b"\n".join(rows)):
            h.update(len(block).to_bytes(8, "big"))
            h.update(block)
        hashes[name] = h.hexdigest()
    if names != tables(args):
        raise CheckError("table inventory changed during capture; stop writers and retry")
    return {"format": FORMAT, "database": args.database, "tables": hashes}


def load_baseline(path, database):
    value = json.loads(path.read_text(encoding="utf-8"))
    if (not isinstance(value, dict) or set(value) != {"format", "database", "tables"}
            or value["format"] != FORMAT or value["database"] != database
            or not isinstance(value["tables"], dict) or not value["tables"]
            or not all(IDENTIFIER.fullmatch(k) and isinstance(v, str) and HEX_DIGEST.fullmatch(v)
                       for k, v in value["tables"].items())):
        raise CheckError("invalid baseline, wrong test database, or unsupported baseline format")
    return value["tables"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("snapshot", "compare"))
    parser.add_argument("--datadir", type=Path, required=True)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--database", required=True, help="must start with l2dex_test_")
    parser.add_argument("--user", default="root", help="passwordless account on the isolated stand")
    parser.add_argument("--baseline", type=Path, required=True)
    args = parser.parse_args()
    try:
        if not DB_NAME.fullmatch(args.database) or not IDENTIFIER.fullmatch(args.user):
            raise CheckError("database must be l2dex_test_<name> and user must be a plain identifier")
        if not 1024 <= args.port <= 65535:
            raise CheckError("stand must use a non-privileged loopback port")
        args.datadir = private_datadir(args.datadir)
        before = load_baseline(args.baseline, args.database) if args.mode == "compare" else None
        check_stand(args)
        after = check_tables(args)
        check_stand(args)
        if before is None:
            fd = os.open(args.baseline, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as file:
                file.write(json.dumps(after, indent=2, sort_keys=True) + "\n")
            print(f"BASELINE: {len(after['tables'])} tables")
            return 0
        actual = after["tables"]
        names = sorted(before.keys() | actual.keys())
        changes = [
            (name, "ADDED" if name not in before else "MISSING" if name not in actual else "CHANGED")
            for name in names if before.get(name) != actual.get(name)
        ]
        for name, status in changes:
            print(f"{status}: {name}")
        print(f"MISMATCH: {len(changes)} tables" if changes else f"MATCH: {len(actual)} tables")
        return int(bool(changes))
    except CheckError as error:
        print(f"ERROR: {error}", file=sys.stderr)
    except FileExistsError:
        print("ERROR: baseline already exists; choose a fresh path", file=sys.stderr)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        print("ERROR: cannot read stand metadata or baseline, or complete a MariaDB tool", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
