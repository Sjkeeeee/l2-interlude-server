"""Боевые параметры из локального XML-датапака."""

from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache

from l2bot.data.datapack import mobius_skill_entry, xml_entry, xml_sets

DAMAGE_SKILL_TYPES = frozenset({
    "MDAM", "PDAM", "DRAIN", "BLOW", "DOT", "POISON", "BLEED", "CHARGEDAM", "DEATHLINK",
})
SPOIL_SKILL_ID = 254
SWEEP_SKILL_ID = 42


@dataclass(frozen=True)
class NpcCombatInfo:
    targetable: bool = True
    clans: frozenset[str] = frozenset()
    clan_range: int = 0
    aggro_range: int = 0
    raid: bool = False
    quest_only: bool = False


@lru_cache(maxsize=2048)
def npc_combat_info(npc_id: int) -> NpcCombatInfo:
    entry = xml_entry("npcs", npc_id)
    if entry is None:
        return NpcCombatInfo()
    values = xml_sets(entry)
    npc_type = values.get("type", "").casefold()
    title = entry.get("title", "").casefold()
    clan_range = values.get("clanRange", "0")
    clans = frozenset(filter(None, values.get("clan", "").casefold().split(";")))
    aggro_range = values.get("aggroRange", "0")
    return NpcCombatInfo(
        targetable=npc_type not in {"pet", "servitor", "summon"},
        clans=clans,
        clan_range=int(clan_range) if clan_range.isdigit() else 0,
        aggro_range=int(aggro_range) if npc_type in {"monster", "raidboss", "grandboss"} and aggro_range.isdigit() else 0,
        raid=npc_type in {"raidboss", "grandboss", "raidminion"} or title in {"raid boss", "raid fighter"},
        quest_only=title == "quest monster",
    )


@dataclass(frozen=True)
class SkillCombatStats:
    mp: int
    cast_range: int
    hit_seconds: float
    reuse_seconds: float
    target: str
    skill_type: str
    magic: bool
    item_id: int
    item_count: int
    operate_type: str = "ACTIVE"
    chance_trigger: str = ""
    radius: int = 0
    is_debuff: bool = False
    abnormal_level: int = 0
    negate_types: frozenset[str] = frozenset()
    negate_level: int = 0
    weapons_allowed: frozenset[str] = frozenset()

    def allows_weapon(self, weapon_type: str) -> bool:
        """weaponsAllowed из XML навыка: Power Shot только с луком, Mortal Blow только с кинжалом."""
        return not self.weapons_allowed or weapon_type.upper() in self.weapons_allowed


_MOBIUS_EFFECT_TYPES = (
    ("MagicalDamage", "MDAM"), ("PhysicalDamage", "PDAM"), ("HpDrain", "DRAIN"), ("FatalBlow", "BLOW"),
    ("DamOverTime", "DOT"), ("Heal", "HEAL"), ("HealPercent", "HEAL"), ("Resurrection", "RESURRECT"),
    ("Root", "ROOT"), ("Summon", "SUMMON"),
)
_MOBIUS_OPERATE = {"A1": "ACTIVE", "A2": "ACTIVE", "A3": "ACTIVE", "A4": "ACTIVE", "T": "TOGGLE", "P": "PASSIVE"}


def _mobius_skill_stats(entry, level: int) -> SkillCombatStats | None:
    """Skill stats from a Mobius CT_0_Interlude skill (child elements, not <set> rows)."""
    tables = {node.attrib["name"]: (node.text or "").split() for node in entry.findall("table")}

    def text(name: str, default: str = "") -> str:
        node = entry.find(name)
        raw = (node.text or "").strip() if node is not None else default
        if raw.startswith("#"):
            raw = tables[raw][level - 1]
        return raw or default

    def number(name: str) -> int:
        raw = text(name, "0")
        return int(float(raw))

    effects = {node.get("name", "") for node in entry.findall("./effects/effect")}
    skill_type = ""
    for effect, kind in _MOBIUS_EFFECT_TYPES:
        if effect in effects:
            skill_type = kind
            break
    operate = text("operateType", "A1")
    try:
        return SkillCombatStats(
            mp=number("mpInitialConsume") + number("mpConsume"),
            cast_range=number("castRange"),
            hit_seconds=number("hitTime") / 1000,
            reuse_seconds=number("reuseDelay") / 1000,
            target=text("targetType", "NONE"),
            skill_type=skill_type,
            magic=text("isMagic", "0") not in {"", "0"},
            item_id=number("itemConsumeId"),
            item_count=number("itemConsumeCount"),
            operate_type=_MOBIUS_OPERATE.get(operate, "ACTIVE" if operate.startswith("C") else operate),
            chance_trigger="",
            radius=number("affectRange"),
            is_debuff=text("isDebuff", "false").lower() == "true",
            abnormal_level=0,
            negate_types=frozenset(),
            negate_level=0,
            weapons_allowed=frozenset(
                part.strip().upper() for part in text("weaponsAllowed").split(",") if part.strip()
            ),
        )
    except (KeyError, ValueError, IndexError):
        return None


@lru_cache(maxsize=1024)
def skill_combat_stats(skill_id: int, level: int) -> SkillCombatStats | None:
    entry = xml_entry("skills", skill_id)
    if entry is None:
        mobius = mobius_skill_entry(skill_id)
        if mobius is not None and 1 <= level <= int(mobius.get("levels", "0")):
            return _mobius_skill_stats(mobius, level)
        return None
    if not 1 <= level <= int(entry.get("levels", "0")):
        return None
    values = xml_sets(entry)
    tables = {node.attrib["name"]: (node.text or "").split() for node in entry.findall("table")}

    def number(name: str, default: str = "0") -> int:
        raw = values.get(name, default)
        if raw.startswith("#"):
            raw = tables[raw][level - 1]
        return int(raw)

    try:
        return SkillCombatStats(
            mp=number("mpInitialConsume") + number("mpConsume"),
            cast_range=number("castRange"),
            hit_seconds=number("hitTime") / 1000,
            reuse_seconds=number("reuseDelay") / 1000,
            target=values.get("target", ""),
            skill_type=values.get("skillType", ""),
            magic=values.get("isMagic", "") == "true",
            item_id=number("itemConsumeId"),
            item_count=number("itemConsumeCount"),
            operate_type=values.get("operateType", "ACTIVE"),
            chance_trigger=values.get("chanceType", ""),
            radius=number("skillRadius"),
            is_debuff=values.get("isDebuff", "").lower() == "true",
            abnormal_level=number("abnormalLvl"),
            negate_types=frozenset(values.get("negateStats", "").upper().split()),
            negate_level=number("negateLvl"),
            weapons_allowed=frozenset(
                part.strip().upper() for part in values.get("weaponsAllowed", "").split(",") if part.strip()
            ),
        )
    except (KeyError, ValueError, IndexError):
        return None


@lru_cache(maxsize=512)
def skill_stack_orders(skill_id: int, level: int) -> dict[str, float]:
    entry = xml_entry("skills", skill_id)
    if entry is None or not 1 <= level <= int(entry.get("levels", "0")):
        return {}
    tables = {node.attrib["name"]: (node.text or "").split() for node in entry.findall("table")}
    stacks: dict[str, float] = {}
    for effect in entry.findall("./for/effect"):
        groups = effect.get("stackType", "").strip()
        rank = effect.get("stackOrder", "")
        if not groups or groups.casefold() == "none":
            continue
        try:
            order = float(tables[rank][level - 1] if rank.startswith("#") else rank)
        except (KeyError, ValueError, IndexError):
            continue
        for group in groups.split(";"):
            stacks[group] = max(stacks.get(group, order), order)
    return stacks


@lru_cache(maxsize=64)
def item_reuse_seconds(item_id: int) -> float | None:
    entry = xml_entry("items", item_id)
    if entry is None:
        return None
    values = xml_sets(entry)
    try:
        if "reuse_delay" in values:
            return int(values["reuse_delay"]) / 1000
        skill, level = values["item_skill"].split("-")
        stats = skill_combat_stats(int(skill), int(level))
        return stats.reuse_seconds if stats and stats.reuse_seconds > 0 else None
    except (KeyError, ValueError):
        return None


@lru_cache(maxsize=1024)
def npc_attack_reach(npc_id: int) -> float:
    entry = xml_entry("npcs", npc_id)
    if entry is None:
        return 0
    values = xml_sets(entry)
    try:
        return float(values["baseAttackRange"]) + float(values.get("radius", "0"))
    except (KeyError, ValueError):
        return 0


@lru_cache(maxsize=2048)
def npc_run_speed(npc_id: int) -> float:
    entry = xml_entry("npcs", npc_id)
    if entry is None:
        return 0.0
    try:
        return float(xml_sets(entry).get("runSpd", "0"))
    except ValueError:
        return 0.0


@lru_cache(maxsize=2048)
def npc_collision_radius(npc_id: int) -> float:
    entry = xml_entry("npcs", npc_id)
    if entry is None:
        return 0.0
    try:
        return float(xml_sets(entry).get("radius", "0"))
    except ValueError:
        return 0.0


# Сервер сравнивает дистанцию каста с castRange + радиусы столкновения кастера и цели.
PLAYER_COLLISION_RADIUS = 9.0


@lru_cache(maxsize=256)
def weapon_type(item_id: int) -> str:
    """Тип оружия из XML предмета (SWORD, BOW, DAGGER...); без оружия — NONE."""
    entry = xml_entry("items", item_id) if item_id else None
    if entry is None or entry.get("type") != "Weapon":
        return "NONE"
    return (xml_sets(entry).get("weapon_type") or "NONE").upper()


@lru_cache(maxsize=256)
def weapon_attack_range(item_id: int) -> int:
    entry = xml_entry("items", item_id)
    if entry is None or entry.get("type") != "Weapon":
        return 0
    try:
        return max(0, int(xml_sets(entry).get("attack_range", 0)))
    except ValueError:
        return 0
