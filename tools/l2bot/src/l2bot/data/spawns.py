"""Точки поиска мировых NPC по XML spawnlist."""

from __future__ import annotations

import xml.etree.ElementTree as ET
from collections import defaultdict
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir

Point = tuple[int, int, int]


def _territory_point(territory: ET.Element) -> Point | None:
    nodes = territory.findall("node")
    if not nodes:
        return None
    try:
        x = round(sum(int(node.attrib["x"]) for node in nodes) / len(nodes))
        y = round(sum(int(node.attrib["y"]) for node in nodes) / len(nodes))
        z = (int(territory.attrib["minZ"]) + int(territory.attrib["maxZ"])) // 2
    except (KeyError, ValueError):
        return None
    return x, y, z


@lru_cache(maxsize=2)
def _spawn_index(xml: Path) -> dict[int, set[Point]]:
    points: dict[int, set[Point]] = defaultdict(set)
    for path in sorted((xml / "spawnlist").glob("*.xml")):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        territories = {territory.get("name"): _territory_point(territory) for territory in root.iter("territory")}
        for maker in root.iter("npcmaker"):
            if maker.get("event"):
                continue
            area = territories.get(maker.get("territory"))
            for npc in maker.findall("npc"):
                try:
                    template = int(npc.attrib["id"])
                    parts = npc.get("pos", "").split(";")
                    point = (int(parts[0]), int(parts[1]), int(parts[2])) if len(parts) >= 3 else area
                except (KeyError, ValueError):
                    continue
                if point is not None:
                    points[template].add(point)
    return points


def spawn_search_points(npc_ids: set[int], origin: Point) -> list[Point]:
    xml = datapack_xml_dir()
    if xml is None:
        return []
    index = _spawn_index(xml)
    candidates = {point for npc_id in npc_ids for point in index.get(npc_id, ())}
    x, y, z = origin
    return sorted(candidates, key=lambda p: ((p[0] - x) ** 2 + (p[1] - y) ** 2 + (p[2] - z) ** 2, p))


AggroSpawn = tuple[int, int, int, int, int]  # x, y, z, радиус, макс. уровень агрессивного моба
AGGRO_SPAWN_MARGIN = 300  # к радиусу территории: моб гуляет и тянет соседей (clanRange)


@lru_cache(maxsize=2)
def _aggro_spawns(xml: Path) -> tuple[AggroSpawn, ...]:
    from l2bot.data.datapack import xml_entry, xml_sets

    @lru_cache(maxsize=None)
    def info(npc_id: int) -> tuple[int, int]:
        entry = xml_entry("npcs", npc_id)
        if entry is None:
            return 0, 0
        values = xml_sets(entry)
        try:
            return int(values.get("aggroRange", "0")), int(values.get("level", "0"))
        except ValueError:
            return 0, 0

    out: list[AggroSpawn] = []
    for path in sorted((xml / "spawnlist").glob("*.xml")):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        shapes = {}
        for territory in root.iter("territory"):
            center = _territory_point(territory)
            if center is None:
                continue
            reach = max(((int(n.get("x", 0)) - center[0]) ** 2 + (int(n.get("y", 0)) - center[1]) ** 2) ** 0.5
                        for n in territory.findall("node"))
            shapes[territory.get("name")] = (center, int(reach))
        for maker in root.iter("npcmaker"):
            shape = shapes.get(maker.get("territory"))
            if maker.get("event") or shape is None:
                continue
            levels = [level for npc in maker.findall("npc")
                      if (stats := info(int(npc.get("id", "0"))))[0] > 0 and (level := stats[1]) > 0]
            if levels:
                (x, y, z), reach = shape
                out.append((x, y, z, reach + AGGRO_SPAWN_MARGIN, max(levels)))
    return tuple(out)


def aggro_spawn_areas(start: Point, goal: Point, my_level: int, *, margin: int = 3000,
                      level_gap: int = 3, max_radius: int = 1500) -> tuple[tuple[int, int, int, int], ...]:
    """Известные из spawnlist территории агрессивных мобов не слабее (мой уровень − level_gap) вдоль пути.

    Живой круг 4: TestDD 38–39 шёл от Bee Hive к Baraham прямо сквозь Hatu (40, aggroRange 1000) и умер дважды:
    видимые мобы — только ближние, а дальний путь строится заранее через всё поле.
    """
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    x0, x1 = sorted((start[0], goal[0]))
    y0, y1 = sorted((start[1], goal[1]))
    return tuple(
        (x, y, z, radius) for x, y, z, radius, level in _aggro_spawns(xml)
        if level >= my_level - level_gap and radius <= max_radius
        and x0 - margin <= x <= x1 + margin and y0 - margin <= y <= y1 + margin
        and not (abs(x - goal[0]) < radius and abs(y - goal[1]) < radius)  # цель сама в зоне — не штрафуем
    )
