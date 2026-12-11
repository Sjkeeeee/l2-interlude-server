"""Loot selectors backed by the item XML and profession quests."""

from __future__ import annotations

from collections.abc import Collection
from functools import lru_cache

from l2bot.data.datapack import xml_entry, xml_sets
from l2bot.data.quests import quest_item_ids
from l2bot.data.shops import ADENA_ID


@lru_cache(maxsize=2048)
def _loot_labels(item_id: int) -> tuple[str, frozenset[str]]:
    entry = xml_entry("items", item_id)
    if entry is None:
        return "", frozenset()
    values = xml_sets(entry)
    name = entry.get("name", "").strip().casefold()
    types = {entry.get("type", ""), values.get("etcitem_type", ""), values.get("default_action", "")}
    handler = values.get("handler", "").casefold()
    if handler in {"soulshots", "spiritshots", "blessedspiritshots"}:
        types.add(handler.removesuffix("s"))
    if item_id == ADENA_ID:
        types.add("adena")
    return name, frozenset(label.casefold() for label in types if label)


def _matches(selectors: Collection[int | str], item_id: int, name: str, types: frozenset[str]) -> bool:
    for selector in selectors:
        if isinstance(selector, int):
            if selector == item_id:
                return True
            continue
        label = selector.strip().casefold()
        if label.startswith("type:"):
            if label[5:].strip() in types:
                return True
        elif label == name or label in types or label == str(item_id):
            return True
    return False


def loot_rank(
    item_id: int, allow: Collection[int | str], ignore: Collection[int | str], required: Collection[int | str],
) -> int | None:
    name, types = _loot_labels(item_id)
    if "quest" in types or item_id in quest_item_ids(include_exchanges=False) or _matches(required, item_id, name, types):
        return 0
    if _matches(ignore, item_id, name, types):
        return None
    # травы исчезают с земли за секунды и сразу дают эффект — подбираем первыми;
    # адена берётся всегда, даже если loot_allow её не перечисляет (только loot_ignore её исключает)
    if "herb" in types:
        return -1
    if item_id == ADENA_ID:
        return 1
    return 1 if not allow or _matches(allow, item_id, name, types) else None
