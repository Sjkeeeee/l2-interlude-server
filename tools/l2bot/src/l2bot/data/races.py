"""Раса и пороги профессий по class_id Interlude."""

from __future__ import annotations

RACE_RU = {
    "human": "человек",
    "elf": "эльф",
    "dark_elf": "тёмный эльф",
    "orc": "орк",
    "dwarf": "гном",
}

# базовые / 1-я / 2-я профессия Interlude
_RACE_RANGES = (
    (0, 17, "human"),
    (18, 30, "elf"),
    (31, 43, "dark_elf"),
    (44, 53, "orc"),
    (54, 57, "dwarf"),
)

# целительские / саппорт-ветки: для эльфийского мистика по умолчанию Oracle, не Wizard
HEALER_OR_BUFFER = {
    10, 15, 16, 17, 29, 30, 43, 42, 49, 50, 51, 97, 98, 105, 106, 112,
    25,  # Elven Mystic — роль зависит от party.role, но как целительский старт
}


def race_of(class_id: int) -> str:
    cid = int(class_id or 0)
    for lo, hi, race in _RACE_RANGES:
        if lo <= cid <= hi:
            return race
    return "human"


def race_ru(class_id: int | str) -> str:
    key = class_id if isinstance(class_id, str) else race_of(int(class_id or 0))
    return RACE_RU.get(str(key), str(key))


def is_healer_role(class_id: int, role: str = "") -> bool:
    r = (role or "").strip().lower()
    if r in {"healer", "heal", "buffer", "buff", "support", "хил", "хилер", "саппорт"}:
        return True
    if r in {"nuker", "mage", "wizard", "fighter", "tank", "archer", "dagger"}:
        return False
    return int(class_id or 0) in HEALER_OR_BUFFER
