"""Магазины datapack: расходники, простое снаряжение, поиск буйлиста."""

from __future__ import annotations

import re
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir, xml_entry, xml_sets
from l2bot.data.quests import quest_item_ids
from l2bot.data.skilltree import _npc_display_name, _parse_spellbooks
from l2bot.data.trainers import _parse_spawns

ADENA_ID = 57
SOE_ID = 736
MP_POTION = 728
BLESSED_SOE = 1538
SS_D = 1463
SPS_D = 2510
_PROTECTED_CATEGORIES = {"QUEST", "POTION", "SCROLL", "SPELLBOOK", "BOOK"}
HP_LESSER = 1060
HP_HEAL = 1061
SS_NG = 1835
SPS_NG = 2509
ARROW_WOOD = 17
ARROW_BONE = 1341
ARROW_STEEL = 1342  # Codex не включил стрелы — id из item xml aCis

# классы, которым нужны spiritshot / лук (Interlude class_id)
MAGIC_CLASSES = frozenset({
    10, 11, 12, 13, 14, 15, 16, 17,
    25, 26, 27, 28, 29, 30,
    38, 39, 40, 41, 42, 43,
    49, 50, 51, 52, 53, 54,
    94, 95, 96, 97, 98, 103, 104, 105, 110, 111, 112,
})
BOW_CLASSES = frozenset({9, 24, 37, 92, 93, 101, 102, 108, 109})


@dataclass(frozen=True)
class ShopMerchant:
    npc_id: int
    x: int = 0
    y: int = 0
    z: int = 0

    def distance_xy(self, x: int, y: int) -> float:
        return ((self.x - x) ** 2 + (self.y - y) ** 2) ** 0.5


@dataclass(frozen=True)
class ShopProduct:
    list_id: int
    npc_id: int
    npc_name: str
    item_id: int
    price: int
    x: int = 0
    y: int = 0
    z: int = 0

    def distance_xy(self, x: int, y: int) -> float:
        return self.merchant.distance_xy(x, y)

    @property
    def merchant(self) -> ShopMerchant:
        return ShopMerchant(self.npc_id, self.x, self.y, self.z)


@dataclass(frozen=True)
class GearTier:
    min_level: int
    item_id: int
    name: str
    slot: str = "weapon"  # weapon | armor


@dataclass(frozen=True)
class ItemData:
    weight: int | None
    stackable: bool
    category: str
    grade: str
    sellable: bool
    consumable: bool


@lru_cache(maxsize=1024)
def item_data(item_id: int) -> ItemData | None:
    entry = xml_entry("items", item_id)
    if entry is None:
        return None
    values = xml_sets(entry)
    category = values.get("etcitem_type", entry.get("type", "")).upper()
    try:
        weight = int(values.get("weight", "0"))  # aCis Item defaults to zero.
        sellable = int(values.get("price", "0")) > 0
    except ValueError:
        return None
    return ItemData(
        weight=weight if weight >= 0 else None,
        stackable=values.get("is_stackable") == "true",
        category=category,
        grade=values.get("crystal_type", "").upper(),
        sellable=sellable and values.get("is_sellable") != "false" and values.get("is_tradable") != "false",
        consumable=(
            category in _PROTECTED_CATEGORIES
            or values.get("handler", "").casefold() in {"soulshots", "spiritshots", "blessedspiritshots", "itemskills"}
        ),
    )


@lru_cache(maxsize=1)
def protected_item_ids() -> frozenset[int]:
    ids = {ADENA_ID, SOE_ID, BLESSED_SOE, MP_POTION, SS_NG, SPS_NG, SS_D, SPS_D,
           ARROW_WOOD, ARROW_BONE, ARROW_STEEL}
    ids.update(tier.item_id for tiers in GEAR_TABLE.values() for tier in tiers)
    xml = datapack_xml_dir()
    if xml:
        ids.update(_parse_spellbooks(xml).values())
    ids.update(quest_item_ids())
    return frozenset(ids)


def uses_spirit(class_id: int, role: str = "") -> bool:
    role = (role or "").strip().lower()
    if role in {"healer", "buffer", "mystic", "mystic_dd", "summoner"}:
        return True
    if role in {"melee_dd", "tank", "archer", "support"}:
        return False
    return int(class_id or 0) in MAGIC_CLASSES


def uses_bow(class_id: int, role: str = "") -> bool:
    role = (role or "").strip().lower()
    if role == "archer":
        return True
    return int(class_id or 0) in BOW_CLASSES


def gear_role(class_id: int, role: str = "") -> str:
    if uses_bow(class_id, role):
        return "bow"
    if uses_spirit(class_id, role):
        return "mystic"
    return "melee"


# Несколько предметов no-grade / ранний D, которые точно есть в aCis buyLists деревень.
GEAR_TABLE: dict[str, tuple[GearTier, ...]] = {
    "melee": (
        GearTier(1, 1, "Short Sword"),
        GearTier(10, 3, "Broadsword"),
        GearTier(20, 2, "Long Sword"),
    ),
    "mystic": (
        GearTier(1, 7, "Apprentice's Rod"),
        GearTier(10, 8, "Willow Staff"),
        GearTier(20, 176, "Journeyman's Staff"),
    ),
    "bow": (
        GearTier(1, 13, "Short Bow"),
        GearTier(10, 14, "Bow"),
    ),
}


def hp_potion_for_level(level: int) -> tuple[int, str]:
    if int(level or 1) >= 20:
        return HP_HEAL, "Healing Potion"
    return HP_LESSER, "Lesser Healing Potion"


def arrows_for_level(level: int) -> tuple[int, str]:
    if int(level or 1) >= 40:
        return ARROW_STEEL, "Fine Steel Arrow"
    if int(level or 1) >= 20:
        return ARROW_BONE, "Bone Arrow"
    return ARROW_WOOD, "Wooden Arrow"


def shots_for(class_id: int, role: str = "") -> tuple[int, str]:
    if uses_spirit(class_id, role):
        return SPS_NG, "Spiritshot: No Grade"
    return SS_NG, "Soulshot: No Grade"


def _npc_map(xml: Path) -> dict[int, str]:
    folder = xml / "npcs"
    if not folder.is_dir():
        return {}
    tag_re = re.compile(r"<npc\s+([^>]+)/?>")
    attr_re = re.compile(r'(\w+)="([^"]*)"')
    out: dict[int, str] = {}
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in tag_re.finditer(text):
            attrs = dict(attr_re.findall(m.group(1)))
            if "id" not in attrs:
                continue
            label = _npc_display_name(attrs)
            if label:
                out[int(attrs["id"])] = label
    return out


@lru_cache(maxsize=1)
def all_products() -> tuple[ShopProduct, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    path = xml / "buyLists.xml"
    if not path.is_file():
        return ()
    text = path.read_text(encoding="utf-8", errors="replace")
    names = _npc_map(xml)
    block_re = re.compile(r'<buyList id="(\d+)" npcId="(\d+)">(.*?)</buyList>', re.S)
    prod_re = re.compile(r'<product id="(\d+)" price="(\d+)"')
    # спавны торговцев
    npc_ids: set[int] = set()
    raw: list[tuple[int, int, int, int]] = []
    for bm in block_re.finditer(text):
        npc_ids.add(int(bm.group(2)))
        for pm in prod_re.finditer(bm.group(3)):
            raw.append((int(bm.group(1)), int(bm.group(2)), int(pm.group(1)), int(pm.group(2))))
    spawns: dict[int, tuple[int, int, int]] = {}
    for nid, x, y, z in _parse_spawns(xml, npc_ids):
        # первый спавн NPC (деревенский)
        spawns.setdefault(nid, (x, y, z))
    out: list[ShopProduct] = []
    for list_id, npc_id, item_id, price in raw:
        x, y, z = spawns.get(npc_id, (0, 0, 0))
        out.append(ShopProduct(list_id, npc_id, names.get(npc_id, f"NPC {npc_id}"), item_id, price, x, y, z))
    return tuple(out)


def products_for_item(item_id: int) -> list[ShopProduct]:
    return [p for p in all_products() if p.item_id == int(item_id)]


def nearest_product(item_id: int, x: int, y: int) -> ShopProduct | None:
    found = (product for product in products_for_item(item_id) if (product.x or product.y) and product.price > 0)
    return min(found, key=lambda product: product.distance_xy(x, y), default=None)


@lru_cache(maxsize=512)
def is_sale_merchant(npc_id: int) -> bool:
    entry = xml_entry("npcs", npc_id)
    return entry is not None and xml_sets(entry).get("type") in {"Merchant", "Fisherman"}


@lru_cache(maxsize=1)
def sale_merchants() -> tuple[ShopMerchant, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    npc_ids = {product.npc_id for product in all_products() if is_sale_merchant(product.npc_id)}
    return tuple(ShopMerchant(nid, x, y, z) for nid, x, y, z in _parse_spawns(xml, npc_ids) if x or y)


def nearest_sale_merchant(x: int, y: int) -> ShopMerchant | None:
    return min(sale_merchants(), key=lambda merchant: merchant.distance_xy(x, y), default=None)


def item_price(item_id: int, x: int = 0, y: int = 0) -> int | None:
    p = nearest_product(item_id, x, y)
    return None if p is None else int(p.price)


ITEM_NAMES = {
    17: "Wooden Arrow",
    1341: "Bone Arrow",
    1342: "Fine Steel Arrow",
    736: "Scroll of Escape",
    1060: "Lesser Healing Potion",
    1061: "Healing Potion",
    1835: "Soulshot: No Grade",
    2509: "Spiritshot: No Grade",
    1: "Short Sword",
    2: "Long Sword",
    3: "Broadsword",
    7: "Apprentice's Rod",
    8: "Willow Staff",
    13: "Short Bow",
    14: "Bow",
    176: "Journeyman's Staff",
}


def item_name(item_id: int) -> str:
    if item_id in ITEM_NAMES:
        return ITEM_NAMES[item_id]
    entry = xml_entry("items", item_id)
    return entry.get("name", f"item {item_id}") if entry is not None else f"item {item_id}"


@lru_cache(maxsize=1)
def all_spawn_xyz() -> tuple[tuple[int, int, int], ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    folder = xml / "spawnlist"
    if not folder.is_dir():
        return ()
    pat = re.compile(r'pos="(-?\d+);(-?\d+);(-?\d+);')
    out: list[tuple[int, int, int]] = []
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in pat.finditer(text):
            out.append((int(m.group(1)), int(m.group(2)), int(m.group(3))))
    return tuple(out)


def walk_waypoints(sx: int, sy: int, sz: int, tx: int, ty: int, tz: int) -> list[tuple[int, int, int]]:
    """Спуск с платформы через точки на текущей высоте, потом уровень цели, потом дверь магазина."""
    import math
    spawns = all_spawn_xyz()
    if not spawns:
        return []
    def dxy(a, b) -> float:
        return math.hypot(a[0] - b[0], a[1] - b[1])
    pts: list[tuple[int, int, int]] = []
    if abs(sz - tz) > 120:
        start_lvl = [p for p in spawns if abs(p[2] - sz) <= 80 and dxy(p, (sx, sy)) <= 2800]
        toward = [p for p in start_lvl if 200 < dxy(p, (tx, ty)) < dxy((sx, sy), (tx, ty)) - 100]
        if toward:
            pts.append(min(toward, key=lambda p: dxy(p, (tx, ty))))
        ref = pts[-1] if pts else (sx, sy, sz)
        dest_lvl = [p for p in spawns if abs(p[2] - tz) <= 90]
        down = [
            p for p in dest_lvl
            if 200 <= dxy(p, ref) <= 2200 and dxy(p, (tx, ty)) < dxy(ref, (tx, ty))
        ]
        if down:
            mid = min(down, key=lambda p: dxy(p, ref) + 0.4 * dxy(p, (tx, ty)))
            if not pts or dxy(mid, pts[-1]) > 120:
                pts.append(mid)
    same_z = [p for p in spawns if abs(p[2] - tz) <= 90]
    ref = pts[-1] if pts else (sx, sy, sz)
    front = [p for p in same_z if 160 <= dxy(p, (tx, ty)) <= 420]
    if front:
        door = min(front, key=lambda p: dxy(p, ref))
        if not pts or dxy(door, pts[-1]) > 80:
            pts.append(door)
    return pts
