"""Read-only NPC lookup against Mobius data, never the legacy aCis datapack."""
from functools import lru_cache
from os import environ
from pathlib import Path
from xml.etree import ElementTree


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
