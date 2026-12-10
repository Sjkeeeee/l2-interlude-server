"""Таблица опыта Interlude и уровни NPC из datapack."""

from __future__ import annotations

import logging
import re
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir

LOGGER = logging.getLogger("l2bot.data")

# requiredExpToLevelUp — накопленный опыт *на входе* в этот уровень (aCis playerLevels.xml).
_FALLBACK_EXP = {
    1: 0, 2: 68, 3: 363, 4: 1168, 5: 2884, 6: 6038, 7: 11287, 8: 19423, 9: 31378,
    10: 48229, 11: 71201, 12: 101676, 13: 141192, 14: 191452, 15: 254327, 16: 331864,
    17: 426284, 18: 539995, 19: 675590, 20: 835854,
}


@lru_cache(maxsize=1)
def exp_table() -> dict[int, int]:
    xml = datapack_xml_dir()
    table = dict(_FALLBACK_EXP)
    if xml is None:
        return table
    path = xml / "playerLevels.xml"
    if not path.is_file():
        return table
    text = path.read_text(encoding="utf-8", errors="replace")
    for m in re.finditer(r'level="(\d+)"[^>]*requiredExpToLevelUp="(\d+)"', text):
        table[int(m.group(1))] = int(m.group(2))
    return table


def level_for_exp(exp: int) -> int:
    """Максимальный уровень, для которого накопленный опыт уже достаточен."""
    table = exp_table()
    level = 1
    for lvl, need in sorted(table.items()):
        if int(exp) >= int(need):
            level = int(lvl)
        else:
            break
    return level


def sync_level_from_exp(world) -> bool:
    """Подтянуть world.me.level, если опыт уже перешёл порог. Никогда не понижает."""
    me = getattr(world, "me", None)
    if me is None:
        return False
    derived = level_for_exp(int(getattr(world, "exp", 0) or 0))
    current = int(getattr(me, "level", 0) or 0)
    if derived > current:
        me.level = derived
        return True
    return False


def exp_percent(level: int, exp: int) -> float:
    table = exp_table()
    start = table.get(int(level), 0)
    nxt = table.get(int(level) + 1)
    if nxt is None or nxt <= start:
        return 0.0
    return max(0.0, min(100.0, 100.0 * (int(exp) - start) / (nxt - start)))


@lru_cache(maxsize=1)
def npc_levels() -> dict[int, int]:
    xml = datapack_xml_dir()
    out: dict[int, int] = {}
    if xml is None:
        return out
    folder = xml / "npcs"
    if not folder.is_dir():
        return out
    id_re = re.compile(r'<npc id="(\d+)"')
    lvl_re = re.compile(r'name="level" val="(\d+)"')
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        parts = re.split(r'(?=<npc )', text)
        for part in parts:
            im = id_re.search(part)
            lm = lvl_re.search(part)
            if im and lm:
                out[int(im.group(1))] = int(lm.group(1))
    LOGGER.info("npc_levels_loaded", extra={"count": len(out)})
    return out


def npc_level(npc_id: int) -> int | None:
    if not npc_id:
        return None
    return npc_levels().get(int(npc_id))
