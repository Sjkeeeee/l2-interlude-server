"""Условия квеста, которые можно подтвердить из состояния персонажа."""

from __future__ import annotations

from collections.abc import Iterable

from l2bot.data.datapack import xml_entry, xml_sets
from l2bot.data.quests import QuestItem
from l2bot.data.races import race_of
from l2bot.world.state import WorldState


def _items(values):
    for item in values:
        if isinstance(item, dict):
            yield int(item["id"]), int(item.get("count", 1))
        else:
            yield int(item), 1


def holds_items(world: WorldState, items: Iterable[QuestItem]) -> bool:
    required = [item for item in items if not item.optional]
    return bool(required) and all(world.item_count(item.id) >= max(1, item.count) for item in required)


def quest_blocker(world: WorldState, conditions: dict, profession_level: int) -> str:
    """Возвращает причину, если ветка не подтверждается доступными данными."""
    me = world.me
    count = world.item_count
    for name, value in conditions.items():
        match name:
            case "class_id":
                ok = me.class_id == int(value)
            case "class_ids":
                ok = me.class_id in value
            case "min_level":
                ok = me.level >= int(value)
            case "max_level":
                ok = me.level <= int(value)
            case "min_adena":
                ok = world.adena >= int(value)
            case "race":
                ok = race_of(me.class_id) == value
            case "profession_level":
                ok = profession_level - 1 == int(value)
            case "must_have_item" | "required_item_id":
                ok = count(value) > 0
            case "must_not_have_item":
                ok = count(value) == 0
            case "must_have_items" | "required_items":
                ok = all(count(item_id) >= needed for item_id, needed in _items(value))
            case "required_any_items":
                ok = any(count(item_id) >= needed for item_id, needed in _items(value))
            case "must_not_have_items":
                ok = all(count(item_id) < needed for item_id, needed in _items(value))
            case "item_count_below":
                ok = count(value["id"]) < int(value["count"])
            case "total_item_count":
                total = sum(count(item_id) for item_id in value["ids"])
                ok = value.get("min", 0) <= total <= value.get("max", total)
            case "quest_variable" | "recipe_id":
                return f"сервер не сообщает условие {name}"
            case "equipped_item_id" | "equipped_any_of" | "equipped_right_hand_item_id" | "right_hand_item_id" | "right_hand_item_must_differ_from" | "weapon_types":
                continue  # Проверяется и при необходимости экипируется перед шагом.
            case _:
                return f"неизвестное условие {name}"
        if not ok:
            return f"не выполнено условие {name}"
    return ""


def allowed_weapon_ids(world: WorldState, conditions: dict) -> set[int]:
    for key in ("equipped_item_id", "equipped_right_hand_item_id", "right_hand_item_id"):
        if key in conditions:
            return {int(conditions[key])}
    if "equipped_any_of" in conditions:
        return set(conditions["equipped_any_of"])
    if "weapon_types" in conditions:
        result = set()
        for item in world.inventory.values():
            entry = xml_entry("items", item.item_id)
            if entry is not None and xml_sets(entry).get("weapon_type") in conditions["weapon_types"]:
                result.add(item.item_id)
        return result
    return set()


def equipment_matches(world: WorldState, conditions: dict) -> bool:
    equipped = {item.item_id for oid, item in world.inventory.items() if oid in (world.equipped_oids or ())}
    hand = world.right_hand_item_id
    if "right_hand_item_must_differ_from" in conditions and (
        hand is None or hand == conditions["right_hand_item_must_differ_from"]
    ):
        return False
    allowed = allowed_weapon_ids(world, conditions)
    if "equipped_right_hand_item_id" in conditions or "right_hand_item_id" in conditions:
        return hand in allowed
    if any(key in conditions for key in ("equipped_item_id", "equipped_any_of", "weapon_types")):
        return bool(equipped & allowed) or hand in allowed
    return True
