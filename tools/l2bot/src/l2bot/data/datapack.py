"""Поиск папки xml datapack (локальный dist или Windows-пакет)."""

from __future__ import annotations

import os
import xml.etree.ElementTree as ET
from functools import lru_cache
from pathlib import Path

_HERE = Path(__file__).resolve()


def datapack_xml_dir() -> Path | None:
    """Первая ПОЛНАЯ папка xml (npcs, spawnlist, items, skills).

    Неполная папка (например, снимок data/xml в репозитории) не перекрывает полный datapack —
    о ней пишется предупреждение datapack_partial.
    """
    env = os.environ.get("L2_DATAPACK", "").strip()
    candidates = []
    if env:
        p = Path(env)
        candidates.append(p)
        candidates.append(p / "xml")
        candidates.append(p / "data" / "xml")
    # репозиторий: .../l2-bot/src/l2bot/data -> parents[3] = l2-bot
    repo = _HERE.parents[3]
    # Снимок XML для офлайн-тестов Codex (без gameserver), см. data/xml/README.md
    candidates.append(repo / "data" / "xml")
    candidates.append(repo / "server" / "dist" / "gameserver" / "data" / "xml")
    # исходный datapack aCis (есть даже без собранного server/dist)
    candidates.append(repo / "server" / "acis" / "aCis_datapack" / "data" / "xml")
    # Windows: L2-bot-win/bot/src/l2bot/data -> parents[4] = L2-bot-win
    if len(_HERE.parents) >= 5:
        win = _HERE.parents[4]
        candidates.append(win / "server" / "gameserver" / "data" / "xml")
    cwd = Path.cwd()
    candidates.extend([
        cwd / "server" / "dist" / "gameserver" / "data" / "xml",
        cwd / "server" / "gameserver" / "data" / "xml",
    ])
    seen: set[Path] = set()
    for raw in candidates:
        try:
            path = raw.resolve()
        except OSError:
            continue
        if path in seen:
            continue
        seen.add(path)
        if not path.is_dir():
            continue
        present = [name for name in REQUIRED_DIRS if (path / name).is_dir()]
        if len(present) == len(REQUIRED_DIRS):
            return path
        if present or any(path.iterdir()):
            _warn_partial(path, tuple(name for name in REQUIRED_DIRS if name not in present))
    return None


REQUIRED_DIRS = ("npcs", "spawnlist", "items", "skills")


@lru_cache(maxsize=16)
def _warn_partial(path: Path, missing: tuple[str, ...] | list[str]) -> None:
    import logging
    logging.getLogger("l2bot.data").warning(
        "datapack_partial", extra={"path": str(path), "missing": ",".join(missing)})


@lru_cache(maxsize=32)
def _entries(path: Path) -> dict[int, ET.Element]:
    try:
        return {int(entry.attrib["id"]): entry for entry in ET.parse(path).getroot() if "id" in entry.attrib}
    except (OSError, ET.ParseError, ValueError):
        return {}


def xml_entry(folder: str, entry_id: int) -> ET.Element | None:
    xml = datapack_xml_dir()
    if xml is None:
        return None
    size = 1000 if folder == "npcs" else 100
    start = entry_id // size * size
    return _entries(xml / folder / f"{start:04d}-{start + size - 1:04d}.xml").get(entry_id)


def xml_sets(entry: ET.Element) -> dict[str, str]:
    return {node.attrib["name"]: node.get("val", "") for node in entry.findall("set")}


def mobius_skill_entry(skill_id: int) -> ET.Element | None:
    """Skill from the Mobius datapack (data/stats/skills/NNNNN-NNNNN.xml), used when no aCis datapack is set."""
    try:
        from l2bot.data.mobius import data_root

        root = data_root()
    except (FileNotFoundError, ImportError):
        return None
    start = skill_id // 100 * 100
    return _entries(root / "stats" / "skills" / f"{start:05d}-{start + 99:05d}.xml").get(skill_id)
