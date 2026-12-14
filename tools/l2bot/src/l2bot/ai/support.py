"""Приоритеты поддержки и получатели лечения."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass

from l2bot.config.loader import HealSpec, PartyConfig
from l2bot.data.combat_stats import SkillCombatStats, skill_combat_stats, skill_stack_orders
from l2bot.world.state import Actor, PartyMember, WorldState


@dataclass(frozen=True)
class HealAction:
    spec: HealSpec
    target_id: int
    recipients: dict[int, float]
    cast_range: int
    priority: tuple[int, int, int, float]


def usable_support_skill(world: WorldState, spec) -> SkillCombatStats | None:
    if not world.has_skill(spec.id) or (spec.min_char_level and world.me.level < spec.min_char_level):
        return None
    stats = skill_combat_stats(spec.id, world.skills[spec.id].level)
    if stats is None or stats.operate_type != "ACTIVE" or world.me.mp < stats.mp:
        return None
    if stats.item_count and world.item_count(stats.item_id) < stats.item_count:
        return None
    return stats


def healing_queue(
    world: WorldState, config: PartyConfig, leader: PartyMember | None,
    ready: Callable[[int, int], bool], *, force: bool = False, only_target: int = 0,
    self_under_attack: bool = False,
) -> list[HealAction]:
    me = world.me
    leader_id = world.party_leader_id or (leader.object_id if leader else 0)
    allies = _party_actors(world)
    if leader is not None and leader_id not in allies:
        allies[leader_id] = leader.as_actor()
    hp = {
        oid: 100 * actor.hp / actor.max_hp
        for oid, actor in allies.items() if oid and actor.max_hp > 0 and actor.hp > 0 and not actor.is_dead
    }
    priority_target = leader_id
    if self_under_attack and hp.get(me.object_id, 100.0) < hp.get(leader_id, 100.0):
        priority_target = me.object_id
    limits = {}
    for oid in hp:
        if only_target and oid != only_target:
            continue
        if oid == me.object_id:
            limit = config.heal_self_hp_percent
        elif oid == leader_id:
            limit = config.heal_leader_hp_percent
        else:
            limit = config.heal_party_hp_percent
        limits[oid] = config.heal_hp_percent if limit is None else limit
    choices = []
    for spec in config.heals:
        if (not spec.auto and not force) or not ready(spec.id, spec.reuse_ms) or spec.kind not in {"single", "party"}:
            continue
        stats = usable_support_skill(world, spec)
        if stats is None:
            continue
        skill_limit = 100 if spec.hp_threshold_percent is None else spec.hp_threshold_percent
        needed = {
            oid: hp[oid] for oid, limit in limits.items()
            if force or hp[oid] <= min(limit, skill_limit)
        }
        if spec.kind == "party" and not only_target and stats.target == "PARTY" and world.in_party and stats.radius:
            covered = {
                oid: percent for oid, percent in needed.items()
                if me.distance_to(allies[oid]) <= stats.radius
            }
            if len(covered) >= 2:
                urgency = 0 if min(covered.values()) <= config.critical_hp_percent else 1
                choices.append(HealAction(
                    spec, me.object_id, covered, 0,
                    (urgency, int(priority_target not in covered), -spec.priority, min(covered.values())),
                ))
        elif spec.kind == "single" and stats.target in {"ONE", "PARTY_MEMBER", "SELF"}:
            for oid, percent in needed.items():
                if stats.target == "SELF" and oid != me.object_id:
                    continue
                urgency = 0 if percent <= config.critical_hp_percent else 2
                cast_range = min(spec.cast_range, stats.cast_range) if stats.cast_range > 0 else spec.cast_range
                choices.append(HealAction(
                    spec, oid, {oid: percent}, cast_range,
                    (urgency, int(oid != priority_target), -spec.priority, percent),
                ))
    return sorted(choices, key=lambda action: action.priority)


def _party_actors(world: WorldState) -> dict[int, Actor]:
    me = world.me
    allies = {me.object_id: me}
    for oid, member in world.party.items():
        if oid == me.object_id:
            continue
        actor = member.as_actor()
        if positioned := world.players.get(oid):
            actor.x, actor.y, actor.z = positioned.x, positioned.y, positioned.z
            actor.is_dead = positioned.is_dead
        else:
            actor.is_dead = actor.max_hp > 0 and actor.hp <= 0
        allies[oid] = actor
    return allies


def recovery_queue(
    world: WorldState, config: PartyConfig, ready: Callable[[int, int], bool], *, force: bool, fighting: bool,
) -> list[HealAction]:
    if not any(spec.kind in {"resurrect", "cure"} and (force or spec.auto) for spec in config.heals):
        return []
    allies = _party_actors(world)
    choices = []
    for spec in config.heals:
        if not (force or spec.auto) or spec.kind not in {"resurrect", "cure"} or not ready(spec.id, spec.reuse_ms):
            continue
        stats = usable_support_skill(world, spec)
        if stats is None:
            continue
        for oid, actor in allies.items():
            if not oid:
                continue
            if spec.kind == "resurrect":
                eligible = (
                    not fighting and stats.skill_type == "RESURRECT" and stats.target == "CORPSE_PLAYER"
                    and actor.is_dead and oid != world.me.object_id
                )
            else:
                eligible = (
                    not actor.is_dead and stats.target in {"ONE", "SELF", "PARTY_MEMBER"}
                    and (stats.target != "SELF" or oid == world.me.object_id)
                    and _has_removable_effect(world.active_effects(oid), stats)
                )
            if eligible:
                cast_range = min(spec.cast_range, stats.cast_range) if stats.cast_range > 0 else spec.cast_range
                choices.append(HealAction(
                    spec, oid, {oid: 0}, cast_range,
                    (0 if spec.kind == "resurrect" else 1, int(oid != world.party_leader_id), -spec.priority, 0.0),
                ))
    return sorted(choices, key=lambda action: action.priority)


def _has_removable_effect(effects: dict[int, int], cure: SkillCombatStats) -> bool:
    for skill_id, level in effects.items():
        stats = skill_combat_stats(skill_id, level)
        if not stats or not stats.is_debuff:
            continue
        if cure.skill_type == "CANCEL_DEBUFF":
            return True
        if (
            cure.skill_type == "NEGATE" and stats.skill_type in cure.negate_types
            and 0 < stats.abnormal_level <= cure.negate_level
        ):
            return True
    return False


def stronger_buff_active(world: WorldState, target_id: int, skill_id: int, level: int) -> bool:
    active = world.active_effects(target_id)
    if not active:
        return False
    if active.get(skill_id, 0) > level:
        return True
    incoming = skill_stack_orders(skill_id, level)
    for existing_id, existing_level in active.items():
        if existing_id != skill_id and any(
            group in incoming and order > incoming[group]
            for group, order in skill_stack_orders(existing_id, existing_level).items()
        ):
            return True
    return False
