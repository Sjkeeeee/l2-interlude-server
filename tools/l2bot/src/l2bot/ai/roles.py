"""Боевые профили по текущему классу персонажа."""

from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache

from l2bot.config.loader import SkillSpec
from l2bot.data.combat_stats import DAMAGE_SKILL_TYPES, skill_combat_stats
from l2bot.data.quests import class_change_path
from l2bot.data.skilltree import skill_nodes_for_class
from l2bot.presets.loader import bundled_presets_by_class, preset_to_specs, preset_to_stances


@dataclass(frozen=True)
class CombatProfile:
    role: str = "melee_dd"
    distance: str = "melee"
    target_priority: str = "nearest"
    mana_policy: str = "balanced"
    attack: tuple[SkillSpec, ...] = ()
    stances: tuple[SkillSpec, ...] = ()
    spoil: bool = False
    summons: tuple[int, ...] = ()


_ROLE_POLICIES = {
    "tank": ("melee", "aggressor", "balanced"),
    "melee_dd": ("melee", "nearest", "balanced"),
    "archer": ("ranged", "nearest", "balanced"),
    "mage": ("ranged", "weak", "nuke"),
    "healer": ("ranged", "nearest", "reserve"),
    "buffer": ("flexible", "nearest", "reserve"),
    "summoner": ("flexible", "nearest", "reserve"),
    "support": ("melee", "nearest", "reserve"),
    "spoiler": ("melee", "nearest", "balanced"),
}

_ROLE_ALIASES = {"fighter": "melee_dd", "dagger": "melee_dd", "nuker": "mage", "heal": "healer", "buff": "buffer"}
_STARTING_MYSTICS = {10, 25, 38, 49}  # baseLvl=1 в data/xml/classes/*Mystic.xml
_FIRST_PROFESSION_ROLES = {
    "human_knight": "tank", "elven_knight": "tank", "palus_knight": "tank",
    "human_wizard": "mage", "elven_wizard": "mage", "dark_wizard": "mage",
}
_SPOILERS = {"scavenger", "bounty_hunter", "fortune_seeker"}


@lru_cache(maxsize=128)
def _tree_attacks(class_id: int) -> tuple[SkillSpec, ...]:
    skills: dict[int, SkillSpec] = {}
    for node in skill_nodes_for_class(class_id):
        if node.skill_id in skills:
            continue
        stats = skill_combat_stats(node.skill_id, node.level)
        if stats and stats.target == "ONE" and stats.skill_type in DAMAGE_SKILL_TYPES:
            skills[node.skill_id] = SkillSpec(node.skill_id, reuse_ms=0, min_char_level=node.min_level)
    return tuple(skills.values())


@lru_cache(maxsize=128)
def combat_profile(class_id: int, role_override: str = "") -> CombatProfile:
    raw = bundled_presets_by_class().get(class_id)
    summons = ()
    if raw:
        slug = raw.get("slug", "")
        role = "spoiler" if slug in _SPOILERS else raw.get("role", "")
        attack = tuple(preset_to_specs(raw)[2])
        stances = tuple(preset_to_stances(raw))
        entries = [entry for entry in (raw.get("utility") or ())
                   if isinstance(entry, dict) and entry.get("skill_type") == "SUMMON" and type(entry.get("id")) is int]
        summons = tuple(entry["id"] for entry in sorted(entries, key=lambda item: item.get("priority", 0), reverse=True))
    else:
        path = class_change_path(class_id)
        slug = path.target_slug if path else ""
        if slug in _SPOILERS:
            role = "spoiler"
        else:
            role = _FIRST_PROFESSION_ROLES.get(slug, "mage" if class_id in _STARTING_MYSTICS else "melee_dd")
        attack = _tree_attacks(class_id)
        stances = ()
    override = role_override.strip().casefold()
    override = _ROLE_ALIASES.get(override, override)
    role = override if override in _ROLE_POLICIES else role
    distance, priority, mana = _ROLE_POLICIES.get(role, _ROLE_POLICIES["melee_dd"])
    return CombatProfile(
        role or "melee_dd", distance, priority, mana, attack, stances,
        slug in _SPOILERS or role == "spoiler", summons,
    )
