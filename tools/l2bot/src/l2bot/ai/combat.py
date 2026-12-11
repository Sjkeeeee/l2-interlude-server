"""Бой с одной удерживаемой целью, расходники и самохил."""

from __future__ import annotations

import asyncio
import logging
import math
import time
from collections.abc import Collection, Iterable
from contextlib import contextmanager
from dataclasses import dataclass, replace

from l2bot.ai.chat_say import say_chat
from l2bot.ai.pvp_safety import PlayerSafety
from l2bot.ai.roles import CombatProfile, combat_profile
from l2bot.ai.rotation import attack_choices
from l2bot.ai.summon import PetController
from l2bot.config.loader import HuntConfig, SkillSpec
from l2bot.data.combat_stats import (
    SPOIL_SKILL_ID,
    SWEEP_SKILL_ID,
    SkillCombatStats,
    item_reuse_seconds,
    npc_attack_reach,
    skill_combat_stats,
    weapon_attack_range,
    weapon_type,
    npc_collision_radius,
    npc_run_speed,
    PLAYER_COLLISION_RADIUS,
)
from l2bot.data.protected_areas import ProtectedArea, protected_area_at
from l2bot.data.shops import MP_POTION
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor, PetKind

LOGGER = logging.getLogger("l2bot.ai.combat")

HEAL = 1011
SERVITOR_HEAL = 1127
BEAST_SOULSHOT = 6645
OUTRUN_MARGIN = 1.4
HP_POTIONS = (1539, 1061, 1060, 1540)
SOE_ITEM = 736
BLESSED_SOE_ITEM = 1538  # каст 0.2 с — спасает и под ударами; обычный SoE кастуется 20 с
# Порог зелья HP по роли: бойцы ближнего боя получают урон постоянно — пьют раньше,
# лекари сначала лечат себя навыком.
POTION_HP_BY_ROLE = {"tank": 70, "melee_dd": 65, "spoiler": 65, "support": 65,
                     "archer": 60, "mage": 55, "summoner": 55, "buffer": 55, "healer": 45}
ESCAPE_HP = 40          # ниже — оцениваем, проигрываем ли бой
# Маги/лекари кастуют медленно (Wind Strike/Heal ~4–5 с) и тонкие: живой прогон раунда 3 — оракул 19 ур.
# с 50% до смерти за 8 с, проверка «ниже 40%» не успела сработать. Им оцениваем бой раньше.
ESCAPE_HP_BY_ROLE = {"mage": 60, "summoner": 60, "healer": 60, "buffer": 60, "support": 55}
DANGER_SECONDS = 900    # сколько помнить моба, от которого пришлось убегать/умереть
HUNT_SKILLS = (1177, 1184, 1147, 1028, 1069, 1148, 1181, 1220)
_POLL_SECONDS = 0.2
_KITE_ATTACK_WINDOW = 1.0


@dataclass(frozen=True)
class PendingCast:
    skill_id: int
    target_id: int
    own_cast_revision: int
    last_action_fail: float
    confirm_by: float
    confirmed: bool = False


# Soulshot NG..S, Spiritshot NG..S, Blessed Spiritshot NG..S
SHOT_ITEM_IDS = (1835, 1463, 1464, 1465, 1466, 1467, 2509, 2510, 2511, 2512, 2513, 2514,
                 3947, 3948, 3949, 3950, 3951, 3952)

class Combat:
    def __init__(
        self, client: GameClient, *, role: str = "", hunt: HuntConfig | None = None,
        clock=time.monotonic, sleep=asyncio.sleep,
    ) -> None:
        self.client = client
        self.world = client.world
        self.clock = clock
        self.sleep = sleep
        self.role = role
        self.hunt = hunt or HuntConfig()
        self.quest_mob_ids: set[int] = set()
        self._quest_assist_oid = 0
        self.target_id = 0
        self._skill_ready: dict[int, float] = {}
        self._potion_ready = 0.0
        self._mana_potion_ready = 0.0
        self._cast_until = 0.0
        self._pending_cast: PendingCast | None = None
        self._target_retry_at: dict[int, float] = {}
        self._move_ready = 0.0
        self._kite_run_until = -math.inf
        self._kite_center: tuple[int, int, int] | None = None
        self._attack_ready = 0.0
        self._manual_stance: tuple[int, bool] | None = None
        self._stance_attempt_revision = 0
        self._stance_retry_at = 0.0
        self._spoil_attempted: set[int] = set()
        self._sweep_walk_until: dict[int, float] = {}
        self.pet = PetController(client, clock)
        self.player_safety = PlayerSafety(client, clock)
        self._reported_area: ProtectedArea | None = None
        # Оценка боя: противники, время начала, доли HP персонажа и одиночной цели.
        self._fight: tuple[frozenset[int], float, float, float] | None = None
        # шаблоны мобов, от которых бот убегал или умер (учится на ошибках): tid -> до какого времени
        self.danger_until: dict[int, float] = {}
        self._death_seen = getattr(self.world, "death_sequence", 0)
        self.escaping_until = 0.0
        self._soe_used_at = -1e9
        self._select_fails: dict[int, int] = {}
        self._all_in_logged = 0

    @property
    def profile(self) -> CombatProfile:
        return combat_profile(self.world.me.class_id, self.role)

    def live(self, object_id: int) -> Actor | None:
        return self.world.combat_mob(
            object_id, allow_raids=self.hunt.allow_raid_bosses, quest_mob_ids=self.quest_mob_ids,
            quest_target_oid=self._quest_assist_oid,
        )

    @contextmanager
    def assist_quest_target(self, object_id: int):
        previous = self._quest_assist_oid
        self._quest_assist_oid = object_id
        try:
            yield
        finally:
            self._quest_assist_oid = previous

    @contextmanager
    def allow_quest_targets(self, mob_ids: Iterable[int]):
        added = set(mob_ids) - self.quest_mob_ids
        self.quest_mob_ids.update(added)
        try:
            yield
        finally:
            self.quest_mob_ids.difference_update(added)

    @contextmanager
    def limit_kiting(self, center: tuple[int, int, int] | None):
        previous = self._kite_center
        self._kite_center = center
        try:
            yield
        finally:
            self._kite_center = previous

    async def pet_tick(self, *, paused: bool = False) -> bool:
        if not self.hunt.pet.enabled:
            return False
        return await self.pet.maintain(
            self.hunt.pet, self.profile.summons, busy=self.casting or self.is_fighting(), paused=paused,
        )

    async def avoid_players(self) -> bool:
        if await self.player_safety.tick(self.hunt.pvp_policy, self.hunt.radius, self.pet.stop):
            self.target_id = 0
            self._pending_cast = None
            self._cast_until = 0.0
            return True
        return False

    async def pause_in_protected_area(self) -> bool:
        world = self.world
        area = world.protected_area() if world.entered and not world.me.is_dead else None
        if area is None:
            self._reported_area = None
            return False
        await self.pet.stop()
        if self._reported_area != area:
            self._reported_area = area
            if world.target_id in world.npcs:
                await self.client.cancel_target()
            await say_chat(self.client, f"Движение приостановлено ({area.label}). Нужен безопасный маршрут.")
        return True

    def pick(self, candidates: Iterable[Actor]) -> Actor | None:
        me = self.world.me
        self._update_cast()
        excluded = self._blocked_targets()
        mobs = [mob for mob in candidates if mob.object_id not in excluded and self.live(mob.object_id) is not None]
        locked = next((mob for mob in mobs if mob.object_id == self.target_id), None)
        # кто бьёт нас — важнее «запомненной» цели вдали (живой Q401: бот 30 с шёл к пауку в 3000,
        # пока другой паук убивал его)
        if locked is not None:
            hitting = {a.object_id for a in self.aggressors(window=6.0)}
            recent = [m for m in mobs if m.object_id in hitting]
            if recent and locked.object_id not in hitting:
                locked = min(recent, key=lambda a: (me.distance_to(a), a.object_id))
        mob = locked or min(mobs, key=lambda a: (me.distance_to(a), a.object_id), default=None)
        self.target_id = mob.object_id if mob else 0
        return mob

    def find(
        self, radius: int, *, min_level: int | None = None, max_level: int | None = None,
        npc_ids: set[int] | None = None, avoid_ids: set[int] | None = None,
        area: tuple[tuple[int, int, int], int] | None = None,
    ) -> Actor | None:
        self._update_cast()
        mob = self.world.nearest_mob(
            radius, min_level=min_level, max_level=max_level, npc_ids=npc_ids,
            avoid_ids=avoid_ids, preferred_oid=self.target_id, priority=self.profile.target_priority,
            excluded_oids=self._blocked_targets(), area=area, allow_raids=self.hunt.allow_raid_bosses,
        )
        self.target_id = mob.object_id if mob else 0
        return mob

    def aggressors(self, radius: int = 2000, window: float = 12.0) -> list[Actor]:
        now = time.time()
        return [
            mob for oid, attacked_at in self.world.last_aggressors.items()
            if now - attacked_at <= window and (mob := self.live(oid)) is not None
            and self.world.me.distance_to(mob) <= radius
        ]

    def is_fighting(self) -> bool:
        return self.world.in_combat(self.world.me.object_id) or bool(self.aggressors())

    @property
    def casting(self) -> bool:
        self._update_cast()
        return self._pending_cast is not None or self.clock() < self._cast_until

    GHOST_SELECT_FAILS = 3

    def _blocked_targets(self) -> set[int]:
        now = self.clock()
        self._target_retry_at = {oid: until for oid, until in self._target_retry_at.items() if until > now}
        return set(self._target_retry_at)

    def _defer_target(self, oid: int) -> None:
        if not oid or oid == self.world.me.object_id:
            return
        self._target_retry_at[oid] = self.clock() + 2
        if self.target_id == oid:
            self.target_id = 0

    def _debug_skip(self, reason: str, mob: Actor, **extra) -> None:
        if not LOGGER.isEnabledFor(logging.DEBUG):
            return
        now = self.clock()
        if now < getattr(self, "_debug_skip_at", 0.0):
            return
        self._debug_skip_at = now + 1.0
        LOGGER.debug("combat_skip", extra={"reason": reason, "mob": mob.object_id, **extra})

    def _update_cast(self) -> None:
        cast = self._pending_cast
        if cast is None:
            return
        world = self.world
        now = self.clock()
        own = cast.target_id == world.me.object_id
        if not cast.confirmed:
            observed = world.find_own_cast(cast.target_id, cast.skill_id, after=cast.own_cast_revision)
            if observed is not None:
                elapsed = max(0.0, time.monotonic() - observed.at)
                if observed.hit_time_ms > 0:
                    self._cast_until = now + max(0.0, observed.hit_time_ms / 1000 + _POLL_SECONDS - elapsed)
                if observed.reuse_ms > 0:
                    server_ready = now + observed.reuse_ms / 1000 - elapsed
                    if cast.skill_id == SERVITOR_HEAL:
                        self._skill_ready[cast.skill_id] = server_ready
                    else:
                        self._skill_ready[cast.skill_id] = max(self._skill_ready.get(cast.skill_id, 0.0), server_ready)
                cast = replace(cast, confirmed=True)
                self._pending_cast = cast
        # An already issued quest assist cast may still be in flight after the assignment scope ends.
        pet = world.pet
        if cast.skill_id == SWEEP_SKILL_ID:
            target_present = cast.target_id in world.npcs
        elif cast.skill_id == SERVITOR_HEAL:
            target_present = pet is not None and pet.object_id == cast.target_id and not pet.dead
        else:
            target_present = world.combat_mob(
                cast.target_id, allow_raids=self.hunt.allow_raid_bosses, quest_target_oid=cast.target_id,
            ) is not None
        if world.me.is_dead or (not own and not target_present):
            self._pending_cast = None
            self._cast_until = 0
            if self.target_id == cast.target_id:
                self.target_id = 0
        elif not cast.confirmed and (world.last_action_fail > cast.last_action_fail or now >= cast.confirm_by):
            self._pending_cast = None
            self._cast_until = 0
            self._skill_ready[cast.skill_id] = now + 0.4
            self._defer_target(cast.target_id)
        elif cast.confirmed and now >= self._cast_until:
            self._pending_cast = None

    # Маг/лекарь соло (круг 4): с порогом «сесть» 20% оракул начинал бой с 21% HP и умирал от второго моба.
    PULL_HP_PERCENT = 60
    PULL_MP_PERCENT = 30
    PULL_STAND_HP_PERCENT = 85
    PULL_STAND_MP_PERCENT = 70

    async def regenerate(
        self, config: HuntConfig, *, before_travel: bool = False, before_pull: bool = False,
    ) -> bool:
        """Возвращает True, если этот тик занят регенерацией.

        before_travel: перед походом в зону с агрессивными мобами отдыхаем до порога
        «встать» (stand_*), а не до «сесть» (живой баг: оракул после воскрешения шёл
        в Поля Лангк с ~1/3 HP и погибал за секунды, 2 раза подряд).
        """
        world = self.world
        me = world.me
        if me.is_dead or self.casting:
            return False
        fighting = self.is_fighting() or (
            world.in_party and any(world.in_combat(oid) for oid in world.party)
        )
        hp, mp = world.hp_percent(), world.mp_percent()
        caster_pull = before_pull and self.profile.distance != "melee"
        stand_hp = max(config.stand_hp_percent, self.PULL_STAND_HP_PERCENT) if caster_pull else config.stand_hp_percent
        stand_mp = max(config.stand_mp_percent, self.PULL_STAND_MP_PERCENT) if caster_pull else config.stand_mp_percent
        if world.sitting:
            ready = (not me.max_hp or hp >= stand_hp) and (
                not me.max_mp or mp >= stand_mp
            )
            if fighting or ready:
                await self.client.stand()
            return True
        sit_hp = config.stand_hp_percent if before_travel else config.sit_hp_percent
        sit_mp = config.stand_mp_percent if before_travel else config.sit_mp_percent
        need_rest = (me.max_hp and hp < sit_hp if before_travel else me.max_hp and hp <= sit_hp) or (
            me.max_mp and mp < sit_mp if before_travel else me.max_mp and mp <= sit_mp
        )
        if caster_pull and not before_travel:
            need_rest = need_rest or bool(me.max_hp and hp < self.PULL_HP_PERCENT) or bool(
                me.max_mp and mp < self.PULL_MP_PERCENT)
        if need_rest and not fighting:
            await self.client.sit()
            return True
        return False

    def _stats(self, skill_id: int) -> SkillCombatStats | None:
        if not self.world.has_skill(skill_id):
            return None
        stats = skill_combat_stats(skill_id, self.world.skills[skill_id].level)
        if stats and stats.item_count and self.world.item_count(stats.item_id) < stats.item_count:
            return None
        return stats

    def request_stance(self, skill_id: int, enabled: bool) -> bool:
        known = self.world.skills.get(skill_id)
        stats = skill_combat_stats(skill_id, known.level) if known and self.world.has_skill(skill_id) else None
        if not stats or stats.operate_type != "TOGGLE" or stats.target != "SELF":
            return False
        self._manual_stance = (skill_id, enabled)
        return True

    async def maintain_stance(self, *, automatic: bool = True) -> bool:
        world = self.world
        if world.me.is_dead or world.sitting or self.casting or not world.self_effects_revision:
            return False
        if self._manual_stance:
            skill_id, desired = self._manual_stance
        elif automatic:
            stances = self.profile.stances if self.hunt.stances is None else self.hunt.stances
            available = [
                spec for spec in stances
                if spec.auto and world.me.level >= spec.min_char_level and world.has_skill(spec.id)
            ]
            if not available:
                return False
            skill_id = max(available, key=lambda spec: spec.priority).id
            desired = True
        else:
            return False
        now = self.clock()
        revision = world.self_effects_revision
        if self._stance_attempt_revision == revision:
            return False
        _, expires = world.self_effects.get(skill_id, (0, 0.0))
        if (expires > now) == desired or now < self._stance_retry_at:
            return False
        known = world.skills.get(skill_id)
        stats = skill_combat_stats(skill_id, known.level) if known and world.has_skill(skill_id) else None
        if not stats or stats.operate_type != "TOGGLE" or stats.target != "SELF":
            return False
        if desired and (world.me.mp < stats.mp or self._stats(skill_id) is None):
            return False
        await self.client.use_skill(skill_id, ctrl=False)
        self._stance_attempt_revision = revision
        self._stance_retry_at = now + max(2.0, stats.reuse_seconds)
        self._cast_until = now + max(_POLL_SECONDS, stats.hit_seconds)
        return True

    async def _select(self, object_id: int) -> bool:
        if self.world.me.is_dead:
            return False
        if self.world.target_id != object_id:
            await self.client.action(object_id)
            await self.client.wait_target(object_id)
        confirmed = self.world.target_id == object_id and not self.world.me.is_dead
        if not confirmed:
            self._defer_target(object_id)
            fails = self._select_fails.get(object_id, 0) + 1
            self._select_fails[object_id] = fails
            if fails >= self.GHOST_SELECT_FAILS and not self.world.me.is_dead:
                # Сервер не выделяет объект (Action → ActionFailed, target == null): его уже нет в мире.
                ghost = self.world.npcs.pop(object_id, None)
                self._select_fails.pop(object_id, None)
                if ghost is not None:
                    LOGGER.info("combat_ghost_target", extra={"oid": object_id, "npc": ghost.npc_id % 1_000_000,
                                                              "dist": round(self.world.me.distance_to(ghost))})
        else:
            self._select_fails.pop(object_id, None)
        return confirmed

    async def _cast(
        self, skill_id: int, stats: SkillCombatStats, reuse_floor: float = 0.0, *, target_id: int | None = None,
    ) -> None:
        now = self.clock()
        self._cast_until = now + max(_POLL_SECONDS, stats.hit_seconds)
        self._pending_cast = PendingCast(
            skill_id, self.world.target_id if target_id is None else target_id,
            self.world.own_cast_revision, self.world.last_action_fail, now + 1.5,
        )
        await self.client.use_skill(skill_id, ctrl=False)
        self._skill_ready[skill_id] = now + max(_POLL_SECONDS, stats.reuse_seconds, reuse_floor)

    async def heal_servitor(self, under: int = 70) -> bool:
        world = self.world
        me = world.me
        pet = world.pet
        if (
            pet is None or pet.kind != PetKind.SERVITOR or pet.dead
            or pet.max_hp <= 0 or pet.hp * 100 >= pet.max_hp * under
            or me.is_dead or world.sitting or self.casting
            or self.clock() < self._skill_ready.get(SERVITOR_HEAL, 0)
        ):
            return False
        stats = self._stats(SERVITOR_HEAL)
        if (
            not stats or stats.target != "SUMMON" or stats.skill_type != "HEAL" or me.mp < stats.mp
            or me.distance_to((pet.x, pet.y, pet.z)) > stats.cast_range
        ):
            return False
        # aCis resolves TARGET_SUMMON to the owner's servitor without changing the selected opponent.
        await self._cast(SERVITOR_HEAL, stats, target_id=pet.object_id)
        return True

    async def try_quest_control(self, mob: Actor, skill_id: int) -> bool:
        me = self.world.me
        if (
            self.casting or self.world.sitting or self.world.in_dangerous_zone()
            or self.world.hp_percent() < 55 or self.clock() < self._skill_ready.get(skill_id, 0)
            or mob.object_id in self._blocked_targets()
        ):
            return False
        stats = self._stats(skill_id)
        if not stats or stats.skill_type != "ROOT" or stats.target != "ONE" or stats.operate_type != "ACTIVE":
            return False

        def ready() -> bool:
            target = self.live(mob.object_id)
            return (
                target is not None and not me.is_dead and me.distance_to(target) <= stats.cast_range
                and me.mp - stats.mp >= self._attack_mp_floor()
            )

        if not ready():
            return False
        await self.ensure_shots()
        if not await self._select(mob.object_id) or not ready():
            return False
        await self._cast(skill_id, stats)
        return True

    async def _spoil_before_attack(self, mob: Actor) -> bool:
        world = self.world
        if not world.has_skill(SWEEP_SKILL_ID):
            return False
        self._spoil_attempted.intersection_update(world.npcs)
        if mob.object_id in self._spoil_attempted or mob.object_id in world.confirmed_spoil:
            return False
        stats = self._stats(SPOIL_SKILL_ID)
        if not stats or stats.target != "ONE" or stats.mp > world.me.mp - self._attack_mp_floor():
            return False
        if self.clock() < self._skill_ready.get(SPOIL_SKILL_ID, 0):
            return False
        # как у остальных ближних навыков: сервер добавляет радиусы столкновения. Раньше Spoil проверял
        # «голые» 40, а Stun Attack — 40+радиусы, и гном в пати сначала оглушал, потом спойлил (живой прогон).
        reach = stats.cast_range + PLAYER_COLLISION_RADIUS + npc_collision_radius(mob.npc_id % 1_000_000)
        distance = world.me.distance_to(mob)
        if distance > reach:
            if distance <= max(self.hunt.radius, 600):
                await self._close_to_range(mob, distance, stats.cast_range)
                return True
            return False
        if not await self._select(mob.object_id) or self.live(mob.object_id) is None:
            return False
        if world.me.distance_to(mob) > reach or stats.mp > world.me.mp - self._attack_mp_floor():
            return False
        self._spoil_attempted.add(mob.object_id)
        await self._cast(SPOIL_SKILL_ID, stats)
        return True

    async def sweep_corpse(self) -> bool:
        world = self.world
        me = world.me
        if not self.profile.spoil or me.is_dead or world.sitting or world.in_dangerous_zone() or self.casting:
            return False
        if self.aggressors() or (me.max_hp and world.hp_percent() <= self.hunt.sit_hp_percent):
            return False
        stats = self._stats(SWEEP_SKILL_ID)
        if (not stats or stats.target != "CORPSE_MOB" or stats.mp > me.mp
                or self.clock() < self._skill_ready.get(SWEEP_SKILL_ID, 0)):
            return False
        confirmed = world.confirmed_spoil & world.sweepable_corpses
        candidates = [
            corpse for oid in confirmed if (corpse := world.npcs.get(oid)) is not None
            and corpse.is_dead and me.distance_to(corpse) <= self.hunt.radius
            and protected_area_at((corpse.x, corpse.y, corpse.z)) is None
        ]
        if not candidates:
            return False
        corpse = min(candidates, key=me.distance_to)
        oid = corpse.object_id
        self._sweep_walk_until = {saved: until for saved, until in self._sweep_walk_until.items() if saved in confirmed}
        distance = me.distance_to(corpse)
        if distance > stats.cast_range:
            until = self._sweep_walk_until.get(oid)
            if until is None:
                if self.clock() < self._move_ready:
                    return True
                self._sweep_walk_until[oid] = self.clock() + 4.0
                await self._close_to_range(corpse, distance, stats.cast_range)
            elif self.clock() >= until:
                world.confirmed_spoil.discard(oid)
                return False
            return True
        if not await self._select(oid):
            world.confirmed_spoil.discard(oid)
            return False
        if oid not in world.npcs or not world.npcs[oid].is_dead or self.aggressors() or me.distance_to(corpse) > stats.cast_range:
            return False
        world.confirmed_spoil.discard(oid)
        await self._cast(SWEEP_SKILL_ID, stats)
        return True

    def potion_threshold(self) -> int:
        configured = getattr(self.hunt, "potion_hp_percent", None)
        if configured:
            return int(configured)
        return POTION_HP_BY_ROLE.get(self.profile.role, 65)

    def can_outrun(self, mob: Actor) -> bool:
        """Убежим ли: наша скорость (UserInfo) заметно выше runSpd моба. Неизвестно — считаем, что да."""
        mine = float(self.world.me.run_speed or 0)
        theirs = npc_run_speed(int(mob.npc_id or 0) % 1_000_000)
        if mine <= 0 or theirs <= 0:
            return True
        # 15% запаса мало: оракул с Wind Walk (≈142 против 108.9 у Vuku Orc Fighter) «убегал» и получил 6 ударов
        # за 20 с без единого каста (живой круг 4) — моб в контакте бьёт, пока мы разрываем дистанцию.
        return mine > theirs * OUTRUN_MARGIN

    def escape_threshold(self) -> int:
        return ESCAPE_HP_BY_ROLE.get(self.profile.role, ESCAPE_HP)

    def dangerous_templates(self) -> set[int]:
        self._learn_from_death()
        now = self.clock()
        self.danger_until = {tid: until for tid, until in self.danger_until.items() if until > now}
        return set(self.danger_until)

    def _learn_from_death(self) -> None:
        sequence = getattr(self.world, "death_sequence", 0)
        if sequence == getattr(self, "_death_seen", 0):
            return
        self._death_seen = sequence
        report_fn = getattr(self.client, "death_report", None)
        report = report_fn() if callable(report_fn) else {}
        killer = report.get("killer", "") if isinstance(report, dict) else ""
        if killer.startswith("npc:"):
            self.remember_danger(int(killer[4:]), "killed_me")

    async def escape_tick(self) -> bool:
        """Продолжить отступление, даже если цель уже не выбирается поиском."""
        if self.clock() >= self.escaping_until or self.world.me.is_dead:
            return False
        chasers = self.aggressors(window=6.0)
        if not chasers:
            self.escaping_until = 0.0
            return False
        return await self._continue_escape(min(chasers, key=self.world.me.distance_to))

    def remember_danger(self, npc_id: int, reason: str) -> None:
        tid = int(npc_id or 0) % 1_000_000
        if not tid:
            return
        self.danger_until[tid] = self.clock() + DANGER_SECONDS
        LOGGER.info("combat_danger_learned", extra={"npc": tid, "reason": reason, "seconds": DANGER_SECONDS})

    def _losing(self, mob: Actor) -> bool:
        """Проигрываем ли бой: HP падает быстрее, чем у моба, и запаса нет."""
        me_hp = self.world.hp_percent()
        attackers = self.aggressors(window=6.0)
        group = len(attackers) > 1
        opponents = frozenset(attacker.object_id for attacker in attackers) if group else frozenset((mob.object_id,))
        mob_hp = 100.0 * mob.hp / mob.max_hp if mob.max_hp and not group else 100.0
        now = self.clock()
        if self._fight is None:
            self._fight = (opponents, now, me_hp, mob_hp)
            return False
        previous, t0, my0, mob0 = self._fight
        if opponents != previous:
            # Смена цели или состава той же группы не сбрасывает замер полученного урона.
            same_group = group and len(previous) > 1 and not opponents.isdisjoint(previous)
            if not same_group:
                t0, my0, mob0 = now, me_hp, mob_hp
            self._fight = (opponents, t0, my0, mob0)
        if me_hp >= self.escape_threshold():
            return False
        elapsed = now - t0
        if elapsed < 3.0:
            return False
        my_rate = (my0 - me_hp) / elapsed
        mob_rate = (mob0 - mob_hp) / elapsed
        if my_rate <= 0:
            return False
        time_me = me_hp / my_rate
        time_mob = mob_hp / mob_rate if mob_rate > 0 else float("inf")
        potion_soon = any(self.world.item_object_id(item) for item in HP_POTIONS) and self.clock() + 1.5 >= self._potion_ready
        # зелье откладывает отступление, только пока запас ещё есть (живой прогон: оракул с зельями
        # начал отступать на 24% и не успел)
        if potion_soon and me_hp >= self.escape_threshold() * 0.6:
            return False
        return time_me < time_mob * 1.2

    async def maybe_escape(self, mob: Actor, threats: Collection[Actor] = ()) -> bool:
        """Бой идёт плохо — уходим (бег от моба, затем SoE) и запоминаем моба как опасного."""
        me = self.world.me
        if me.is_dead or not self.hunt.escape_when_losing or self.world.in_party:
            return False  # в пати не бросаем бой: рядом лекарь и лидер
        if self.clock() < self.escaping_until:
            return await self._continue_escape(mob)
        if not self._losing(mob):
            return False
        if self._can_self_heal():
            return False  # лекарь сначала лечит себя (engage), а не бежит
        self.remember_danger(mob.npc_id, "losing")
        blessed = self.world.item_object_id(BLESSED_SOE_ITEM)
        if not blessed and not self.can_outrun(mob):
            # Убежать нельзя (моб не медленнее нас), обычный SoE под ударами 20 с не докастовать:
            # отступление только подставит спину. Живой прогон Q409: оракул «отступал» от Vuku Orc
            # Fighter (108 против ~120 ед/с) и погиб. Дерёмся до конца, с зельями.
            if self._all_in_logged != mob.object_id:
                self._all_in_logged = mob.object_id
                LOGGER.info("combat_all_in", extra={"mob": mob.object_id, "npc": int(mob.npc_id or 0) % 1_000_000,
                                                    "hp": round(self.world.hp_percent()),
                                                    "my_speed": int(self.world.me.run_speed or 0),
                                                    "mob_speed": int(npc_run_speed(int(mob.npc_id or 0) % 1_000_000))})
            return False
        report = getattr(self.client, "death_report", None)
        LOGGER.info("combat_escape", extra={"mob": mob.object_id, "npc": int(mob.npc_id or 0) % 1_000_000,
                                            "hp": round(self.world.hp_percent()),
                                            "mob_hp": round(100.0 * mob.hp / mob.max_hp) if mob.max_hp else -1})
        self.escaping_until = self.clock() + 25.0
        self.target_id = 0
        await say_chat(self.client, "Этот моб мне не по силам, отступаю.")
        return await self._continue_escape(mob)

    async def _continue_escape(self, mob: Actor) -> bool:
        me = self.world.me
        if not self.aggressors(window=4.0) and self.world.hp_percent() >= self.escape_threshold():
            self.escaping_until = 0.0
            return False
        await self.sip_potion(under=100)
        blessed = self.world.item_object_id(BLESSED_SOE_ITEM)
        if blessed and self.clock() - self._soe_used_at > 5:
            self._soe_used_at = self.clock() - 20  # каст мгновенный — не ждём 22 с
            LOGGER.info("combat_escape_soe", extra={"hp": round(self.world.hp_percent()), "blessed": 1})
            await self.client.use_item(blessed)
            return True
        soe = self.world.item_object_id(SOE_ITEM)
        # обычный SoE — только когда нас уже не бьют (каст 20 с сбивается/не успевает под ударами)
        if soe and not self.aggressors(window=3.0) and self.clock() - self._soe_used_at > 30:
            self._soe_used_at = self.clock()
            LOGGER.info("combat_escape_soe", extra={"hp": round(self.world.hp_percent())})
            await self.client.use_item(soe)
            return True
        if self.clock() - self._soe_used_at < 22:
            return True  # идёт каст SoE — не двигаемся, чтобы не сбить
        dx, dy = me.x - mob.x, me.y - mob.y
        length = math.hypot(dx, dy) or 1.0
        target = (round(me.x + dx / length * 900), round(me.y + dy / length * 900), me.z)
        await self._move(target)
        return True

    async def sip_potion(self, under: int | None = None) -> bool:
        if under is None:
            under = self.potion_threshold()
        if self.world.me.is_dead or self.world.hp_percent() >= under:
            return False
        if self.casting or self.clock() < self._potion_ready:
            return False
        for item_id in HP_POTIONS:
            oid = self.world.item_object_id(item_id)
            reuse = item_reuse_seconds(item_id) if oid else None
            if reuse is not None:
                await self.client.use_item(oid)
                self._potion_ready = self.clock() + reuse
                return True
        return False

    def _attack_mp_floor(self) -> float:
        policy = self.hunt.mana_policy
        if policy == "auto":
            policy = self.profile.mana_policy
        if policy == "nuke":
            return 0.0
        reserve = self.hunt.mana_reserve_percent
        if reserve is None:
            reserve = self.hunt.sit_mp_percent if policy == "reserve" else 0
        return self.world.me.max_mp * reserve / 100

    async def sip_mana_potion(self) -> bool:
        if (
            self.world.me.is_dead or self.casting or self.clock() < self._mana_potion_ready
            or self.world.mp_percent() > self.hunt.sit_mp_percent or not self.is_fighting()
        ):
            return False
        oid = self.world.item_object_id(MP_POTION)
        reuse = item_reuse_seconds(MP_POTION) if oid else None
        if not reuse:
            return False
        await self.client.use_item(oid)
        self._mana_potion_ready = self.clock() + reuse
        return True

    def _can_self_heal(self) -> bool:
        stats = self._stats(HEAL)
        return bool(stats and self.world.me.mp >= stats.mp and self.clock() >= self._skill_ready.get(HEAL, 0))

    async def _self_heal(self, enemy: Actor, candidates: Iterable[Actor]) -> bool:
        me = self.world.me
        stats = self._stats(HEAL)
        if (not stats or me.mp < stats.mp or not me.object_id
                or self.clock() < self._skill_ready.get(HEAL, 0)):
            return False
        try:
            if not await self._select(me.object_id) or me.mp < stats.mp:
                return False
            await self._cast(HEAL, stats)
            # MagicSkillUse сообщает о начале каста. Держим серверную цель
            # до окончания времени каста, подтверждённого сервером.
            while not me.is_dead and self.casting:
                remaining = self._cast_until - self.clock()
                await self.sleep(min(_POLL_SECONDS, remaining) if remaining > 0 else _POLL_SECONDS)
            return True
        finally:
            if not me.is_dead:
                target = self.live(enemy.object_id) or self.pick(candidates)
                if target is not None:
                    await self._select(target.object_id)
                elif self.world.target_id == me.object_id:
                    await self.client.cancel_target()

    async def _move(self, xyz: tuple[int, int, int]) -> None:
        if self.clock() >= self._move_ready:
            await self.client.move_to(*xyz)
            self._move_ready = self.clock() + 0.6

    GEO_CHASE_DISTANCE = 600   # дальше — подходим по геодате, а не прямым MoveTo
    GEO_CHASE_FAILS = 3

    async def _close_to_range(self, mob: Actor, distance: float, attack_range: int) -> None:
        me = self.world.me
        if distance > self.GEO_CHASE_DISTANCE and await self._geo_chase(mob, attack_range):
            return
        ratio = 1 - (0.75 * attack_range / distance)
        await self._move((
            round(me.x + (mob.x - me.x) * ratio),
            round(me.y + (mob.y - me.y) * ratio),
            round(me.z + (mob.z - me.z) * ratio),
        ))

    async def _geo_chase(self, mob: Actor, attack_range: int) -> bool:
        """Живой круг 5 (Q211): Baraham в 2700 за склоном, прямой MoveTo сервер не пускал — 4 мин на месте."""
        from l2bot.geo.conv import configured_geomap

        if configured_geomap() is None or not hasattr(self.client, "_send"):
            return False
        from l2bot.ai.learner import _walk_to

        oid = mob.object_id
        before = self.world.me.distance_to(mob)
        await _walk_to(self.client, mob.x, mob.y, mob.z, max(attack_range, 100),
                       lambda: self.live(oid) is None or self.world.me.is_dead, timeout=20, avoid_aggro=False)
        fails = self.__dict__.setdefault("_chase_fails", {})
        if self.world.me.distance_to(mob) < before - 150:
            fails.pop(oid, None)
        else:
            fails[oid] = fails.get(oid, 0) + 1
            if fails[oid] >= self.GEO_CHASE_FAILS:
                LOGGER.info("combat_chase_unreachable", extra={"mob": oid, "npc": mob.npc_id, "dist": round(before)})
                fails.pop(oid, None)
                self._defer_target(oid)
        return True

    async def _kite(
        self, mob: Actor, threats: Iterable[Actor], cast_range: int = 0, min_threats: int = 1
    ) -> bool:
        me = self.world.me
        nearby = []
        for enemy in {actor.object_id: actor for actor in threats}.values():
            reach = npc_attack_reach(enemy.npc_id % 1_000_000)
            if reach and me.distance_to(enemy) <= 2 * reach:
                nearby.append((enemy, reach))
        if len(nearby) < min_threats:
            return False
        now = self.clock()
        if now < self._kite_run_until:
            return True
        if now < max(self._move_ready, self._kite_run_until + _KITE_ATTACK_WINDOW):
            return False

        def clearance(xyz: tuple[int, int, int]) -> float:
            return min(enemy.distance_to(xyz) - reach for enemy, reach in nearby)

        step = 2 * max(reach for _, reach in nearby)
        points = [
            (round(me.x + step * math.cos(angle)), round(me.y + step * math.sin(angle)), me.z)
            for angle in (i * math.tau / 8 for i in range(8))
        ]
        if self._kite_center is not None:
            limit = max(self.hunt.radius, me.distance_to(self._kite_center))
            points = [point for point in points if math.dist(point, self._kite_center) <= limit]
            if not points:
                return False
        in_range = [p for p in points if not cast_range or mob.distance_to(p) <= cast_range]
        target = max(in_range or points, key=clearance)
        if clearance(target) <= clearance((me.x, me.y, me.z)):
            return False
        LOGGER.debug("combat_kite", extra={"mob": mob.object_id, "threats": len(nearby), "hp": round(self.world.hp_percent())})
        await self._move(target)
        # После короткого отхода даём время для каста, даже если сервер остановил движение.
        self._kite_run_until = self._move_ready
        return True

    async def ensure_shots(self, item_ids: Iterable[int] = SHOT_ITEM_IDS) -> None:
        """Автососки/спириты для всего, что лежит в инвентаре (сервер сам берёт подходящий грейд).

        Живой круг 5: оракул 19 с 400 Spiritshot: No Grade ни разу их не включил — Wind Strike без спирита
        не добивал Vuku Orc Fighter (282 HP) за 3 каста, бот погибал. Сервер aCis спокойно принимает и
        несовпадающий грейд, поэтому включаем все виды, что есть.
        """
        enabled = self.__dict__.setdefault("_auto_shots", set())
        send = getattr(self.client, "auto_shot", None)
        if send is None:
            return
        for item_id in item_ids:
            have = self.world.item_count(item_id) > 0
            if have and item_id not in enabled:
                enabled.add(item_id)
                LOGGER.info("auto_shot_on", extra={"item": item_id})
                await send(item_id, True)
            elif not have:
                enabled.discard(item_id)

    async def engage(
        self, mob: Actor, skills: Iterable[int | SkillSpec] | None = None, *,
        threats: Collection[Actor] = (), attack_interval: float = 0.8, single_target: bool = False,
        spoil: bool = False, use_pet: bool = False, required_damage_skill_id: int = 0,
    ) -> None:
        me = self.world.me
        if (me.is_dead or self.world.in_dangerous_zone() or self.live(mob.object_id) is None or self.casting
                or mob.object_id in self._blocked_targets()):
            self._debug_skip("early", mob, dz=self.world.in_dangerous_zone(), live=self.live(mob.object_id) is not None,
                             casting=self.casting, pending=bool(self._pending_cast))
            return
        if self.world.sitting:
            await self.client.stand()
            return
        await self.ensure_shots()
        if await self.maybe_escape(mob, threats):
            return
        if await self.sip_potion() or await self.sip_mana_potion():
            return
        if await self.maintain_stance():
            return
        if self.world.hp_percent() < 55 and await self._self_heal(mob, threats):
            return
        if me.is_dead or self.live(mob.object_id) is None:
            return
        if required_damage_skill_id:
            skills = (required_damage_skill_id,)
        elif skills is None:
            skills = self.profile.attack
        # The caller selects the quest's verified target for the required spell.
        allow_undead_target = bool(required_damage_skill_id)
        choices = attack_choices(
            self.world, mob, skills, threats, self._skill_ready, self.clock(), single_target=single_target,
            mp_floor=self._attack_mp_floor(), allow_raids=self.hunt.allow_raid_bosses,
            allow_undead_target=allow_undead_target,
        )
        wtype = weapon_type(self.world.right_hand_item_id or 0)
        choices = [choice for choice in choices if choice.stats.allows_weapon(wtype)]
        kite_range = max((choice.stats.cast_range for choice in choices if choice.stats.magic), default=0)
        if kite_range and await self._kite(mob, threats, kite_range, min_threats=2):
            return
        if spoil and self.profile.spoil and await self._spoil_before_attack(mob):
            return
        if use_pet:
            await self.pet.assist(self.hunt.pet, mob.object_id, self._select, self.live)

        distance = me.distance_to(mob)
        weapon_range = weapon_attack_range(self.world.right_hand_item_id or 0)
        reach = npc_attack_reach(mob.npc_id % 1_000_000)
        ranged_range = max(kite_range, weapon_range)
        if self.profile.distance == "ranged" and reach and ranged_range and self.can_outrun(mob):
            if distance < min(1.5 * reach, 0.6 * ranged_range) and await self._kite(
                mob, (mob, *threats), ranged_range,
            ):
                return
        now = self.clock()
        ready = [choice for choice in choices if choice.ready]
        self._debug_skip("choices", mob, n=len(choices), ready=[c.spec.id for c in ready], dist=round(distance),
                         ranges=[c.stats.cast_range for c in ready], hp=round(self.world.hp_percent()))
        # для ближних навыков (castRange 40) сервер добавляет радиусы столкновения;
        # без этого боец «топчется» в 45–80 от моба и не бьёт
        slack = PLAYER_COLLISION_RADIUS + npc_collision_radius(mob.npc_id % 1_000_000)

        def in_range(choice, dist):
            rng = choice.stats.cast_range
            return dist <= (rng + slack if rng <= 150 else rng)

        for choice in ready:
            if in_range(choice, distance):
                if await self._select(mob.object_id) and self.live(mob.object_id) is not None:
                    confirmed = attack_choices(
                        self.world, mob, (choice.spec,), threats, self._skill_ready, self.clock(),
                        single_target=single_target, mp_floor=self._attack_mp_floor(),
                        allow_raids=self.hunt.allow_raid_bosses, allow_undead_target=allow_undead_target,
                    )
                    if confirmed and confirmed[0].ready and in_range(choice, me.distance_to(mob)):
                        LOGGER.debug("combat_cast", extra={"skill": choice.spec.id, "mob": mob.object_id, "hp": round(self.world.hp_percent()), "mp": me.mp})
                        await self._cast(choice.spec.id, choice.stats, choice.spec.reuse_ms / 1000)
                return
        # бойцу ближнего боя убегать от моба бессмысленно: тот же темп, удары в спину,
        # а сам не бьёт (живой прогон Warrior: 5 смертей подряд на 7–18% HP в «кайте»)
        low_hp_kite = (self.world.hp_percent() < 55 and self.profile.distance != "melee"
                       and self.can_outrun(mob))
        if (kite_range or low_hp_kite) and await self._kite(mob, threats, kite_range):
            return
        if ready:
            cast_range = max(choice.stats.cast_range for choice in ready)
            await self._close_to_range(mob, distance, cast_range)
            return
        if not required_damage_skill_id and not kite_range and now >= self._attack_ready:
            # сервер считает дальность удара с радиусами столкновения: без них боец
            # «упирается» в моба на 50–60 и бесконечно подходит, не нанося удара
            # (живой прогон TestDD у Крумы: минута без единой атаки)
            melee_reach = weapon_range + slack if weapon_range and weapon_range <= 150 else weapon_range
            if weapon_range and distance > melee_reach:
                await self._close_to_range(mob, distance, weapon_range)
                return
            if (
                await self._select(mob.object_id) and self.live(mob.object_id) is not None
                and (not weapon_range or me.distance_to(mob) <= melee_reach)
            ):
                await self.client.attack(mob.object_id)
                self._attack_ready = self.clock() + attack_interval
