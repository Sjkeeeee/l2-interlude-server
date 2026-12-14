#!/usr/bin/env python3
"""Сверка spawn_mode мобов в квестовых YAML со spawnlist aCis и скриптами квестов.

script  — моба спавнит скрипт квеста (addSpawn), в spawnlist его нет;
world   — стоит в spawnlist (обычный спавн).
Печатает расхождения; --fix переписывает spawn_mode в YAML (только строки spawn_mode).
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

import yaml

REPO = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO / "src"))
from l2bot.data.datapack import datapack_xml_dir as datapack_dir  # noqa: E402

QUESTS = REPO / "src" / "l2bot" / "data" / "codex" / "quests"


def spawnlist_ids(xml_root: Path) -> set[int]:
    ids: set[int] = set()
    for f in (xml_root / "spawnlist").rglob("*.xml"):
        ids.update(int(m) for m in re.findall(r'<npc\s+id="(\d+)"', f.read_text(encoding="utf-8", errors="ignore")))
    return ids


def java_source(name: str) -> str:
    for root in (REPO / "server" / "acis",):
        for f in root.rglob(name):
            return f.read_text(encoding="utf-8", errors="ignore")
    return ""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--fix", action="store_true")
    args = ap.parse_args()
    xml = datapack_dir()
    if xml is None:
        print("нет полного datapack", file=sys.stderr)
        return 2
    spawned = spawnlist_ids(Path(xml))
    issues = 0
    for path in sorted(QUESTS.glob("q*.yaml")):
        data = yaml.safe_load(path.read_text(encoding="utf-8"))
        src = java_source(str(data.get("java_file") or ""))
        text = path.read_text(encoding="utf-8")
        changed = text
        for mob in data.get("mobs") or ():
            mid = int(mob["id"])
            mode = mob.get("spawn_mode")
            in_list = mid in spawned
            by_script = bool(src) and re.search(rf"addSpawn\(\s*(?:\w+\s*,\s*)?{mid}\b|\b{mid}\b[^;\n]*addSpawn|addSpawn\([^;]*\b{mid}\b", src) is not None
            want = "world" if in_list else ("script" if by_script else mode)
            if mode == "script" and in_list:
                want = "world"
            if want != mode:
                issues += 1
                print(f"{path.name}: {mid} {mob.get('name')}: spawn_mode={mode!r} -> {want!r} "
                      f"(spawnlist={in_list}, addSpawn={by_script})")
                if args.fix:
                    pat = re.compile(rf"(- id: {mid}\n(?:\s+(?!- id:)[^\n]*\n)*?\s+spawn_mode: )(\w+)")
                    if pat.search(changed):
                        changed = pat.sub(lambda m: m.group(1) + want, changed, count=1)
                    else:
                        pat2 = re.compile(rf"(- id: {mid}\n(?:\s+(?!- id:)[^\n]*\n)*?)(?=\s*- id:|\S)")
                        print(f"  !! не нашёл строку spawn_mode для {mid}, правьте вручную")
            elif mode is None and not in_list and not by_script:
                print(f"{path.name}: {mid} {mob.get('name')}: нет ни в spawnlist, ни в addSpawn (дроп/особый спавн?)")
        if args.fix and changed != text:
            path.write_text(changed, encoding="utf-8")
    print(f"расхождений: {issues}")
    return 1 if issues else 0


if __name__ == "__main__":
    raise SystemExit(main())
