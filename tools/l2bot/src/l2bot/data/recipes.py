"""Load personal crafting recipes from the local aCis datapack."""

from __future__ import annotations

import xml.etree.ElementTree as ET
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from l2bot.data.datapack import datapack_xml_dir


@dataclass(frozen=True)
class Recipe:
    id: int
    scroll_id: int
    product_id: int
    product_count: int
    ingredients: tuple[tuple[int, int], ...]
    mp: int
    dwarven: bool


def _ingredient(token: str) -> tuple[int, int]:
    item_id, count = map(int, token.split("-"))
    if item_id <= 0 or count <= 0:
        raise ValueError("Invalid item quantity in recipe")
    return item_id, count


@lru_cache(maxsize=4)
def _load(path: Path) -> dict[int, Recipe]:
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError):
        return {}
    recipes = {}
    for node in root.iter("recipe"):
        try:
            recipe_id, scroll_id = int(node.attrib["id"]), int(node.attrib["itemId"])
            product_id, product_count = _ingredient(node.attrib["product"])
            materials = Counter()
            for token in node.attrib["material"].split(";"):
                item_id, count = _ingredient(token)
                materials[item_id] += count
            mp = int(node.attrib["mpConsume"])
            book = node.attrib["isDwarven"].casefold()
            if recipe_id <= 0 or scroll_id <= 0 or mp < 0 or book not in {"true", "false"}:
                continue
        except (KeyError, ValueError):
            continue
        recipes[recipe_id] = Recipe(recipe_id, scroll_id, product_id, product_count, tuple(materials.items()), mp, book == "true")
    return recipes


def load_recipes() -> dict[int, Recipe]:
    xml = datapack_xml_dir()
    return _load(xml / "recipes.xml") if xml is not None else {}
