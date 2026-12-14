"""Валидация условий и метаданных атаки в YAML."""

from __future__ import annotations

from math import isfinite

_PERCENT = {"target_hp_above", "target_hp_below", "self_mp_above"}
_RANGES = {"min_range", "max_range"}
_POSITIVE_INTS = {"min_targets", "target_without_effect"}


def rotation_conditions(raw: object, context: str) -> dict[str, int | float]:
    if raw is None:
        return {}
    if not isinstance(raw, dict):
        raise ValueError(f"{context}.conditions должен быть словарём")
    conditions = {}
    for key, value in raw.items():
        location = f"{context}.conditions.{key}"
        if key in _POSITIVE_INTS:
            if type(value) is not int or value <= 0:
                raise ValueError(f"{location} должен быть целым числом больше нуля")
        elif key in _PERCENT or key in _RANGES:
            if type(value) not in {int, float} or value < 0 or (type(value) is float and not isfinite(value)):
                raise ValueError(f"{location} должен быть конечным неотрицательным числом")
            if key in _PERCENT and value > 100:
                raise ValueError(f"{location} должен быть от 0 до 100")
        else:
            raise ValueError(f"{location} неизвестное условие")
        conditions[key] = value
    if conditions.get("min_range", 0) > conditions.get("max_range", float("inf")):
        raise ValueError(f"{context}.conditions min_range превышает max_range")
    if conditions.get("target_hp_above", -1) >= conditions.get("target_hp_below", 101):
        raise ValueError(f"{context}.conditions target_hp_above должен быть ниже target_hp_below")
    return conditions
