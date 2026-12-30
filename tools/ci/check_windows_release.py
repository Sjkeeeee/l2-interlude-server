#!/usr/bin/env python3
"""Read-only release gate for an already assembled Interlude Windows archive."""
import argparse
from decimal import Decimal
from hashlib import file_digest
from pathlib import Path, PurePosixPath
import re
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("archive", type=Path)
parser.add_argument("--source-commit")
parser.add_argument("--release-tag")
args = parser.parse_args()
archive = args.archive
def require(condition, label):
    if not condition:
        raise SystemExit("FAIL: " + label)

with zipfile.ZipFile(archive) as z:
    require(z.testzip() is None, "ZIP CRC")
    names = z.namelist()
    require(len(names) == len({n.casefold().rstrip("/") for n in names}), "duplicate Windows paths")
    banned_files = []
    secret_matches = []
    patterns = re.compile(rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----|\b(?:ghp_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,}|xai-[A-Za-z0-9]{40,}|sk-proj-[A-Za-z0-9_\-]{35,}|AKIA[A-Z0-9]{16})\b")
    for entry in z.infolist():
        n = entry.filename
        p = PurePosixPath(n.lower())
        require(not p.is_absolute() and ".." not in p.parts and ":" not in n and "\\" not in n, "unsafe path")
        if entry.is_dir():
            continue
        if p.name in {"hexid.txt", ".env", "id_rsa", "id_ed25519", "thumbs.db", ".ds_store"} or p.suffix in {".log", ".lck", ".tmp", ".bak", ".swp", ".pfx", ".p12", ".pem", ".key", ".class", ".dmp"} or re.search(r"\.log\.\d+$", p.name) or ({"log", "logs", "tmp", ".git", "__pycache__"} & set(p.parts)):
            banned_files.append(n)
        if p.suffix in {".ini", ".cfg", ".txt", ".xml", ".sql", ".ps1", ".bat", ".sh", ".json", ".properties", ".yml", ".yaml", ".md"} and patterns.search(z.read(entry)):
            secret_matches.append(n)
    require(not banned_files, "log, key or temporary file: " + ", ".join(banned_files))
    require(not secret_matches, "credential pattern in: " + ", ".join(secret_matches))
    def ini(name):
        return z.read(name).decode("utf-8-sig")
    def value(config, key):
        matches = re.findall(rf"(?m)^[ \t]*{key}[ \t]*=[ \t]*([^\r\n]*)", config)
        require(len(matches) == 1, "missing or duplicate " + key)
        return matches[0].strip()
    rates = ini("game/config/Rates.ini")
    for k in ("RateXp", "RateSp", "RatePartyXp", "RatePartySp", "QuestItemDropAmountMultiplier", "RateQuestRewardXP", "RateQuestRewardSP", "RateQuestRewardAdena", "RateQuestReward", "RateQuestRewardPotion", "RateQuestRewardScroll", "RateQuestRewardRecipe", "RateQuestRewardMaterial"):
        require(Decimal(value(rates, k)) == 1, k)
    require(value(rates, "UseQuestRewardMultipliers").lower() == "false", "UseQuestRewardMultipliers")
    require(value(ini("game/config/Custom/ServerStage.ini"), "StartStage") == "D", "StartStage")
    ph = ini("game/config/Custom/Phantom.ini")
    require(value(ph, "Enabled").lower() == "true" and value(ph, "AutoSpawnCount") == "60" and value(ph, "StrictX1Economy").lower() == "true" and not value(ph, "GrokApiKey"), "Phantom defaults")
    require(not re.search(rb"\bINSERT\b", z.read("db_installer/sql/login/gameservers.sql"), re.I), "gameservers.sql contains INSERT")
    for name in ("README_RU.txt", "VERSIONS.txt"):
        doc = z.read(name)
        require(doc.startswith(b"\xef\xbb\xbf") and b"\r\n" in doc
                and not re.search(rb"(?<!\r)\n|\r(?!\n)", doc), f"{name} must use BOM + CRLF")
        doc.decode("utf-8-sig")
    versions = ini("VERSIONS.txt").splitlines()
    if args.source_commit:
        require(versions.count(f"Source commit : {args.source_commit}") == 1, "source commit in VERSIONS.txt")
    if args.release_tag:
        require(versions.count(f"Server        : fork Sjkeeeee/l2-interlude-server, {args.release_tag}") == 1,
                "release tag in VERSIONS.txt")
    for n in ("libs/GameServer.jar", "libs/LoginServer.jar", "db_installer/DatabaseInstaller.jar", "install.bat", "stop_all.bat", "VERSIONS.txt"):
        require(z.getinfo(n).file_size > 0, "missing required payload: " + n)
print("PASS: file list, CRC, defaults x1/D/phantom on (60), empty gameservers seed, README/VERSIONS encoding and credential-pattern scan")
print(f"bytes={archive.stat().st_size}")
with archive.open("rb") as f:
    print("sha256=" + file_digest(f,"sha256").hexdigest())
