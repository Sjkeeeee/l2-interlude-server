"""Выбор доступных атак и проверка условий ротации."""

from __future__ import annotations

from collections.abc import Collection, Iterable, Mapping
from dataclasses import dataclass

from l2bot.config.loader import SkillSpec
from l2bot.data.combat_stats import DAMAGE_SKILL_TYPES, SkillCombatStats, skill_combat_stats
from l2bot.world.state import Actor, WorldState


@dataclass(frozen=True)
class AttackChoice:
    spec: SkillSpec
    stats: SkillCombatStats
    ready: bool


def attack_choices(
    world: WorldState,
    target: Actor,
    skills: Iterable[int | SkillSpec],
    threats: Collection[Actor],
    ready_at: Mapping[int, float],
    now: float,
    *,
    single_target: bool = False,
    mp_floor: float = 0,
    allow_raids: bool = False,
    allow_undead_target: bool = False,
) -> list[AttackChoice]:
    me = world.me
    distance = me.distance_to(target)
    specs = sorted(
        (SkillSpec(skill, reuse_ms=0) if isinstance(skill, int) else skill for skill in skills),
        key=lambda spec: spec.priority,
        reverse=True,
    )
    available = []
    for spec in specs:
        if not spec.auto or me.level < spec.min_char_level or not world.has_skill(spec.id):
            continue
        known = world.skills[spec.id]
        stats = skill_combat_stats(spec.id, known.level)
        if (
            stats is None or stats.operate_type != "ACTIVE" or stats.chance_trigger
            or not _target_type_allowed(stats.target, single_target, allow_undead_target)
            or stats.skill_type not in DAMAGE_SKILL_TYPES
        ):
            continue
        if stats.cast_range <= 0 or me.mp <= 0 or me.mp - stats.mp < mp_floor:
            continue
        if stats.target == "AREA" and _area_has_bystanders(world, target, stats.radius, allow_raids):
            continue
        if stats.item_count and world.item_count(stats.item_id) < stats.item_count:
            continue
        if not _conditions_match(world, target, distance, threats, spec.conditions, stats.cast_range, now, allow_raids):
            continue
        available.append(AttackChoice(spec, stats, ready_at.get(spec.id, 0.0) <= now))
    return available


def _target_type_allowed(target: str, single_target: bool, allow_undead_target: bool) -> bool:
    return (
        target == "ONE" or (target == "AREA" and not single_target)
        or (target == "UNDEAD" and allow_undead_target)
    )


def _area_has_bystanders(world: WorldState, target: Actor, radius: int, allow_raids: bool) -> bool:
    if any(radius <= 0 or player.distance_to(target) <= radius for player in world.foreign_players()):
        return True
    return any(
        actor.object_id != target.object_id and actor.is_attackable and not actor.is_dead
        and (radius <= 0 or actor.distance_to(target) <= radius)
        and world.combat_mob(actor.object_id, allow_raids=allow_raids) is None
        for actor in world.npcs.values()
    )


def _conditions_match(
    world: WorldState, target: Actor, distance: float, threats: Collection[Actor],
    conditions: Mapping, cast_range: int, now: float, allow_raids: bool,
) -> bool:
    hp = 100 * target.hp / target.max_hp if target.max_hp else None
    for key, value in conditions.items():
        match key:
            case "target_hp_above":
                ok = hp is not None and hp > value
            case "target_hp_below":
                ok = hp is not None and hp < value
            case "self_mp_above":
                ok = world.mp_percent() > value
            case "min_range":
                ok = distance >= value
            case "max_range":
                ok = distance <= value
            case "target_without_effect":
                ok = world.buff_expired(target.object_id, value, margin=0, now=now)
            case "min_targets":
                ids = {target.object_id} | {
                    actor.object_id for actor in threats
                    if world.combat_mob(actor.object_id, allow_raids=allow_raids) is not None
                    and world.me.distance_to(actor) <= min(cast_range, conditions.get("max_range", cast_range))
                }
                ok = len(ids) >= value
            case _:
                return False
        if not ok:
            return False
    return True
