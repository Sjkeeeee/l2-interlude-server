#!/usr/bin/env python3
"""Check that the evidence for a closed-beta review belongs to one exact build."""
import argparse
import hashlib
import json
import re
import sys
from pathlib import Path, PurePosixPath

LIMIT = 16 * 1024 * 1024
GATES = {
    "java27_build": "Ant / Java 27 and automated checks",
    "windows_install": "Fresh Windows install and game login from this ZIP",
    "windows_restore": "Backup, restore and saved progress on this ZIP",
    "inventory_integrity": "Item and adena accounting, including ordinary refusals",
    "player_walkthrough": "Real-player route from registration to early play",
    "x1_economy": "Player measurements of Interlude x1 income and costs",
    "player_load": "Representative session with real players",
}
STATUSES = ("pending", "failed", "passed")


class Invalid(ValueError):
    pass


def strict_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise Invalid(f"duplicate JSON key: {key}")
        result[key] = value
    return result


def read_object(path):
    with path.open("rb") as stream:
        raw = stream.read(LIMIT + 1)
    if len(raw) > LIMIT:
        raise Invalid("JSON exceeds size limit")
    obj = json.loads(raw, object_pairs_hook=strict_object)
    if not isinstance(obj, dict):
        raise Invalid("expected JSON object")
    return obj


def sha(value, length, label):
    if not isinstance(value, str) or not re.fullmatch(f"[0-9a-f]{{{length}}}", value):
        raise Invalid(f"invalid {label}; expected {length} lowercase hex characters")
    return value


def file_hash(path):
    if not path.is_file():
        raise Invalid("missing regular file")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def candidate(args):
    manifest = read_object(args.manifest)
    if type(manifest.get("schema")) is not int or manifest["schema"] != 1:
        raise Invalid("unsupported release manifest schema")
    commit = sha(manifest.get("source_commit"), 40, "manifest source commit")
    if commit != sha(args.expected_commit, 40, "expected commit"):
        raise Invalid("manifest source commit differs from expected commit")
    if manifest.get("archive") != args.archive.name:
        raise Invalid("archive name differs from release manifest")
    digest = sha(manifest.get("archive_sha256"), 64, "manifest archive SHA-256")
    if file_hash(args.archive) != digest:
        raise Invalid("archive SHA-256 differs from release manifest")
    return {"source_commit": commit, "archive_sha256": digest}


def evidence_path(root, filename):
    # Relative POSIX names only (including when this tool runs on Windows).
    if not isinstance(filename, str) or not re.fullmatch(
        r"[A-Za-z0-9_][A-Za-z0-9_.-]*(/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", filename
    ):
        raise Invalid("evidence filename must be a relative path with safe components")
    path = root
    for part in PurePosixPath(filename).parts:
        if part.endswith(".") or re.fullmatch(
            r"(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?", part
        ):
            raise Invalid("unsupported Windows filename in evidence path")
        path = path / part
        if path.is_symlink() or getattr(path, "is_junction", lambda: False)():
            raise Invalid("evidence path must not use a symlink or junction")
    if not path.resolve().is_relative_to(root):
        raise Invalid("evidence path escapes its designated folder")
    return path


def verify_row(row, key, identity, root):
    if not isinstance(row, dict):
        raise Invalid(f"{key}: expected an object")
    status = row.get("status")
    if status not in STATUSES:
        raise Invalid(f"{key}: invalid status")
    if status != "passed":
        return status
    try:
        if any(row.get(field) != value for field, value in identity.items()):
            raise Invalid("evidence is from a different commit or ZIP; re-run on this candidate")
        if not isinstance(row.get("summary"), str) or not row["summary"].strip():
            raise Invalid("missing summary")
        evidence = row.get("evidence")
        if not isinstance(evidence, list) or not evidence:
            raise Invalid("missing evidence files")
        seen = set()
        for item in evidence:
            if not isinstance(item, dict):
                raise Invalid("expected evidence object")
            filename = item.get("file")
            path = evidence_path(root, filename)
            if filename.casefold() in seen:
                raise Invalid("duplicate evidence file")
            seen.add(filename.casefold())
            expected = sha(item.get("sha256"), 64, "evidence SHA-256")
            if file_hash(path) != expected:
                raise Invalid("evidence SHA-256 differs")
    except (ValueError, OSError) as exc:
        raise Invalid(f"{key}: {exc}") from exc
    return status


def check(args, identity):
    receipt = read_object(args.receipt)
    if type(receipt.get("schema")) is not int or receipt["schema"] != 1:
        raise Invalid("unsupported receipt schema")
    rows = receipt.get("checks")
    if not isinstance(rows, dict) or set(rows) != set(GATES):
        raise Invalid("receipt must contain exactly the required checks")
    root_arg = args.evidence_dir if args.evidence_dir else args.receipt.parent
    root = root_arg.resolve(strict=True)
    if not root.is_dir():
        raise Invalid("evidence root must be a directory")
    result = {key: verify_row(rows[key], key, identity, root) for key in GATES}
    report = {"result": "READY_FOR_REVIEW" if all(v == "passed" for v in result.values())
              else "HOLD", **identity, "checks": result}
    print(json.dumps(report, indent=2))
    return 0 if report["result"] == "READY_FOR_REVIEW" else 10


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("init", "check"))
    parser.add_argument("--expected-commit", required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--archive", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    parser.add_argument("--evidence-dir", type=Path)
    args = parser.parse_args()
    try:
        identity = candidate(args)
        if args.command == "check":
            return check(args, identity)
        template = {"schema": 1, "checks": {
            name: {"status": "pending", **identity, "summary": "", "evidence": []}
            for name in GATES
        }}
        with args.receipt.open("x", encoding="utf-8", newline="\n") as stream:
            json.dump(template, stream, indent=2)
            stream.write("\n")
        return 0
    except (ValueError, OSError, RecursionError) as exc:
        print(f"INVALID: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
