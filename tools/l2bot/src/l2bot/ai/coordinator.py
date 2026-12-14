"""Координатор нескольких компаньонов: бафы, хил, ассист, чат, формация."""

from __future__ import annotations

import logging
import math
import time
from collections.abc import Collection
from dataclasses import dataclass, replace
from threading import RLock

from l2bot.ai.loot import PICKUP_WAIT_SECONDS
from l2bot.ai.party_ipc import PartyIpc, Presence
from l2bot.ai.support import usable_support_skill
from l2bot.commands.address import Directed, recipients, understand_directed_configured
from l2bot.commands.intents import Intent
from l2bot.commands.nlu import format_reply
from l2bot.config.party_file import FormationConfig, PartySetup
from l2bot.world.state import PartyMember

LOGGER = logging.getLogger("l2bot.coordinator")

# Истечение бронирования каста, если бот не подтвердил результат.
RESERVE_SEC = 8.0
PARTY_COMBAT_LEASH = 1200


@dataclass
class Reservation:
    bot: str
    until: float
    reason: str


class Coordinator:
    def __init__(self, setup: PartySetup, *, ipc: PartyIpc | None = None) -> None:
        self.setup = setup
        self.leader = setup.leader
        self.formation = setup.formation or FormationConfig()
        self.ipc = ipc
        self._bots: dict[str, object] = {}  # name -> Companion
        self._order: list[str] = []
        self._roles: dict[str, str] = {}
        self._buff_candidates: dict[int, list[str]] = {}
        self._heal_lock: dict[int, Reservation] = {}  # target oid
        self._buff_lock: dict[tuple[int, int], Reservation] = {}  # (skill, target) target=0 for PARTY
        self._loot_lock: dict[int, Reservation] = {}
        self._cast_lock = RLock()
        if ipc is not None:
            self._heal_lock = ipc.heal_locks
            self._buff_lock = ipc.buff_locks
            self._loot_lock = ipc.loot_locks
            self._cast_lock = ipc.cast_lock
        self._seen_chat: dict[tuple[str, str], float] = {}
        self._chat_log: list[dict] = []
        self._last_reply = ""
        self._reply_bot: str = ""

    # --- регистрация ---
    def register(self, companion) -> None:
        name = (
            companion.client.world.me.name or getattr(companion, "char_name", "")
            or getattr(companion, "display_name", "") or "bot"
        ).strip()
        previous = self._bots.get(name)
        if previous is not None and previous is not companion:
            self.unregister(name)
        companion.coordinator = self
        companion.char_name = name
        self._bots[name] = companion
        if name not in self._order:
            self._order.append(name)
        role = (getattr(companion.config, "role", "") or "").strip().lower()
        self._roles[name] = role
        occupied = {other.config.formation_slot for other in self._bots.values() if other is not companion}
        slot = max(0, companion.config.formation_slot)
        if slot in occupied:
            slot = next(index for index in range(len(occupied) + 1) if index not in occupied)
        companion.config.formation_slot = slot
        self._rebuild_owners()
        if not self._reply_bot:
            self._reply_bot = name
        self.publish(companion)
        LOGGER.info("registered", extra={"bot": name, "role": role, "slot": companion.config.formation_slot})

    def unregister(self, name: str, *, expected=None) -> None:
        bot = self._bots.get(name)
        if bot is None or (expected is not None and bot is not expected):
            return
        self._bots.pop(name)
        bot.coordinator = None
        if name in self._order:
            self._order.remove(name)
        self._roles.pop(name, None)
        with self._cast_lock:
            for table in (self._heal_lock, self._buff_lock, self._loot_lock):
                for key in [key for key, lock in table.items() if lock.bot == name]:
                    table.pop(key, None)
        if self.ipc is not None:
            self.ipc.presences.pop(name, None)
        if self._reply_bot == name:
            self._reply_bot = next(iter(self._order), "")
        self._rebuild_owners()

    def bot_names(self) -> list[str]:
        if self.ipc is not None:
            return [name for name, _ in self.bots_and_roles()]
        return list(self._order)

    def bots_and_roles(self) -> list[tuple[str, str]]:
        local = [(name, self._roles.get(name, "")) for name in self._order]
        if self.ipc is None:
            return local
        roster = {entry.cfg.char_name.casefold(): i for i, entry in enumerate(self.setup.bots)}
        known = {state.name.casefold(): (state.name, state.role) for state in self.ipc.active()}
        # Registered local bots stay addressable between IPC updates.
        known.update((name.casefold(), (name, role)) for name, role in local)
        return sorted(known.values(), key=lambda bot: (roster.get(bot[0].casefold(), len(roster)), bot[0]))

    def publish(self, companion) -> None:
        if self.ipc is None:
            return
        world = companion.client.world
        name = companion.char_name
        buffs = {}
        if world.entered and not world.me.is_dead and companion.config.auto_buff:
            if getattr(companion.mode, "value", None) not in {"stop", "rest"}:
                buffs = {
                    spec.id: (world.skills[spec.id].level, spec.priority)
                    for spec in companion.config.buffs if spec.auto and usable_support_skill(world, spec)
                }
        me = world.me
        leader_id = world.party_leader_id if world.in_party else 0
        alive = world.entered and not me.is_dead and getattr(companion.client, "connected", True)
        point = (me.x, me.y, me.z)
        self.ipc.presences[name] = Presence(
            name, self._roles.get(name, ""), leader_id, alive, world.leader_target_id,
            world.leader_target_updated_at, buffs, time.monotonic(),
            leader_position=point if alive and leader_id and leader_id == me.object_id and any(point) else None,
        )

    def bot_leader_position(self, companion) -> tuple[int, int, int] | None:
        """Read the current position of a connected leader from this party."""
        world = companion.client.world
        leader = world.party_leader()
        if not world.in_party or leader is None:
            return None
        if self.ipc is not None:
            for state in self.ipc.active():
                if (
                    state.alive and state.leader_id == leader.object_id
                    and state.name.casefold() == leader.name.casefold() and state.leader_position is not None
                ):
                    return state.leader_position
            return None
        if (bot := self._bots.get(leader.name)) is None:
            return None
        source = bot.client.world
        me = source.me
        if (
            not source.entered or not getattr(bot.client, "connected", True) or me.is_dead
            or not source.in_party or source.party_leader_id != me.object_id
            or me.object_id != leader.object_id or world.me.object_id not in source.party
        ):
            return None
        point = (me.x, me.y, me.z)
        return point if any(point) else None

    def handles_party_chat(self, name: str) -> bool:
        return self.ipc is not None or not self._reply_bot or self._reply_bot == name

    def invite_candidates(self, companion) -> list[str]:
        world = companion.client.world
        leader = self.leader.strip().casefold()
        me = world.me
        if not leader or me.name.casefold() != leader or (world.in_party and world.party_leader_id != me.object_id):
            return []
        members = {member.name.casefold() for member in world.party.values()}
        if self.ipc is not None:
            candidates = [row.name for row in self.ipc.active() if row.alive and not row.leader_id]
        else:
            candidates = [
                name for name, bot in self._bots.items()
                if bot.client.world.entered and not bot.client.world.me.is_dead and not bot.client.world.in_party
            ]
        return [name for name in candidates if name.casefold() != leader and name.casefold() not in members]

    def get(self, name: str):
        return self._bots.get(name)

    def _rebuild_owners(self) -> None:
        """Кандидаты в порядке настройки, роли и регистрации."""
        candidates: dict[int, list[tuple[int, int, int, str]]] = {}
        for i, name in enumerate(self._order):
            bot = self._bots[name]
            role_bonus = 1 if self._roles.get(name) == "buffer" else 0
            for buff in bot.config.buffs:
                pri = buff.priority
                # party-wide чуть важнее — этот бот бафнет всех одним кастом
                if str(getattr(buff, "target", "ONE")).upper() == "PARTY":
                    pri += 5
                candidates.setdefault(buff.id, []).append((pri, role_bonus, -i, name))
        self._buff_candidates = {
            sid: list(dict.fromkeys(row[3] for row in sorted(rows, reverse=True)))
            for sid, rows in candidates.items()
        }

    # --- формация ---
    def offset_for(self, companion) -> tuple[int, int]:
        index = companion.config.formation_slot
        active_slots = (bot.config.formation_slot + 1 for bot in self._bots.values())
        n = max(len(self.setup.bots), max(active_slots, default=1))
        spacing = max(1, int(self.formation.spacing or 80))
        behind = max(0, int(self.formation.behind or 40))
        mid = (n - 1) / 2.0
        dx = int(round((index - mid) * spacing))
        # индивидуальный spawn_offset добавляется только при подготовке; в движении — слот формации
        return dx, -behind

    def formation_target(self, companion, leader: PartyMember) -> tuple[int, int, int]:
        world = companion.client.world
        me = world.me
        actor = world.players.get(leader.object_id)
        direction = actor.movement_direction if actor else None
        fx, fy = direction or (0.0, 1.0)
        lateral, back = self.offset_for(companion)
        x = leader.x + back * fx + lateral * fy
        y = leader.y + back * fy - lateral * fx

        spacing = max(1, self.formation.spacing or 80)
        clearance = min(-back, spacing / 2)
        dx, dy = x - me.x, y - me.y
        length_sq = dx * dx + dy * dy
        if length_sq and clearance:
            t = ((leader.x - me.x) * dx + (leader.y - me.y) * dy) / length_sq
            if 0 < t < 1 and math.hypot(me.x + t * dx - leader.x, me.y + t * dy - leader.y) < clearance:
                side = -1 if lateral < 0 else 1
                current = (me.x - leader.x) * fy - (me.y - leader.y) * fx
                turn = side * (max(abs(lateral), -back) + spacing) - current
                return round(me.x + turn * fy), round(me.y - turn * fx), me.z
        return round(x), round(y), leader.z

    # --- бафы / хил / ассист ---
    def owns_buff(self, companion, skill_id: int) -> bool:
        if self.ipc is not None:
            leader_id = companion.client.world.party_leader_id
            candidates = [
                state for state in self.ipc.active() if state.leader_id == leader_id and skill_id in state.buffs
            ]
            owner = max(
                candidates,
                key=lambda state: (*state.buffs[skill_id], state.role == "buffer", state.name),
                default=None,
            )
            return owner is None or owner.name == companion.char_name
        candidates = self._buff_candidates.get(skill_id)
        if not candidates:
            return True
        learned = []
        for name in candidates:
            bot = self._bots[name]
            world = bot.client.world
            if not world.entered or world.me.is_dead or not bot.config.auto_buff:
                continue
            if getattr(bot.mode, "value", None) in {"stop", "rest"}:
                continue
            if any(spec.id == skill_id and spec.auto and usable_support_skill(world, spec) for spec in bot.config.buffs):
                learned.append((world.skills[skill_id].level, name))
        owner = max(learned, key=lambda row: row[0])[1] if learned else candidates[0]
        return owner == companion.char_name

    def _purge(self, table: dict, now: float) -> None:
        dead = [k for k, r in table.items() if r.until <= now]
        for k in dead:
            table.pop(k, None)

    def may_buff(
        self, companion, skill_id: int, target_id: int, *, party_wide: bool = False, force: bool = False,
    ) -> bool:
        if not force and not self.owns_buff(companion, skill_id):
            return False
        now = time.monotonic()
        key = (skill_id, 0 if party_wide else target_id)
        name = getattr(companion, "char_name", "")
        with self._cast_lock:
            self._purge(self._buff_lock, now)
            if key in self._buff_lock:
                return False
            self._buff_lock[key] = Reservation(bot=name, until=now + RESERVE_SEC, reason="buff")
        return True

    def confirm_buff(
        self, companion, skill_id: int, target_id: int, duration_ms: int, *,
        party_wide: bool = False, recipients: Collection[int] | None = None, hit_time_ms: int = 0,
    ) -> None:
        now = time.monotonic()
        key = (skill_id, 0 if party_wide else target_id)
        name = companion.char_name
        with self._cast_lock:
            previous = self._buff_lock.get(key)
            if previous is not None and previous.bot != name:
                return
            self._buff_lock[key] = Reservation(
                bot=name,
                until=now + max(hit_time_ms / 1000.0 + 0.5, 2.0),
                reason="buff_done",
            )
        # отметить баф у всех ботов, чтобы они не дублировали
        targets = recipients if recipients is not None else [target_id]
        for other in self._bots.values():
            world = other.client.world
            for oid in targets:
                if oid == world.me.object_id or oid in world.party:
                    world.mark_buff(oid, skill_id, duration_ms, now=now)

    def release_buff(self, companion, skill_id: int, target_id: int, *, party_wide: bool = False) -> None:
        key = (skill_id, 0 if party_wide else target_id)
        with self._cast_lock:
            got = self._buff_lock.get(key)
            if got and got.bot == companion.char_name:
                self._buff_lock.pop(key, None)

    def may_heal(
        self, companion, target_id: int, hp_percent: float, *, force: bool = False,
    ) -> bool:
        return self.reserve_heals(companion, {target_id: hp_percent}, force=force)

    def reserve_heals(self, companion, targets: dict[int, float], *, force: bool = False) -> bool:
        now = time.monotonic()
        name = getattr(companion, "char_name", "")
        healers = {n for n, role in self.bots_and_roles() if role == "healer"}
        crit = float(getattr(companion.config, "critical_hp_percent", 25) or 25)
        if not targets or (healers and name not in healers and not (min(targets.values()) <= crit or force)):
            return False
        with self._cast_lock:
            self._purge(self._heal_lock, now)
            if any(oid in self._heal_lock for oid in targets):
                return False
            for oid in targets:
                self._heal_lock[oid] = Reservation(bot=name, until=now + RESERVE_SEC, reason="heal")
        return True

    def confirm_heal(self, companion, target_id: int, hit_time_ms: int) -> None:
        now = time.monotonic()
        name = companion.char_name
        with self._cast_lock:
            previous = self._heal_lock.get(target_id)
            if previous is None or previous.bot == name:
                self._heal_lock[target_id] = Reservation(
                    bot=name, until=now + max(hit_time_ms / 1000.0 + 0.5, 2.0), reason="heal_done",
                )

    def release_heal(self, companion, target_id: int) -> None:
        with self._cast_lock:
            got = self._heal_lock.get(target_id)
            if got and got.bot == companion.char_name:
                self._heal_lock.pop(target_id, None)

    def claim_loot(self, companion, object_id: int) -> bool:
        world = companion.client.world
        if not world.in_party or object_id not in world.items:
            return False
        now = time.monotonic()
        with self._cast_lock:
            self._purge(self._loot_lock, now)
            if object_id in self._loot_lock:
                return False
            self._loot_lock[object_id] = Reservation(companion.char_name, now + PICKUP_WAIT_SECONDS, "loot")
        return True

    def quest_assist(self, companion) -> tuple[int, int] | None:
        world = companion.client.world
        if not world.in_party:
            return None
        for owner in self._bots.values():
            if owner is companion or (quest := getattr(owner, "quest", None)) is None or not quest.busy:
                continue
            source = owner.client.world
            owner_id = source.me.object_id
            target_id = quest.assist_target
            if (
                not source.in_party or owner_id not in world.party or world.me.object_id not in source.party
                or source.me.is_dead
            ):
                continue
            if (
                target_id in source.own_npc_hits and (npc := quest.combat.live(target_id)) is not None
                and npc.npc_id % 1_000_000 in quest.protected_mob_ids
            ):
                return owner_id, target_id
            escort = quest.escort_target
            if escort and not self.quest_controls_target(escort, excluding=owner):
                combat = companion.quest.combat
                radius = min(companion.hunt.radius, PARTY_COMBAT_LEASH)
                with combat.assist_quest_target(escort):
                    extra = combat.live(escort)
                if extra is not None and max(world.me.distance_to(extra), source.me.distance_to(extra)) <= radius:
                    return owner_id, escort
            if quest.escort_mob_ids:
                combat = companion.quest.combat
                radius = min(companion.hunt.radius, PARTY_COMBAT_LEASH)
                with combat.allow_quest_targets(quest.escort_mob_ids):
                    escorts = [
                        mob for mob in combat.aggressors(radius=radius)
                        if mob.npc_id % 1_000_000 in quest.escort_mob_ids
                        and source.me.distance_to(mob) <= radius
                        and not self.quest_controls_target(mob.object_id)
                    ]
                if escorts:
                    nearest = min(escorts, key=lambda mob: (world.me.distance_to(mob), mob.object_id))
                    return owner_id, nearest.object_id
        return None

    def quest_controls_target(self, object_id: int, *, excluding=None) -> bool:
        for bot in self._bots.values():
            if bot is excluding:
                continue
            quest = getattr(bot, "quest", None)
            if quest is not None and quest.busy:
                npc = quest.combat.live(object_id)
                if npc is not None:
                    npc_id = npc.npc_id % 1_000_000
                    if npc_id in quest.protected_mob_ids and npc_id not in quest.escort_mob_ids:
                        return True
        return False

    def assist_target(self, companion) -> int:
        """Общая цель ассиста — цель лидера, видимая любым ботом пати."""
        world = companion.client.world
        allow_raids = companion.hunt.allow_raid_bosses
        if self.ipc is not None and world.in_party:
            latest = max(
                (state for state in self.ipc.active() if state.leader_id == world.party_leader_id),
                key=lambda state: state.target_updated_at,
                default=None,
            )
            target = (
                latest.leader_target_id if latest and latest.target_updated_at > world.leader_target_updated_at
                else world.leader_target_id
            )
            if world.combat_mob(target, allow_raids=allow_raids) and not self.quest_controls_target(target):
                return target
            return self._party_defense_target(companion)
        for bot in self._bots.values():
            source = bot.client.world
            tid = source.leader_target_id
            if (
                source.party_leader_id == world.party_leader_id
                and source.in_party and world.in_party and world.combat_mob(tid, allow_raids=allow_raids) is not None
                and not self.quest_controls_target(tid)
            ):
                return tid
        return self._party_defense_target(companion)

    def _party_defense_target(self, companion) -> int:
        """Defend party members when the leader has no usable attack target."""
        world = companion.client.world
        quest = getattr(companion, "quest", None)
        if not world.in_party or world.me.is_dead or quest is None:
            return 0
        radius = min(companion.hunt.radius, PARTY_COMBAT_LEASH)
        anchor = self.bot_leader_position(companion) or world.party_leader_position()
        threats = [
            mob for mob in quest.combat.aggressors(radius=radius)
            if not self.quest_controls_target(mob.object_id)
            and (anchor is None or mob.distance_to(anchor) <= radius)
        ]
        mob = min(threats, key=lambda actor: (
            actor.object_id != quest.combat.target_id, world.me.distance_to(actor), actor.object_id,
        ), default=None)
        return mob.object_id if mob else 0

    # --- чат ---
    def note_chat(self, speaker: str, text: str, say_type: int) -> None:
        self._chat_log.append({"name": speaker, "text": text, "type": say_type, "party": say_type == 3, "local": False})
        self._chat_log = self._chat_log[-60:]

    async def handle_party_text(self, speaker: str, text: str, *, source: str = "party_chat") -> str | None:
        """Разобрать команду и раздать нужным ботам. Возвращает сводный ответ или None, если повтор."""
        now = time.monotonic()
        key = (speaker.lower(), text.strip())
        prev = self._seen_chat.get(key)
        if prev is not None and now - prev < 4.0:
            return None
        self._seen_chat[key] = now
        if len(self._seen_chat) > 80:
            cutoff = now - 30
            self._seen_chat = {k: v for k, v in self._seen_chat.items() if v >= cutoff}
        self.note_chat(speaker, text, 3)

        nlu_bot = next(iter(self._bots.values()), None)
        nlu = nlu_bot.nlu if nlu_bot is not None else None
        directed = await understand_directed_configured(text, self.bot_names(), nlu, source=source)
        return self.dispatch(directed)

    def dispatch(self, directed: Directed) -> str:
        names = recipients(directed, self.bots_and_roles())
        speaker = names[0] if names else next(iter(self.bot_names()), "")
        self_speaks = self.ipc is None or speaker in self._bots
        if directed.unknown or not directed.commands:
            reply = directed.reply or "Не понял."
            self._last_reply = reply
            return reply if self_speaks else ""
        parts: list[tuple[str, str]] = []
        for name in names:
            bot = self._bots.get(name)
            if bot is None:
                continue
            commands = [replace(cmd, slots=cmd.slots.copy()) for cmd in directed.commands]
            for command in commands:
                bot.handle(command)
            parts.append((name, format_reply(commands)))
        if not self_speaks:
            return ""
        if len(parts) == 1 and self.ipc is not None and len(names) > 1:
            reply = f"Все: {parts[0][1]}"
        elif not parts:
            reply = "Нет такого бота."
        elif len(parts) == 1:
            reply = parts[0][1]
        elif len({p[1] for p in parts}) == 1:
            reply = f"Все: {parts[0][1]}"
        else:
            reply = " ".join(f"{n}: {t}" for n, t in parts)
        self._last_reply = reply
        LOGGER.info("dispatch", extra={"to": [n for n, _ in parts], "reply": reply, "text": directed.text})
        return reply

    async def say_summary(self, reply: str) -> None:
        if not reply:
            return
        bot = self._bots.get(self._reply_bot) or (next(iter(self._bots.values())) if self._bots else None)
        if bot is None:
            return
        try:
            if bot.client.world.in_party:
                await bot.client.say_party(reply)
        except Exception:
            LOGGER.debug("say_summary_failed", exc_info=True)

    @property
    def last_reply(self) -> str:
        return self._last_reply

    def chat_lines(self) -> list[dict]:
        return list(self._chat_log)
