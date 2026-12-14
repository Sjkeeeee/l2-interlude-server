"""Тренеры классов из npc.xml + spawnlist aCis."""

from __future__ import annotations

import logging
import math
import re
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir

LOGGER = logging.getLogger("l2bot.data")

# В пределах этой дистанции считаем, что бот «в городе» и может дойти до тренера пешком.
TOWN_RADIUS = 25000
INTERACT_DISTANCE = 150


@dataclass(frozen=True)
class TrainerSpawn:
    npc_id: int
    name: str
    title: str
    classes: tuple[int, ...]
    x: int
    y: int
    z: int

    def distance_xy(self, x: int, y: int) -> float:
        return math.hypot(self.x - x, self.y - y)


def _parse_trainers(xml: Path) -> dict[int, tuple[str, str, tuple[int, ...]]]:
    out: dict[int, tuple[str, str, tuple[int, ...]]] = {}
    folder = xml / "npcs"
    if not folder.is_dir():
        return out
    npc_re = re.compile(
        r'<npc id="(\d+)" name="([^"]*)" title="([^"]*)"[^>]*>(.*?)</npc>',
        re.S,
    )
    teach_re = re.compile(r'<teachTo classes="([^"]+)"')
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in npc_re.finditer(text):
            tm = teach_re.search(m.group(4))
            if not tm:
                continue
            classes = tuple(int(x) for x in tm.group(1).split(";") if x.strip().isdigit())
            if not classes:
                continue
            out[int(m.group(1))] = (m.group(2), m.group(3), classes)
    return out


def _parse_spawns(xml: Path, npc_ids: set[int]) -> list[tuple[int, int, int, int]]:
    rows: list[tuple[int, int, int, int]] = []
    folder = xml / "spawnlist"
    if not folder.is_dir():
        return rows
    # <npc id="30158" pos="45919;52414;-2795;49152" .../>
    pat = re.compile(r'<npc id="(\d+)" pos="(-?\d+);(-?\d+);(-?\d+);')
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in pat.finditer(text):
            nid = int(m.group(1))
            if nid in npc_ids:
                rows.append((nid, int(m.group(2)), int(m.group(3)), int(m.group(4))))
    return rows


@lru_cache(maxsize=1)
def all_trainer_spawns() -> tuple[TrainerSpawn, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        LOGGER.warning("datapack_xml_missing")
        return ()
    trainers = _parse_trainers(xml)
    spawns = _parse_spawns(xml, set(trainers))
    out: list[TrainerSpawn] = []
    for nid, x, y, z in spawns:
        name, title, classes = trainers[nid]
        out.append(TrainerSpawn(nid, name, title, classes, x, y, z))
    LOGGER.info("trainers_loaded", extra={"npcs": len(trainers), "spawns": len(out)})
    return tuple(out)


def trainers_for_class(class_id: int) -> list[TrainerSpawn]:
    return [t for t in all_trainer_spawns() if int(class_id) in t.classes]


def nearest_trainer(class_id: int, x: int, y: int) -> TrainerSpawn | None:
    found = trainers_for_class(class_id)
    if not found:
        return None
    return min(found, key=lambda t: t.distance_xy(x, y))


def trainer_in_town(class_id: int, x: int, y: int, radius: int = TOWN_RADIUS) -> TrainerSpawn | None:
    t = nearest_trainer(class_id, x, y)
    if t is None or t.distance_xy(x, y) > radius:
        return None
    return t
