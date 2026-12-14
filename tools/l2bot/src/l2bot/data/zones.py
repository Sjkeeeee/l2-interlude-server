"""Загрузка зон прокачки из Codex YAML и подбор 1–3 рекомендованных."""

from __future__ import annotations

from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path

import yaml

from l2bot.data.races import race_of, race_ru

_CODEX = Path(__file__).resolve().parent / "codex"


@dataclass
class HuntPoint:
    id: str
    x: int
    y: int
    z: int
    radius: int = 2000


@dataclass
class ZoneMonster:
    id: int
    name: str
    level: int = 0
    aggressive: bool = False
    aggro_range: int = 0
    clan: str | None = None


@dataclass
class ZoneTown:
    id: str
    name_ru: str
    name_en: str = ""
    gatekeeper_npc_id: int = 0
    gatekeeper_name: str = ""
    gx: int = 0
    gy: int = 0
    gz: int = 0


@dataclass
class HuntZone:
    id: str
    name_en: str
    name_ru: str
    level_min: int
    level_max: int
    recommended: str = "both"
    town: ZoneTown | None = None
    hunting_points: list[HuntPoint] = field(default_factory=list)
    monsters: list[ZoneMonster] = field(default_factory=list)
    danger_ids: set[int] = field(default_factory=set)
    danger_names: list[str] = field(default_factory=list)
    notes: str = ""

    def name(self, lang: str = "ru") -> str:
        return self.name_ru if lang == "ru" and self.name_ru else self.name_en

    def target_ids(self, *, min_level: int | None = None, max_level: int | None = None) -> set[int]:
        out: set[int] = set()
        for m in self.monsters:
            if min_level is not None and m.level and m.level < min_level:
                continue
            if max_level is not None and m.level and m.level > max_level:
                continue
            out.add(int(m.id))
        return out

    def nearest_point(self, x: int, y: int) -> HuntPoint | None:
        if not self.hunting_points:
            return None
        return min(self.hunting_points, key=lambda p: (p.x - x) ** 2 + (p.y - y) ** 2)


def _codex_dir() -> Path:
    return _CODEX


def _name_pair(raw) -> tuple[str, str]:
    if isinstance(raw, dict):
        return str(raw.get("en") or ""), str(raw.get("ru") or raw.get("en") or "")
    return str(raw or ""), str(raw or "")


def _load_zone(path: Path) -> HuntZone:
    raw = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    en, ru = _name_pair(raw.get("name"))
    lr = raw.get("level_range") or [1, 1]
    town_raw = raw.get("nearest_town") or {}
    gpos = town_raw.get("gatekeeper_pos") or {}
    town = ZoneTown(
        id=str(town_raw.get("id") or ""),
        name_ru=str(town_raw.get("name_ru") or town_raw.get("name_en") or ""),
        name_en=str(town_raw.get("name_en") or ""),
        gatekeeper_npc_id=int(town_raw.get("gatekeeper_npc_id") or 0),
        gatekeeper_name=str(town_raw.get("gatekeeper_name") or ""),
        gx=int(gpos.get("x") or 0),
        gy=int(gpos.get("y") or 0),
        gz=int(gpos.get("z") or 0),
    )
    points = [
        HuntPoint(
            id=str(p.get("id") or f"p{i}"),
            x=int(p.get("x") or 0),
            y=int(p.get("y") or 0),
            z=int(p.get("z") or 0),
            radius=int(p.get("radius") or 2000),
        )
        for i, p in enumerate(raw.get("hunting_points") or [])
        if p
    ]
    monsters = [
        ZoneMonster(
            id=int(m.get("id") or 0),
            name=str(m.get("name") or m.get("id") or ""),
            level=int(m.get("level") or 0),
            aggressive=bool(m.get("aggressive")),
            aggro_range=int(m.get("aggro_range") or 0),
            clan=m.get("clan"),
        )
        for m in (raw.get("monsters") or [])
        if m and m.get("id")
    ]
    danger_ids: set[int] = set()
    danger_names: list[str] = []
    dangers = raw.get("dangers") or {}
    if isinstance(dangers, dict):
        groups = []
        for key in ("packs", "raid_bosses", "strong_mobs"):
            groups.extend(dangers.get(key) or [])
        for e in groups:
            if isinstance(e, dict) and e.get("id"):
                danger_ids.add(int(e["id"]))
                nm = str(e.get("name") or e["id"])
                if nm not in danger_names:
                    danger_names.append(nm)
            elif isinstance(e, int):
                danger_ids.add(int(e))
    return HuntZone(
        id=str(raw.get("id") or path.stem),
        name_en=en,
        name_ru=ru or en,
        level_min=int(lr[0] if lr else 1),
        level_max=int(lr[1] if lr and len(lr) > 1 else lr[0] if lr else 1),
        recommended=str(raw.get("recommended") or "both"),
        town=town,
        hunting_points=points,
        monsters=monsters,
        danger_ids=danger_ids,
        danger_names=danger_names,
        notes=str(raw.get("notes") or ""),
    )


@lru_cache(maxsize=1)
def load_zones() -> dict[str, HuntZone]:
    out: dict[str, HuntZone] = {}
    folder = _codex_dir() / "zones"
    if not folder.is_dir():
        return out
    for path in sorted(folder.glob("*.yaml")):
        if path.name == "index.yaml":
            continue
        zone = _load_zone(path)
        out[zone.id] = zone
    return out


@lru_cache(maxsize=1)
def load_zone_index() -> dict[str, dict[int, list[str]]]:
    path = _codex_dir() / "zones" / "index.yaml"
    if not path.is_file():
        return {}
    raw = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    races = raw.get("races") or {}
    out: dict[str, dict[int, list[str]]] = {}
    for race, block in races.items():
        levels = (block or {}).get("levels") or {}
        out[str(race)] = {int(lv): [str(z) for z in (ids or [])] for lv, ids in levels.items()}
    return out


def recommend_zones(race: str, level: int, limit: int = 3, *, solo: bool = False) -> list[HuntZone]:
    """1–3 зоны из индекса раса+уровень; запасной вариант — по level_range."""
    zones = load_zones()
    index = load_zone_index()
    ids: list[str] = []
    table = index.get(race) or {}
    if table:
        # ближайший описанный уровень, если точного нет
        if int(level) in table:
            ids = list(table[int(level)])
        else:
            keys = sorted(table)
            if keys:
                nearest = min(keys, key=lambda k: abs(k - int(level)))
                ids = list(table[nearest])
    found: list[HuntZone] = []
    seen: set[str] = set()
    for zid in ids:
        zone = zones.get(zid)
        if zone and zid not in seen and (not solo or zone.recommended != "party"):
            found.append(zone)
            seen.add(zid)
        if len(found) >= limit:
            return found
    if found:
        return found
    # запас: зоны, чей диапазон покрывает уровень
    scored = []
    for zone in zones.values():
        if zone.level_min <= int(level) <= zone.level_max and (not solo or zone.recommended != "party"):
            scored.append(zone)
    scored.sort(key=lambda z: (z.level_max - z.level_min, z.level_min))
    return scored[:limit]


def format_zone_advice(class_id: int, level: int, *, limit: int = 3, role: str = "") -> str:
    race = race_of(class_id)
    zones = recommend_zones(race, int(level or 1), limit=limit)
    who = race_ru(race)
    if not zones:
        return f"Для {int(level or 1)} ур. ({who}) не нашёл рекомендованных зон."
    parts = [f"Для {int(level or 1)} ур. ({who}):"]
    for i, zone in enumerate(zones, 1):
        town = zone.town
        town_s = ""
        if town and (town.name_ru or town.gatekeeper_name):
            town_s = f", город — {town.name_ru or town.name_en}"
            if town.gatekeeper_name:
                town_s += f" (врата {town.gatekeeper_name})"
        mobs = ", ".join(m.name for m in zone.monsters[:4]) or "цели из списка зоны"
        danger = ""
        if zone.danger_names:
            danger = f" Осторожно: {', '.join(zone.danger_names[:3])}."
        parts.append(
            f"{i}) {zone.name()} ({zone.level_min}–{zone.level_max}){town_s}. Цели: {mobs}.{danger}"
        )
    return " ".join(parts)
