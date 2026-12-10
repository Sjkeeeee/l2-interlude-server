"""Деревья скиллов, книги и названия предметов из datapack aCis."""

from __future__ import annotations

import re
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir

# id класса → родитель (ordinal ClassId aCis / Interlude, включая dummy 53..87).
PARENT_CLASS: dict[int, int] = {
    1: 0, 2: 1, 3: 1, 4: 0, 5: 4, 6: 4, 7: 0, 8: 7, 9: 7, 11: 10, 12: 11, 13: 11,
    14: 11, 15: 10, 16: 15, 17: 15, 19: 18, 20: 19, 21: 19, 22: 18, 23: 22, 24: 22,
    26: 25, 27: 26, 28: 26, 29: 25, 30: 29, 32: 31, 33: 32, 34: 32, 35: 31, 36: 35,
    37: 35, 39: 38, 40: 39, 41: 39, 42: 38, 43: 42, 45: 44, 46: 45, 47: 44, 48: 47,
    50: 49, 51: 50, 52: 50, 54: 53, 55: 54, 56: 53, 57: 56, 88: 2, 89: 3, 90: 5, 91: 6,
    92: 9, 93: 8, 94: 12, 95: 13, 96: 14, 97: 16, 98: 17, 99: 20, 100: 21, 101: 23,
    102: 24, 103: 27, 104: 28, 105: 30, 106: 33, 107: 34, 108: 36, 109: 37, 110: 40,
    111: 41, 112: 43, 113: 46, 114: 48, 115: 51, 116: 52, 117: 55, 118: 57,
}

# Divine Inspiration: книги нужны и на уровни выше первого (SpellbookData aCis).

@dataclass(frozen=True)
class SkillNode:
    skill_id: int
    level: int
    sp_cost: int
    min_level: int
    class_id: int
    book_id: int = 0
    book_count: int = 0
    adena_cost: int = 0


@dataclass(frozen=True)
class BookShop:
    npc_id: int
    npc_name: str
    price: int


def class_chain(class_id: int) -> list[int]:
    out: list[int] = []
    seen: set[int] = set()
    cur: int | None = int(class_id)
    while cur is not None and cur not in seen:
        seen.add(cur)
        out.append(cur)
        cur = PARENT_CLASS.get(cur)
    out.reverse()
    return out


def _parse_class_blocks(xml: Path) -> dict[int, list[tuple[int, int, int, int]]]:
    """class_id -> [(skill_id, level, cost, minLvl), ...] только навыки этой секции."""
    out: dict[int, list[tuple[int, int, int, int]]] = {}
    folder = xml / "classes"
    if not folder.is_dir():
        return out
    class_re = re.compile(r"<class>(.*?)</class>", re.S)
    id_re = re.compile(r'<set id="(\d+)"')
    skill_re = re.compile(
        r'<skill id="(\d+)" lvl="(\d+)" cost="(\d+)" minLvl="(\d+)"'
    )
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for block in class_re.findall(text):
            mid = id_re.search(block)
            if not mid:
                continue
            cid = int(mid.group(1))
            rows = [
                (int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)))
                for m in skill_re.finditer(block)
            ]
            out.setdefault(cid, []).extend(rows)
    return out


def _parse_spellbooks(xml: Path) -> dict[int, int]:
    """skillId -> itemId. Книга нужна для 1-го уровня скилла (как SpellbookData)."""
    path = xml / "spellbooks.xml"
    if not path.is_file():
        return {}
    text = path.read_text(encoding="utf-8", errors="replace")
    books: dict[int, int] = {}
    for m in re.finditer(r'<spellbook\s+skillId="(\d+)"\s+itemId="(\d+)"', text):
        books[int(m.group(1))] = int(m.group(2))
    if not books:
        for m in re.finditer(r'skillId="(\d+)"\s+itemId="(\d+)"', text):
            books[int(m.group(1))] = int(m.group(2))
    return books


def _book_needed(skill_id: int, level: int, books: dict[int, int]) -> int:
    if skill_id not in books:
        return 0
    # Как SpellbookData aCis: книга нужна на 1-й уровень скилла.
    # Исключение — Divine Inspiration (skill 1405 в части сборок, уровни 1-4).
    # В Interlude aCis 1405 = Servitor Heal, поэтому исключение не применяем
    # без явного skill id Divine Inspiration (обычно отсутствует в IL).
    if level != 1:
        return 0
    return books[skill_id]


@lru_cache(maxsize=1)
def all_class_nodes() -> dict[int, tuple[SkillNode, ...]]:
    xml = datapack_xml_dir()
    if xml is None:
        return {}
    blocks = _parse_class_blocks(xml)
    books = _parse_spellbooks(xml)
    by_class: dict[int, list[SkillNode]] = {}
    for cid, rows in blocks.items():
        nodes = []
        for sid, lvl, cost, minl in rows:
            bid = _book_needed(sid, lvl, books)
            nodes.append(
                SkillNode(
                    skill_id=sid,
                    level=lvl,
                    sp_cost=cost,
                    min_level=minl,
                    class_id=cid,
                    book_id=bid,
                    book_count=1 if bid else 0,
                    adena_cost=0,
                )
            )
        by_class[cid] = nodes
    return {k: tuple(v) for k, v in by_class.items()}


def skill_nodes_for_class(class_id: int) -> list[SkillNode]:
    """Все узлы дерева для класса, включая родителей."""
    data = all_class_nodes()
    out: list[SkillNode] = []
    seen: set[tuple[int, int]] = set()
    for cid in class_chain(int(class_id)):
        for node in data.get(cid, ()):
            key = (node.skill_id, node.level)
            if key in seen:
                continue
            seen.add(key)
            out.append(node)
    out.sort(key=lambda n: (n.min_level, n.skill_id, n.level))
    return out


@lru_cache(maxsize=1)
def item_names() -> dict[int, str]:
    xml = datapack_xml_dir()
    if xml is None:
        return {}
    folder = xml / "items"
    if not folder.is_dir():
        return {}
    pat = re.compile(r'<item id="(\d+)"[^>]*\bname="([^"]*)"')
    out: dict[int, str] = {}
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in pat.finditer(text):
            out[int(m.group(1))] = m.group(2)
    return out


def item_name(item_id: int) -> str:
    return item_names().get(int(item_id), f"item {item_id}")


@lru_cache(maxsize=1)
def skill_names() -> dict[int, str]:
    xml = datapack_xml_dir()
    if xml is None:
        return {}
    folder = xml / "skills"
    if not folder.is_dir():
        return {}
    pat = re.compile(r'<skill id="(\d+)"[^>]*\bname="([^"]*)"')
    out: dict[int, str] = {}
    for path in folder.glob("*.xml"):
        text = path.read_text(encoding="utf-8", errors="replace")
        for m in pat.finditer(text):
            out[int(m.group(1))] = m.group(2)
    return out


def skill_name(skill_id: int) -> str:
    return skill_names().get(int(skill_id), f"skill {skill_id}")


def _npc_display_name(attrs: dict[str, str]) -> str:
    """Видимое имя NPC: name из xml, не alias; при наличии — title в скобках."""
    name = (attrs.get("name") or "").strip()
    alias = (attrs.get("alias") or "").strip()
    title = (attrs.get("title") or "").strip()
    if not name or (alias and name.lower() == alias.lower() and name.islower()):
        # сырой alias вроде gentler — попробуем title, иначе аккуратно капитализируем
        name = title or (alias.replace("_", " ").title() if alias else name)
    if title and title.lower() not in (name or "").lower():
        return f"{name} ({title})" if name else title
    return name or alias or ""


def _npc_names(xml: Path) -> dict[int, str]:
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
def book_shops() -> dict[int, tuple[BookShop, ...]]:
    """item_id -> магазины из buyLists.xml."""
    xml = datapack_xml_dir()
    if xml is None:
        return {}
    path = xml / "buyLists.xml"
    if not path.is_file():
        # некоторые сборки кладут в buyists / buylists
        for alt in ("buylists.xml", "buyists.xml"):
            cand = xml / alt
            if cand.is_file():
                path = cand
                break
        else:
            return {}
    text = path.read_text(encoding="utf-8", errors="replace")
    names = _npc_names(xml)
    shops: dict[int, list[BookShop]] = {}
    block_re = re.compile(r'<buyList id="(\d+)" npcId="(\d+)">(.*?)</buyList>', re.S)
    prod_re = re.compile(r'<product id="(\d+)" price="(\d+)"')
    for bm in block_re.finditer(text):
        npc_id = int(bm.group(2))
        npc_name = names.get(npc_id, f"NPC {npc_id}")
        for pm in prod_re.finditer(bm.group(3)):
            item_id = int(pm.group(1))
            price = int(pm.group(2))
            shops.setdefault(item_id, []).append(BookShop(npc_id, npc_name, price))
    return {k: tuple(v) for k, v in shops.items()}


def shops_for_item(item_id: int) -> tuple[BookShop, ...]:
    return book_shops().get(int(item_id), ())
