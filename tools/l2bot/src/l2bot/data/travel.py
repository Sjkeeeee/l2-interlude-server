"""Города, врата и телепорты datapack для обучения скиллов."""

from __future__ import annotations

import math
import re
from collections.abc import Mapping
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from xml.etree import ElementTree

from l2bot.data.datapack import datapack_xml_dir
from l2bot.data.protected_areas import protected_area_at
from l2bot.data.trainers import _parse_spawns
from l2bot.geo.conv import FIRST_REGION_X, FIRST_REGION_Y, REGION_CELLS, geo_xy

# Scroll of Escape / Blessed Scroll of Escape (Interlude).
SOE_ITEM_ID = 736
BLESSED_SOE_ITEM_ID = 1538
SOE_ITEMS = (BLESSED_SOE_ITEM_ID, SOE_ITEM_ID)  # предпочитаем Blessed
ADENA_ID = 57


@dataclass(frozen=True)
class Town:
    key: str
    name_en: str
    name_ru: str
    x: int
    y: int
    z: int
    radius: int = 18000

    def distance_xy(self, x: int, y: int) -> float:
        return math.hypot(self.x - x, self.y - y)


@dataclass(frozen=True)
class GatekeeperSpawn:
    npc_id: int
    name: str
    x: int
    y: int
    z: int

    def distance_xy(self, x: int, y: int) -> float:
        return math.hypot(self.x - x, self.y - y)


@dataclass(frozen=True)
class TeleportDest:
    npc_id: int
    index: int
    desc: str
    typ: str
    price_id: int
    price_count: int
    x: int
    y: int
    z: int

    def distance_xy(self, x: int, y: int) -> float:
        return math.hypot(self.x - x, self.y - y)


@dataclass(frozen=True)
class GatekeeperRoute:
    gatekeeper: GatekeeperSpawn
    dest: TeleportDest
    approach: float
    onward: float

    @property
    def walking_cost(self) -> float:
        # A long approach to the gatekeeper leaves the character in the current area longer.
        return 2 * self.approach + self.onward


# Центры городов Interlude (по типичным точкам телепорта / рестарта).
TOWNS: tuple[Town, ...] = (
    Town("elven_village", "Elven Village", "Эльфийская деревня", 45800, 50700, -3050, 20000),
    Town("talking_island", "Talking Island Village", "Деревня Говорящего Острова", -84318, 244581, -3730, 18000),
    Town("dark_elf_village", "Dark Elf Village", "Деревня Тёмных Эльфов", 9716, 15502, -4500, 18000),
    Town("orc_village", "Orc Village", "Деревня Орков", -45186, -112459, -236, 18000),
    Town("dwarven_village", "Dwarven Village", "Деревня Гномов", 115120, -178112, -916, 18000),
    Town("gludin", "The Village of Gludin", "Глудин", -80749, 149834, -3043, 20000),
    Town("gludio", "The Town of Gludio", "Глудио", -12787, 122779, -3114, 18000),
    Town("dion", "The Town of Dion", "Дион", 15670, 142930, -2700, 18000),
    Town("floran", "Floran Village", "Флоран", 17800, 170000, -3500, 12000),
    Town("giran", "The Town of Giran", "Гиран", 83336, 147972, -3404, 22000),
    Town("oren", "The Town of Oren", "Орен", 82900, 53200, -1500, 18000),
    Town("hunter", "Hunters Village", "Деревня Охотников", 117000, 76900, -2700, 16000),
    Town("aden", "The Town of Aden", "Аден", 147450, 26900, -2200, 22000),
    Town("heine", "Heine", "Хейн", 111455, 219400, -3546, 20000),
    Town("goddard", "The Town of Goddard", "Годдард", 147728, -55500, -2730, 18000),
    Town("rune", "Rune Township", "Руна", 43800, -47700, -800, 20000),
    Town("schuttgart", "The Town of Schuttgart", "Шутгарт", 87300, -143300, -1300, 18000),
)


def nearest_town(x: int, y: int) -> Town | None:
    if not TOWNS:
        return None
    return min(TOWNS, key=lambda t: t.distance_xy(x, y))


def town_at(x: int, y: int) -> Town | None:
    t = nearest_town(x, y)
    if t is None or t.distance_xy(x, y) > t.radius:
        return None
    return t


def _parse_gatekeepers(xml: Path) -> dict[int, str]:
    folder = xml / "npcs"
    if not folder.is_dir():
        return {}
    npc_re = re.compile(r'<npc id="(\d+)" name="([^"]*)"[^>]*>(.*?)</npc>', re.S)
    out: dict[int, str] = {}
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in npc_re.finditer(text):
            body = m.group(3)
            if 'name="type" val="Gatekeeper"' in body or 'name="type" val="gatekeeper"' in body:
                out[int(m.group(1))] = m.group(2)
    return out


@lru_cache(maxsize=1)
def all_gatekeepers() -> tuple[GatekeeperSpawn, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    gks = _parse_gatekeepers(xml)
    if not gks:
        return ()
    rows = _parse_spawns(xml, set(gks))
    return tuple(
        GatekeeperSpawn(nid, gks[nid], x, y, z) for nid, x, y, z in rows
    )


def in_elven_ruins(point: tuple[int, int, int]) -> bool:
    gx, gy = geo_xy(point[0], point[1])
    region = (FIRST_REGION_X + gx // REGION_CELLS, FIRST_REGION_Y + gy // REGION_CELLS)
    return region == (21, 25)  # The separate dungeon region in spawnlist/21_25.xml.


@lru_cache(maxsize=2)
def _elven_ruins_teleports(xml: Path) -> dict[int, TeleportDest]:
    try:
        root = ElementTree.parse(xml / "instantTeleports.xml").getroot()
    except (OSError, ElementTree.ParseError):
        return {}
    destinations = {}
    for npc_id, desc in ((30427, "Elven Ruins"), (30429, "Elven Ruins entrance")):
        node = root.find(f"telPosList[@npcId='{npc_id}']/loc")
        if node is None:
            continue
        try:
            x, y, z = (int(node.attrib[axis]) for axis in ("x", "y", "z"))
        except (KeyError, ValueError):
            continue
        destinations[npc_id] = TeleportDest(npc_id, 0, desc, "INSTANT", ADENA_ID, 0, x, y, z)
    return destinations


def elven_ruins_transition(origin: tuple[int, int, int], goal: tuple[int, int, int]) -> GatekeeperRoute | None:
    inside = in_elven_ruins(origin)
    xml = datapack_xml_dir()
    if inside == in_elven_ruins(goal) or xml is None:
        return None
    npc_id = 30429 if inside else 30427
    dest = _elven_ruins_teleports(xml).get(npc_id)
    if dest is None or protected_area_at((dest.x, dest.y, dest.z)) is not None:
        return None
    gate = next((g for g in all_gatekeepers() if g.npc_id == npc_id
                 and in_elven_ruins((g.x, g.y, g.z)) == inside), None)
    if gate is None:
        return None
    return GatekeeperRoute(gate, dest, gate.distance_xy(*origin[:2]), dest.distance_xy(*goal[:2]))


def is_event_gatekeeper(gk: GatekeeperSpawn | int | str | None) -> bool:
    if isinstance(gk, GatekeeperSpawn):
        name = gk.name or ""
    elif isinstance(gk, str):
        name = gk
    elif isinstance(gk, int):
        name = next((g.name for g in all_gatekeepers() if g.npc_id == gk), "")
    else:
        name = ""
    n = name.lower()
    return "event" in n or "ивент" in n


def dest_is_town(dest: TeleportDest) -> bool:
    def normalized(name: str) -> str:
        return name.casefold().strip().removeprefix("the ")

    desc = normalized(dest.desc)
    return any(desc in (normalized(t.name_en), normalized(t.name_ru)) for t in TOWNS)


def usable_gatekeepers() -> list[GatekeeperSpawn]:
    """Обычные врата со STANDARD-телепортами, без ивентовых GK."""
    return [
        g for g in all_gatekeepers()
        if standard_teleports(g.npc_id) and not is_event_gatekeeper(g)
    ]


def town_gatekeepers() -> list[GatekeeperSpawn]:
    """Врата, у которых есть телепорт в город/деревню (Roxxy, Mirabel, Valentina…)."""
    return [g for g in usable_gatekeepers() if any(dest_is_town(d) for d in standard_teleports(g.npc_id))]


def overland_waypoints(sx: int, sy: int, sz: int, tx: int, ty: int, tz: int) -> list[tuple[int, int, int]]:
    """Обходы известных стен. Точки сняты с живого прогона Глудин → гавань (Allana)."""
    def near(x: int, y: int, cx: int, cy: int, r: int) -> bool:
        return (x - cx) ** 2 + (y - cy) ** 2 <= r * r

    pts: list[tuple[int, int, int]] = []
    # западная стена Глудина (~x=-84700): сначала на север, потом на запад к гавани
    from_gludin = -87000 < sx < -78000 and 147000 < sy < 155500
    to_harbor = near(tx, ty, -92310, 154223, 3500) or near(tx, ty, -93275, 147654, 3500)
    if from_gludin and to_harbor:
        # живой успешный путь: доходим до -83369,152032, оттуда строго на север, затем на запад
        if sx <= -82800 and sy < 153100:
            pts.append((-83400, 153200, -3200))
        if sy < 153100:
            pts.append((-84720, 153200, -3170))
        if sx > -89800:
            pts.append((-90083, 153900, -3620))

    return pts


def nearest_gatekeeper(x: int, y: int, *, town: bool = False) -> GatekeeperSpawn | None:
    found = town_gatekeepers() if town else usable_gatekeepers()
    if not found and not town:
        found = [g for g in all_gatekeepers() if not is_event_gatekeeper(g)]
    if not found:
        return None
    return min(found, key=lambda g: g.distance_xy(x, y))


@lru_cache(maxsize=1)
def all_teleports() -> dict[int, tuple[TeleportDest, ...]]:
    xml = datapack_xml_dir()
    if xml is None:
        return {}
    path = xml / "teleports.xml"
    if not path.is_file():
        return {}
    text = path.read_text(encoding="utf-8", errors="replace")
    block_re = re.compile(r'<telPosList npcId="(\d+)">(.*?)</telPosList>', re.S)
    loc_re = re.compile(
        r'<loc desc="([^"]*)" type="([^"]*)" priceId="(\d+)" priceCount="(\d+)" '
        r'x="(-?\d+)" y="(-?\d+)" z="(-?\d+)"'
    )
    out: dict[int, list[TeleportDest]] = {}
    for bm in block_re.finditer(text):
        npc_id = int(bm.group(1))
        dests: list[TeleportDest] = []
        for i, lm in enumerate(loc_re.finditer(bm.group(2))):
            dests.append(
                TeleportDest(
                    npc_id=npc_id,
                    index=i,
                    desc=lm.group(1),
                    typ=lm.group(2),
                    price_id=int(lm.group(3)),
                    price_count=int(lm.group(4)),
                    x=int(lm.group(5)),
                    y=int(lm.group(6)),
                    z=int(lm.group(7)),
                )
            )
        out[npc_id] = dests
    return {k: tuple(v) for k, v in out.items()}


def standard_teleports(npc_id: int) -> list[TeleportDest]:
    return [d for d in all_teleports().get(int(npc_id), ()) if d.typ == "STANDARD"]


def mithril_mines_landing() -> tuple[int, int, int] | None:
    for dest in standard_teleports(30540):  # Wirphy in the Dwarven Village.
        if dest.desc == "Mithril Mines":
            return dest.x, dest.y, dest.z
    return None


def best_teleport_to(
    npc_id: int, x: int, y: int, max_price: int | None = None, *,
    town_only: bool = False, budget: Mapping[int, int] | None = None,
) -> TeleportDest | None:
    dests = [dest for dest in standard_teleports(npc_id) if protected_area_at((dest.x, dest.y, dest.z)) is None]
    if max_price is not None:
        dests = [d for d in dests if d.price_id != ADENA_ID or d.price_count <= max_price]
    if town_only:
        dests = [d for d in dests if dest_is_town(d)]
    if budget is not None:
        dests = [d for d in dests if d.price_count <= budget.get(d.price_id, 0)]
    if not dests:
        return None
    return min(dests, key=lambda d: (d.distance_xy(x, y), d.price_count))


HOP_GK_RADIUS = 2500
HOP_PENALTY = 1500
HOP_WORTH = 12000


def gatekeeper_routes(
    start_x: int, start_y: int, x: int, y: int, budget: Mapping[int, int], *,
    town_only: bool = False, approach_limit: int = 40000, better_than_walk: bool = False,
) -> list[GatekeeperRoute]:
    routes: list[GatekeeperRoute] = []
    foot_distance = math.hypot(x - start_x, y - start_y)
    gatekeepers = usable_gatekeepers()

    def onward_via_hop(dest: TeleportDest) -> float:
        # второй прыжок: у точки прибытия есть свои врата (живой Q211: к Gorr у Флорана бот выбирал
        # Giran Harbor в 41 тыс. от цели, хотя Гиран → Дион → Флоран оставляет ~18 тыс.)
        remaining = dict(budget)
        remaining[dest.price_id] = remaining.get(dest.price_id, 0) - dest.price_count
        best = math.inf
        for gk2 in gatekeepers:
            if gk2.distance_xy(dest.x, dest.y) > HOP_GK_RADIUS:
                continue
            nxt = best_teleport_to(gk2.npc_id, x, y, town_only=town_only, budget=remaining)
            if nxt is not None:
                best = min(best, gk2.distance_xy(dest.x, dest.y) + nxt.distance_xy(x, y) + HOP_PENALTY)
        return best

    for gk in gatekeepers:
        approach = gk.distance_xy(start_x, start_y)
        if approach > approach_limit:
            continue
        dests = [d for d in standard_teleports(gk.npc_id) if protected_area_at((d.x, d.y, d.z)) is None
                 and (not town_only or dest_is_town(d)) and d.price_count <= budget.get(d.price_id, 0)]
        if not dests:
            continue
        direct = best_teleport_to(gk.npc_id, x, y, town_only=town_only, budget=budget)
        candidates = [(direct.distance_xy(x, y), direct)] if direct else []
        if direct is not None and direct.distance_xy(x, y) > HOP_WORTH:
            candidates += [(onward_via_hop(d), d) for d in dests]
        onward, dest = min(candidates, key=lambda item: (item[0], item[1].price_count))
        route = GatekeeperRoute(gk, dest, approach, onward)
        if better_than_walk and route.walking_cost >= foot_distance:
            continue
        routes.append(route)
    routes.sort(key=lambda route: (route.walking_cost, route.approach, route.dest.price_count, route.gatekeeper.npc_id))
    return routes


# --- доступность зоны (круг 4): бедный бот на острове не должен выбирать зону на материке ---
WALK_REACH = 25000
ONWARD_REACH = 40000  # после телепорта по материку дойти можно и дальше (5–6 мин)
ADENA_COST_WEIGHT = 0.5
# Острова Interlude, с которых пешком на материк не попасть (только врата или корабль).
ISLANDS: dict[str, tuple[int, int, int, int]] = {
    "talking_island": (-130000, 200000, -50000, 265000),
}


def landmass(x: int, y: int) -> str:
    for key, (x0, y0, x1, y1) in ISLANDS.items():
        if x0 <= x <= x1 and y0 <= y <= y1:
            return key
    return "mainland"


@dataclass(frozen=True)
class TravelPlan:
    reachable: bool
    cost: float
    adena: int = 0
    how: str = ""


# Живой круг 5: оракул шёл 36 тыс. по прямой к Undead Ruins 18+ мин (холмы, обходы, перестроения) —
# реально ~33 ед/с против 126 бега, т.е. в 3–4 раза дольше прямой. Дальний пеший путь считаем ×3,
# чтобы врата (если по карману) и ближние зоны выигрывали.
WALK_FAR_FACTOR = 3.0


def travel_plan(start_x: int, start_y: int, x: int, y: int, adena: int) -> TravelPlan:
    """Можно ли добраться до точки и во что обойдётся: пешком (тот же остров/материк) или вратами по карману."""
    foot = math.hypot(x - start_x, y - start_y)
    same_land = landmass(start_x, start_y) == landmass(x, y)
    if same_land and foot <= WALK_REACH:
        return TravelPlan(True, foot, 0, "walk")
    home = landmass(start_x, start_y)
    routes = [
        route for route in gatekeeper_routes(start_x, start_y, x, y, {ADENA_ID: max(0, int(adena))})
        if landmass(route.gatekeeper.x, route.gatekeeper.y) == home
        and landmass(route.dest.x, route.dest.y) == landmass(x, y) and route.onward <= ONWARD_REACH
    ]
    if routes:
        best = min(routes, key=lambda r: r.walking_cost + r.dest.price_count * ADENA_COST_WEIGHT)
        cost = best.walking_cost + best.dest.price_count * ADENA_COST_WEIGHT
        if not same_land or cost < foot * WALK_FAR_FACTOR:
            return TravelPlan(True, cost, best.dest.price_count, "gatekeeper")
    if same_land:
        return TravelPlan(True, foot * WALK_FAR_FACTOR, 0, "walk_far")
    return TravelPlan(False, math.inf, 0, "unreachable")
