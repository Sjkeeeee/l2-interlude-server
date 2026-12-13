"""Read-only NPC and town teleport data from Mobius."""
from collections.abc import Mapping
from dataclasses import replace
from functools import lru_cache
from math import hypot
from os import environ
from pathlib import Path
from xml.etree import ElementTree

from l2bot.data.protected_areas import protected_area_at
from l2bot.data.travel import GatekeeperRoute, GatekeeperSpawn, TeleportDest, dest_is_town


def data_root() -> Path:
    configured = environ.get("L2_MOBIUS_DATAPACK")
    if configured:
        return Path(configured).resolve()
    for parent in Path(__file__).resolve().parents:
        root = parent / "L2J_Mobius_CT_0_Interlude" / "dist" / "game" / "data"
        if (root / "stats" / "npcs").is_dir():
            return root
    raise FileNotFoundError("Укажите L2_MOBIUS_DATAPACK: каталог dist/game/data Mobius")


@lru_cache(maxsize=64)
def _levels(path: Path) -> dict[int, int]:
    return {
        int(npc.attrib["id"]): int(npc.get("level", "0"))
        for npc in ElementTree.parse(path).getroot().findall("npc")
    }


def npc_level(npc_id: int) -> int:
    start = (npc_id // 100) * 100
    path = data_root() / "stats" / "npcs" / f"{start:05d}-{start + 99:05d}.xml"
    if not path.is_file():
        return 0
    return _levels(path).get(npc_id, 0)


@lru_cache(maxsize=4)
def _normal_teleports(root: Path) -> dict[int, list[TeleportDest]]:
    routes: dict[int, list[TeleportDest]] = {}
    for path in sorted((root / "teleporters" / "town").glob("*.xml")):
        for npc in ElementTree.parse(path).getroot().findall("npc"):
            normal = npc.find("teleport[@type='NORMAL']")
            if normal is None or normal.get("name", "NORMAL") != "NORMAL":
                continue
            ids = [int(npc.attrib["id"]), *(int(n.attrib["id"]) for n in npc.findall("npcs/npc"))]
            for npc_id in ids:
                routes[npc_id] = [
                    TeleportDest(npc_id, index, loc.attrib["name"], "MOBIUS_NORMAL",
                                 int(loc.get("feeId", "57")), int(loc.get("feeCount", "0")),
                                 int(loc.attrib["x"]), int(loc.attrib["y"]), int(loc.attrib["z"]))
                    for index, loc in enumerate(normal.findall("location"))
                ]
    return routes


@lru_cache(maxsize=4)
def _town_gatekeepers(root: Path) -> tuple[GatekeeperSpawn, ...]:
    destinations = _normal_teleports(root)
    gatekeepers = []
    for path in sorted((root / "spawns").rglob("*NPCs.xml")):
        for npc in ElementTree.parse(path).getroot().iter("npc"):
            npc_id = int(npc.get("id", "0"))
            if npc_id in destinations and all(axis in npc.attrib for axis in ("x", "y", "z")):
                x, y, z = (int(npc.attrib[axis]) for axis in ("x", "y", "z"))
                gatekeepers.append(GatekeeperSpawn(npc_id, str(npc_id), x, y, z))
    return tuple(gatekeepers)


def _config_dir(root: Path) -> Path:
    return Path(environ.get("L2_MOBIUS_DATAPACK", str(root))).parent / "config"


@lru_cache(maxsize=8)
def _config_int(config: Path, setting: str, default: int) -> int:
    if config.is_file():
        for line in config.read_text(encoding="utf-8-sig").splitlines():
            key, _, value = line.partition("=")
            if key.strip() == setting:
                return int(value.strip())
    return default


def server_bypass_interval() -> float:
    """Minimum interval between NPC commands in seconds."""
    config = _config_dir(data_root()) / "FloodProtector.ini"
    return max(0, _config_int(config, "FloodProtectorServerBypassInterval", 5)) / 10


def gatekeeper_routes(start_x: int, start_y: int, x: int, y: int, budget: Mapping[int, int], *,
                      level: int, on_base_class: bool, town_only: bool = False, approach_limit: int = 40000,
                      better_than_walk: bool = False) -> list[GatekeeperRoute]:
    """Plan direct normal town teleports on Mobius without using aCis indices."""
    root = data_root()
    config = _config_dir(root) / "Player.ini"
    free = on_base_class and level <= _config_int(config, "MaxFreeTeleportLevel", 40)
    foot_distance = hypot(x - start_x, y - start_y)
    routes = []
    destinations = _normal_teleports(root)
    for gatekeeper in _town_gatekeepers(root):
        approach = gatekeeper.distance_xy(start_x, start_y)
        if approach > approach_limit:
            continue
        for dest in destinations[gatekeeper.npc_id]:
            if free:
                dest = replace(dest, price_count=0)
            if dest.price_count > budget.get(dest.price_id, 0):
                continue
            if (town_only and not dest_is_town(dest)) or protected_area_at((dest.x, dest.y, dest.z)) is not None:
                continue
            route = GatekeeperRoute(gatekeeper, dest, approach, dest.distance_xy(x, y))
            if not better_than_walk or route.walking_cost < foot_distance:
                routes.append(route)
    routes.sort(key=lambda route: (route.walking_cost, route.dest.price_count, route.gatekeeper.npc_id))
    return routes
