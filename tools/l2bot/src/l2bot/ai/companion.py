"""Компаньон: принять пати, следовать за лидером, баф/хил, ассист, команды чата."""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Awaitable
from dataclasses import replace
from enum import Enum
from math import dist

from l2bot.commands.intents import Command, Intent
from l2bot.ai.craft import COMBAT_STANCE_SECONDS, craft_item
from l2bot.ai.coordinator import PARTY_COMBAT_LEASH as FOLLOW_COMBAT_LEASH
from l2bot.ai.learner import LONG_ROUTE_DISTANCE, LearnController, is_learn_yes
from l2bot.ai.loot import LootPickup
from l2bot.ai.shopper import ShopController, is_shop_command
from l2bot.ai.support import HealAction, healing_queue, recovery_queue, stronger_buff_active, usable_support_skill
from l2bot.ai.quester import QuestController
from l2bot.ai.zone_guide import ZoneGuide, travel_to_point
from l2bot.ai.chat_say import say_chat
from l2bot.commands.nlu import format_reply, understand_configured, unknown_reply
from l2bot.config.loader import HuntConfig, NluConfig, PartyConfig, SkillSpec
from l2bot.data.protected_areas import protected_entry
from l2bot.events import EventKind
from l2bot.macros import MacroRunner
from l2bot.plugins import PluginRuntime, Scalar, load_rules
from l2bot.protocol.game import GameClient
from l2bot.protocol import opcodes as op
from l2bot.world.state import PartyMember

DEFAULT_ATTACK_SKILLS = (
    SkillSpec(id=1177, reuse_ms=4000),  # Wind Strike
    SkillSpec(id=1184, reuse_ms=4000),  # Ice Bolt
    SkillSpec(id=1175, reuse_ms=4000),
    SkillSpec(id=1147, reuse_ms=4000),
    SkillSpec(id=3, reuse_ms=4000),     # Power Strike
    SkillSpec(id=16, reuse_ms=4000),
    SkillSpec(id=56, reuse_ms=4000),
)

LOGGER = logging.getLogger("l2bot.companion")
CRAFT_WAIT_SECONDS = 120.0
DISTANT_LEADER = 8000  # Для дальнего перехода используем маршруты и врата.
FOLLOW_STALL_SECONDS = 4.0
FOLLOW_PROGRESS_DISTANCE = 40


class Mode(Enum):
    FOLLOW = "follow"
    STAY = "stay"
    ASSIST = "assist"
    REST = "rest"
    STOP = "stop"


class PartyConnectionLost(ConnectionError):
    pass


class Companion:
    def __init__(self, client: GameClient, config: PartyConfig, nlu: NluConfig | None = None, *, hunt: HuntConfig | None = None, start_mode: str = "fresh") -> None:
        self.client = client
        self.config = config
        self.nlu = nlu or NluConfig()
        self.mode = Mode(config.default_mode) if config.default_mode in {m.value for m in Mode} else Mode.FOLLOW
        self.follow_mode = (config.follow_mode or "free").strip().lower()
        if self.follow_mode not in {"free", "target"}:
            self.follow_mode = "free"
        self._running = False
        self._force_buff = False
        self._force_heal = False
        self._skill_next: dict[int, float] = {}
        self._last_follow = 0.0
        self._leader_approach: tuple[tuple[int, int, int], float, float] | None = None
        self._last_validate = 0.0
        self._busy_until = 0.0
        self._seen_chat = 0
        self._last_invite_at: dict[str, float] = {}
        self._party_invite_next = 0.0
        self._invite_lock = asyncio.Lock()
        self._native_follow_active = False
        self._force_buff_done: set[tuple[int, int]] = set()
        self.coordinator = None
        self.char_name = ""
        self.hunt = hunt or HuntConfig()
        self.start_mode = (start_mode or "fresh").strip().lower() or "fresh"
        self._force_learn = False
        self._pending_learn = False
        self._learning = False
        self.learn = LearnController(client, config)
        self.shop = ShopController(client, config)
        self.learn.shop = self.shop
        self.quest = QuestController(client, config)
        self.quest.has_assist_peer = self._has_quest_assist_peer
        self.quest.combat.hunt = self.hunt
        self.loot = LootPickup(self.hunt)
        self.zones = ZoneGuide(client, config, hunt=self.hunt, combat=self.quest.combat, loot=self.loot)
        self._last_level = 0
        self._home: tuple[int, int, int] | None = None
        self._last_attack = 0.0
        self._returning_to_party = False
        self._regroup_retry_at = 0.0
        self._craft_request: int | None = None
        self._craft_deadline = 0.0
        self._craft_wait_said = False
        self._stand_requested = False
        self.macros = MacroRunner(config.macros)
        self.plugins = PluginRuntime(client.world.event_bus, load_rules(config.plugins), self._plugin_snapshot)
        client.add_listener(self._on_packet)

    def handle(self, command: Command) -> str:
        """Единая точка входа для команд (чат, позже NLU/API)."""
        if command.intent == Intent.FOLLOW:
            self.mode = Mode.FOLLOW
        elif command.intent == Intent.FOLLOW_TARGET:
            self.follow_mode = "target"
            self.mode = Mode.FOLLOW
            self._native_follow_active = False
        elif command.intent == Intent.FOLLOW_FREE:
            self.follow_mode = "free"
            self.mode = Mode.FOLLOW
            self._native_follow_active = False
        elif command.intent == Intent.STAY:
            self.mode = Mode.STAY
            self._native_follow_active = False
        elif command.intent == Intent.ASSIST:
            self.mode = Mode.ASSIST
            self._native_follow_active = False
        elif command.intent == Intent.REST:
            self.mode = Mode.REST
            self._native_follow_active = False
        elif command.intent == Intent.STAND:
            if self.mode in {Mode.REST, Mode.STOP}:
                self.mode = Mode.STAY
            self._stand_requested = True
        elif command.intent == Intent.STOP:
            self.mode = Mode.STOP
            self._native_follow_active = False
            self._craft_request = None
            self._stand_requested = False
            waiting = self.macros.cancel()
            if waiting == Intent.BUFF:
                self._force_buff = False
            elif waiting == Intent.HEAL:
                self._force_heal = False
            self.plugins.clear()
        elif command.intent == Intent.RUN_MACRO:
            name = command.slots.get("name")
            if self.macros.active:
                command.slots["say"] = "A macro is in progress." if command.lang == "en" else "Макрос уже выполняется."
            elif not isinstance(name, str) or not self.macros.start(name):
                command.slots["say"] = "Macro not found." if command.lang == "en" else "Макрос не найден."
            elif self.mode == Mode.STOP:
                self.mode = Mode.STAY
        elif command.intent == Intent.BUFF:
            self._force_buff = True
            self._force_buff_done = set()
        elif command.intent == Intent.HEAL:
            self._force_heal = True
        elif command.intent == Intent.STANCE:
            skill_id = command.slots.get("skill_id")
            enabled = command.slots.get("enabled")
            if type(skill_id) is not int or type(enabled) is not bool or not self.quest.combat.request_stance(skill_id, enabled):
                command.slots["say"] = "Такая стойка недоступна."
        elif command.intent == Intent.LEARN:
            self._force_learn = True
            self.learn.request_now()
        elif command.intent == Intent.SHOP:
            self.shop.request_now()
        elif command.intent == Intent.CRAFT:
            recipe_id = command.slots.get("recipe_id")
            if type(recipe_id) is not int or not 0 < recipe_id < 1 << 31:
                command.slots["say"] = "Укажите ID рецепта."
            elif self._craft_request is not None:
                command.slots["say"] = "Крафт уже запрошен."
            else:
                self._craft_request = recipe_id
                self._craft_deadline = time.monotonic() + CRAFT_WAIT_SECONDS
                self._craft_wait_said = False
        elif command.intent in {Intent.PET_SUMMON, Intent.PET_DISMISS}:
            if self.hunt.pet.enabled:
                self.quest.combat.pet.request(summon=command.intent == Intent.PET_SUMMON)
            else:
                command.slots["say"] = "Включите управление питомцем в hunt.pet."
        elif command.intent == Intent.WHERE_TO_HUNT:
            command.slots["say"] = self.zones.advice_text()
        elif command.intent == Intent.QUEST:
            command.slots["say"] = self.quest.progress_text()
        elif command.intent == Intent.QUEST_GO:
            self.quest.request_now()
            command.slots["say"] = "Иду на квест на профессию, как будет безопасно."
        confirm = command.confirmation()
        if command.source in {"party_chat", "nlu"}:
            self.client.world.event_bus.emit(EventKind.CHAT_COMMAND, intent=command.intent.value, mode=self.mode.value)
        LOGGER.info(
            "command",
            extra={
                "intent": command.intent.value,
                "mode": self.mode.value,
                "follow_mode": self.follow_mode,
                "src": command.source,
            },
        )
        return confirm

    async def run(self, *, max_seconds: float | None = None) -> None:
        self._running = True
        started = time.monotonic()
        LOGGER.info(
            "companion_start",
            extra={
                "leader": self.config.leader,
                "mode": self.mode.value,
                "follow": self.config.follow_distance,
                "follow_mode": self.follow_mode,
            },
        )
        try:
            while self._running:
                if max_seconds is not None and (time.monotonic() - started) >= max_seconds:
                    LOGGER.info("companion_timeout")
                    break
                if self.client.world.entered and not getattr(self.client, "connected", True):
                    raise PartyConnectionLost("Соединение с игровым сервером закрыто.")
                try:
                    await self._tick()
                except Exception:
                    LOGGER.exception("companion_tick_failed")
                await asyncio.sleep(0.25)
        finally:
            self._running = False

    def stop(self) -> None:
        self._running = False

    async def _tick(self) -> None:
        world = self.client.world
        world.poll_combat_event()
        await self._accept_invite()
        await self._invite_missing_party()
        await self._drain_chat()
        now = time.monotonic()
        # во время квеста/учёбы не шлём ValidatePosition: координаты клиента часто отстают,
        # и сервер срывает ходьбу (action_failed).
        if (now - self._last_validate >= 2.0 and world.entered
                and not (self.learn.busy or self.quest.busy or self.quest.combat.casting)):
            await self.client.validate_position()
            self._last_validate = now
        if world.entered and self._home is None and world.me.object_id:
            self._home = (world.me.x, world.me.y, world.me.z)
            self._last_level = world.me.level or 1
        if world.entered and world.me.level and self._last_level and world.me.level > self._last_level:
            LOGGER.info("level_up", extra={"from": self._last_level, "to": world.me.level})
            self._last_level = world.me.level
            try:
                await self.client.request_skill_list()
            except Exception:
                LOGGER.debug("skill_list_refresh_failed", exc_info=True)
            # обучение откладывается: планировщик сам спросит / дождётся безопасного окна
        elif world.entered and world.me.level and not self._last_level:
            self._last_level = world.me.level
        if world.me.object_id and world.in_combat(world.me.object_id, 8.0):
            self.learn.on_attacked()
            self.quest.on_attacked()
        self._learning = self.learn.busy or self.quest.busy
        if not self._learning and self.mode != Mode.STOP and await self.quest.combat.pause_in_protected_area():
            await self._pause_follow()
            return
        if not self._learning and self.mode != Mode.STOP and await self.quest.combat.avoid_players():
            return
        if self.quest.combat.casting and not self.quest.busy:
            return
        if world.me.is_dead and not world.in_party and self._uses_zone_hunt():
            self.zones.note_death()
        if world.me.is_dead and not self.quest.wants_go() and not self._learning:
            if self.mode != Mode.STOP:
                result = await self.quest.recovery.attempt(self.hunt.restart_at, lambda message: say_chat(self.client, message))
                if result is not None:
                    await say_chat(self.client, result.report())
                    self.quest.restock_after_death = True
                    self._returning_to_party = False
            return
        if self.quest.restock_after_death:
            # Закупка подчиняется собственному режиму и уже полученному согласию.
            restocked = self.shop.wants_go() and await self.learn.tick(recovering=True)
            self.quest.restock_after_death = False
            if not self.quest.wants_go():
                self._begin_regroup()
            if restocked:
                return
        if not self._learning and not self.quest.wants_go() and await self.quest.combat.pet_tick(paused=self.mode == Mode.STOP):
            return
        if not self._learning and await self._regroup():
            return
        if self._craft_request is not None and not self._learning and not self.quest.wants_go():
            world = self.client.world
            # после боя сервер ещё ~15 с держит боевую стойку: ждём окно, а не отказываем
            busy = world.in_combat(world.me.object_id, window=COMBAT_STANCE_SECONDS) or self.quest.combat.is_fighting()
            if busy and time.monotonic() < self._craft_deadline:
                if not self._craft_wait_said:
                    self._craft_wait_said = True
                    await say_chat(self.client, "Скрафчу, когда закончится бой.")
            else:
                recipe_id, self._craft_request = self._craft_request, None
                _, report = await craft_item(self.client, recipe_id, self.quest.combat.is_fighting)
                await say_chat(self.client, report)
                return
        if self.quest.wants_go() or self.quest.busy:
            if await self.quest.tick():
                if not self.quest.wants_go():
                    self._begin_regroup()
                return
            # Пауза перед квестом оставляет бой с напавшим мобом, но не запускает охоту или закупки.
            if not world.me.is_dead and self.mode not in {Mode.REST, Mode.STOP}:
                if world.sitting and self.quest.combat.aggressors():
                    await self.client.stand()
                    await self.quest.combat.sleep(0.2)
                if world.in_party or not await self._solo_escape():
                    await self._defend_self()
            return
        if await self.learn.tick():
            self._force_learn = False
            self._pending_learn = False
            self._begin_regroup()
            return
        self._force_learn = False
        if await self.quest.tick():
            if not self.quest.wants_go():
                self._begin_regroup()
            return
        if self.mode == Mode.STOP:
            return
        if world.me.is_dead:
            return
        if self.macros.active:
            self._advance_macro()
        if self._stand_requested:
            if world.sitting:
                await self.client.stand()
            self._stand_requested = False
            return
        if not self.macros.active and await self._plugin_tick():
            return
        if self.mode == Mode.REST:
            if not world.sitting:
                await self.client.sit()
            return
        if world.sitting and not world.in_party and self.quest.combat.aggressors(radius=900):
            # сидя на отдыхе (мало MP) воин минуту получал удары паука и погиб — встаём и отвечаем
            await self.client.stand()
            await asyncio.sleep(0.2)
        if world.sitting and self._uses_zone_hunt():
            await self._solo_hunt()
            return
        if world.sitting and self.mode == Mode.STAY and await self.quest.combat.regenerate(self.hunt):
            return
        if world.sitting:
            await self.client.stand()
            await asyncio.sleep(0.2)

        now = time.monotonic()
        if now < self._busy_until:
            return

        if not world.in_party and await self._solo_escape():
            return
        if not world.in_party and await self._defend_self():
            return
        if await self._support_tick():
            return
        if await self.quest.combat.maintain_stance(automatic=False):
            return
        if await self._assist_quest():
            return
        if world.in_party and self.mode in {Mode.FOLLOW, Mode.ASSIST}:
            if await self.quest.combat.sweep_corpse():
                return
            claim = None if self.coordinator is None else lambda oid: self.coordinator.claim_loot(self, oid)
            if await self.loot.tick(self.quest.combat, claim):
                return
        waiting_learn = bool(
            not self.learn.busy
            and not self.quest.busy
            and (
                (self.learn.mode() != "off" and self.learn.plan and self.learn.plan.ready)
                or (getattr(self, "shop", None) and self.shop.has_needs())
                or self.quest.wants_ask()
                or self.quest.wants_go()
            )
        )
        if self.mode == Mode.FOLLOW:
            await self._follow_leader()
            if self.config.auto_assist and not waiting_learn:
                await self._assist()
        elif self.mode == Mode.ASSIST:
            # в ассисте не используем привязку: повторный Action на лидера сбивает цель
            await self._follow_leader_free()

        if self.mode == Mode.ASSIST and not waiting_learn:
            await self._assist()
        if self.mode == Mode.STAY and world.in_party:
            await self.quest.combat.regenerate(self.hunt)

        if self._uses_zone_hunt():
            await self._solo_hunt()

    def _uses_zone_hunt(self) -> bool:
        return bool(
            getattr(self.config, "solo_level", True)
            and not self.client.world.in_party
            and self.mode in {Mode.FOLLOW, Mode.ASSIST}
            and not self._learning
        )

    def _begin_regroup(self) -> None:
        world = self.client.world
        self._returning_to_party = world.in_party and world.party_leader_id != world.me.object_id
        self._regroup_retry_at = 0.0

    def _regroup_if_stalled(self, leader: PartyMember, now: float) -> bool:
        world = self.client.world
        me = world.me
        if (
            not world.in_party or leader.object_id != world.party_leader_id
            or getattr(self.client, "terrain", None) is None
            or me.distance_to(leader) <= max(400, self.config.follow_distance * 2)
            or self.quest.combat.is_fighting()
        ):
            self._leader_approach = None
            return False
        if self._leader_approach is not None:
            origin, started, last_attempt = self._leader_approach
            if now - last_attempt < FOLLOW_STALL_SECONDS and me.distance_to(origin) < FOLLOW_PROGRESS_DISTANCE:
                if now - started >= FOLLOW_STALL_SECONDS:
                    self._leader_approach = None
                    self._begin_regroup()
                    LOGGER.info("party_regroup_stalled", extra={"leader": leader.name, "at": origin})
                    return True
                self._leader_approach = (origin, started, now)
                return False
        self._leader_approach = ((me.x, me.y, me.z), now, now)
        return False

    async def _regroup(self) -> bool:
        world = self.client.world
        if not world.in_party or world.me.is_dead or self.mode not in {Mode.FOLLOW, Mode.ASSIST}:
            self._returning_to_party = False
            return False
        coordinator = self.coordinator
        current = coordinator.bot_leader_position(self) if coordinator is not None else None
        distant = current is not None and world.me.distance_to(current) > DISTANT_LEADER
        if not self._returning_to_party:
            if not distant:
                return False
            self._begin_regroup()
            LOGGER.info("party_regroup", extra={"leader": world.party_leader_id, "destination": current})
        goal = current or world.party_leader_position()
        if goal is None:
            self._returning_to_party = False
            return False
        if world.leader_in_pvp():
            await self._pause_follow()
            return True
        arrival = max(400, self.config.follow_distance * 2)
        goal_distance = world.me.distance_to(goal)
        if goal_distance <= arrival:
            self._returning_to_party = False
            if not world.in_combat(world.party_leader_id):
                return False
            if not await self._support_tick() and (self.mode == Mode.ASSIST or self.config.auto_assist):
                await self._assist()
            return True
        combat = self.quest.combat
        if combat.is_fighting():
            if (
                not await self._support_tick() and not self._support_holds_fire()
                and (threats := combat.aggressors())
            ):
                await combat.engage(threats[0], self._attack_specs(), threats=threats, single_target=True)
            return True
        if time.monotonic() < self._regroup_retry_at:
            return True

        leader_id = world.party_leader_id
        # A walking leader can move past the arrival radius while the route is being planned.
        max_drift = min(goal_distance, DISTANT_LEADER)

        def blocked() -> bool:
            if (
                not world.entered or world.me.is_dead or world.in_dangerous_zone() or combat.is_fighting()
                or not world.in_party or world.party_leader_id != leader_id
                or self.mode not in {Mode.FOLLOW, Mode.ASSIST} or world.leader_in_pvp()
            ):
                return True
            latest = coordinator.bot_leader_position(self) if current is not None else world.party_leader_position()
            return (
                latest is None
                or dist(latest, goal) > max_drift
                or world.me.distance_to(latest) <= arrival
            )

        if not blocked():
            ok, _ = await travel_to_point(self.client, *goal, blocked, stop_at=arrival)
            if not ok and not blocked():
                self._regroup_retry_at = time.monotonic() + 8.0
        return True

    async def _accept_invite(self) -> None:
        world = self.client.world
        if not self.config.auto_accept or not world.pending_invite_from:
            return
        async with self._invite_lock:
            name = world.pending_invite_from
            if not name:
                return
            revision = world.pending_invite_revision
            leader = self.config.leader.strip().lower()
            if world.in_party or (leader and name.lower() != leader):
                world.pending_invite_from = ""
                LOGGER.info("invite_ignored", extra={"from": name})
                return
            await self.client.answer_party(True)
            if revision == world.pending_invite_revision:
                world.pending_invite_from = ""
            LOGGER.info("invite_accepted", extra={"from": name})

    async def _invite_missing_party(self) -> None:
        world = self.client.world
        if self.coordinator is None or world.me.is_dead or self.mode is Mode.STOP:
            return
        for member in world.party.values():
            self._last_invite_at.pop(member.name.casefold(), None)
        now = time.monotonic()
        if now < self._party_invite_next:
            return
        for name in self.coordinator.invite_candidates(self):
            key = name.casefold()
            if now < self._last_invite_at.get(key, 0):
                continue
            await self.client.invite_party(name, loot_rule=world.party_loot)
            self._last_invite_at[key] = now + 20
            self._party_invite_next = now + 3
            return

    async def _drain_chat(self) -> None:
        chat = self.client.world.chat
        if len(chat) <= self._seen_chat:
            return
        new = chat[self._seen_chat:]
        self._seen_chat = len(chat)
        my_name = (self.client.world.me.name or self.char_name).lower()
        leader = self.config.leader.strip().lower()
        for line in new:
            if line.say_type != op.SAY_PARTY:
                continue
            if line.name.lower() == my_name:
                continue
            if leader and line.name.lower() != leader:
                continue
            if is_shop_command(line.text):
                reply = self.handle(Command(Intent.SHOP, raw=line.text))
                try:
                    await self.client.say_party(reply)
                except Exception:
                    LOGGER.debug("shop_cmd_failed", exc_info=True)
                continue
            if is_learn_yes(line.text):
                shop = getattr(self, "shop", None)
                learn_ready = bool(self.learn.mode() != "off" and self.learn.plan and self.learn.plan.ready)
                shop_needs = bool(shop is not None and shop.has_needs())
                quest_ready = bool(self.quest.wants_ask() or self.quest.needs_work())
                if learn_ready:
                    self.learn.accept_yes()
                if shop_needs:
                    shop.accept_yes()
                if quest_ready:
                    self.quest.accept_yes()
                if not learn_ready and not shop_needs and not quest_ready:
                    self.learn.accept_yes()
                    self.quest.accept_yes()
                try:
                    if quest_ready and not learn_ready and not shop_needs:
                        await self.client.say_party("Иду на квест, как будет безопасно.")
                    else:
                        await self.client.say_party("Иду, как будет безопасно.")
                except Exception:
                    LOGGER.debug("learn_yes_say_failed", exc_info=True)
                continue
            if self.coordinator is not None:
                # только один бот разбирает чат — иначе дубли ответов
                if not self.coordinator.handles_party_chat(self.char_name):
                    continue
                reply = await self.coordinator.handle_party_text(
                    line.name, line.text, source="nlu" if self.nlu.enabled else "party_chat"
                )
                if reply:
                    await self.coordinator.say_summary(reply)
                continue
            cmds = await understand_configured(
                line.text, self.nlu, source="nlu" if self.nlu.enabled else "party_chat"
            )
            if not cmds:
                await self.client.say_party(unknown_reply(line.text))
                continue
            for cmd in cmds:
                self.handle(cmd)
            await say_chat(self.client, format_reply(cmds))

    def _advance_macro(self) -> None:
        world = self.client.world
        if not world.entered or self.quest.combat.is_fighting() or world.in_dangerous_zone():
            return
        step = self.macros.advance(self._macro_step_finished)
        if step is None:
            return
        if step in {Intent.BUFF, Intent.HEAL} and self.mode == Mode.REST:
            self.handle(Command(Intent.STAND, source="macro"))
        self.handle(Command(step, source="macro"))

    def _macro_step_finished(self, step: Intent) -> bool:
        if step == Intent.REST:
            return self.client.world.sitting
        if step == Intent.STAND:
            return not self._stand_requested and not self.client.world.sitting
        if step == Intent.BUFF:
            return not self._force_buff
        if step == Intent.HEAL:
            return not self._force_heal
        return True

    def _plugin_snapshot(self) -> dict[str, Scalar]:
        world = self.client.world
        return {
            "level": world.me.level, "class_id": world.me.class_id, "mode": self.mode.value,
            "hp_percent": world.hp_percent(), "mp_percent": world.mp_percent(),
            "in_party": world.in_party, "leader_target_id": world.leader_target_id,
        }

    async def _plugin_tick(self) -> bool:
        world = self.client.world
        if not world.entered or self.quest.combat.is_fighting() or world.in_dangerous_zone():
            return False
        action = self.plugins.pop()
        if action is None:
            return False
        try:
            if action.name == "say_party" and world.in_party:
                await self.client.say_party(action.value)
            elif action.name == "set_mode":
                self.handle(Command(Intent(action.value), source="plugin"))
            elif action.name == "select_target" and world.in_party:
                oid = world.leader_target_id
                if oid != world.target_id and self.quest.combat.live(oid) is not None:
                    await self.client.action(oid, shift=True)
        except Exception:
            LOGGER.exception("plugin_action_failed", extra={"action": action.name})
        return True

    async def _follow_leader(self) -> None:
        if self.follow_mode == "target":
            await self._follow_leader_target()
        else:
            await self._follow_leader_free()

    def _sync_leader_xyz(self, leader: PartyMember) -> PartyMember:
        if self.coordinator is not None and leader.object_id == self.client.world.party_leader_id:
            if point := self.coordinator.bot_leader_position(self):
                return replace(leader, x=point[0], y=point[1], z=point[2])
        pl = self.client.world.players.get(leader.object_id)
        if pl and (pl.x or pl.y):
            leader.x, leader.y, leader.z = pl.x, pl.y, pl.z
        return leader

    async def _pause_follow(self) -> None:
        self._leader_approach = None
        world = self.client.world
        if self._native_follow_active or (world.following_oid and world.following_oid == world.party_leader_id):
            await self.client.cancel_target()
            self._native_follow_active = False
            world.following_oid = 0
        await self.quest.combat.pet.stop()

    async def _follow_leader_free(self) -> None:
        if self.client.world.leader_in_pvp():
            await self._pause_follow()
            return
        leader = self._leader_member()
        if leader is None:
            return
        me = self.client.world.me
        leader = self._sync_leader_xyz(leader)
        if not (leader.x or leader.y):
            return
        if self.coordinator is not None:
            tx, ty, tz = self.coordinator.formation_target(self, leader)
        else:
            tx, ty, tz = leader.x, leader.y, leader.z
        if protected_entry((me.x, me.y, me.z), (tx, ty, tz)) is not None:
            await self._pause_follow()
            return
        dist = me.distance_to((tx, ty, tz))
        if dist <= FOLLOW_PROGRESS_DISTANCE:
            self._leader_approach = None
            return
        if dist <= FOLLOW_COMBAT_LEASH and self.quest.combat.is_fighting():
            return
        now = time.monotonic()
        if now - self._last_follow < 0.8 or self._regroup_if_stalled(leader, now):
            return
        LOGGER.info(
            "follow_move",
            extra={"dist": int(dist), "tx": tx, "ty": ty, "tz": tz, "mode": "free"},
        )
        await self.client.move_to(tx, ty, tz)
        self._native_follow_active = False
        self.client.world.following_oid = 0
        self._last_follow = now

    async def _follow_leader_target(self) -> None:
        """Нативное следование: выбрать лидера Action, повторный Action = follow (MoveToPawn)."""
        if self.client.world.leader_in_pvp():
            await self._pause_follow()
            return
        leader = self._leader_member()
        if leader is None:
            return
        now = time.monotonic()
        world = self.client.world
        leader = self._sync_leader_xyz(leader)
        me = world.me
        if (leader.x or leader.y or leader.z) and protected_entry((me.x, me.y, me.z), (leader.x, leader.y, leader.z)):
            await self._pause_follow()
            return
        already = self._native_follow_active or world.following_oid == leader.object_id
        if already and now - self._last_follow < 2.0:
            return
        if world.target_id != leader.object_id:
            await self.client.action(leader.object_id)
            if not await self.client.wait_target(leader.object_id, timeout=1.0):
                LOGGER.info("follow_target_failed", extra={"oid": leader.object_id, "have": world.target_id})
                return
        # второй клик по уже выбранному игроку — сервер запускает tryToFollow
        await self.client.action(leader.object_id)
        self._native_follow_active = True
        self._last_follow = now
        LOGGER.info("follow_target", extra={"oid": leader.object_id, "leader": leader.name})

    async def _assist(self) -> None:
        target_id = self.client.world.leader_target_id
        if self.coordinator is not None:
            target_id = self.coordinator.assist_target(self)
        npc = self.quest.combat.live(target_id)
        if npc is None:
            return
        if self.coordinator is not None and self.coordinator.quest_controls_target(target_id):
            return
        self._native_follow_active = False
        if self._support_holds_fire():
            return
        await self.quest.combat.engage(npc, self._attack_specs(), single_target=True, spoil=True, use_pet=True)

    async def _assist_quest(self) -> bool:
        if self.coordinator is None or self.mode in {Mode.STAY, Mode.STOP, Mode.REST}:
            return False
        assignment = self.coordinator.quest_assist(self)
        if assignment is None:
            return False
        owner, target_id = assignment
        if self.config.auto_heal and await self._maybe_heal(only_target=owner):
            return True
        if not (self.config.auto_assist or self.mode == Mode.ASSIST):
            return False
        if self.coordinator.quest_assist(self) != assignment:
            return False
        combat = self.quest.combat
        with combat.assist_quest_target(target_id):
            if (mob := combat.live(target_id)) is None:
                return False
            self._native_follow_active = False
            if self._support_holds_fire():
                return False
            await combat.engage(mob, self._attack_specs(), single_target=True)
            return True

    def _has_quest_assist_peer(self) -> bool:
        if self.coordinator is None:
            return False
        world = self.client.world
        return any(
            (bot := self.coordinator.get(name)) is not None and bot is not self
            and bot.client.world.in_party and bot.client.world.me.object_id in world.party
            and world.me.object_id in bot.client.world.party and not bot.client.world.me.is_dead
            and (bot.mode == Mode.ASSIST or (bot.mode == Mode.FOLLOW and bot.config.auto_assist))
            for name in self.coordinator.bot_names()
        )

    def _buff_recipients(self, buff) -> list[int]:
        """Сначала лидер и пати, потом себя — чтобы «бафни» сразу попадало в лидера."""
        rec: list[int] = []
        seen: set[int] = set()

        def add(oid: int) -> None:
            if oid and oid not in seen:
                seen.add(oid)
                rec.append(oid)

        me = self.client.world.me.object_id
        if buff.target == "SELF":
            return [me] if buff.on_self and me else []
        if buff.on_party:
            leader = self._leader_member()
            leader_id = leader.object_id if leader else 0
            if buff.on_leader:
                add(leader_id)
            for member in self.client.world.party.values():
                if member.object_id not in {me, leader_id}:
                    add(member.object_id)
        if buff.on_self:
            add(me)
        return rec

    async def _support_tick(self) -> bool:
        world = self.client.world
        combat = self.quest.combat
        if (
            world.in_party and combat.is_fighting()
            and time.monotonic() >= max(self._busy_until, world.own_cast_until)
            and await combat.sip_potion()
        ):
            LOGGER.info("party_hp_potion", extra={"char": self.char_name, "hp": world.me.hp})
            return True
        force_heal, self._force_heal = self._force_heal, False
        if self.config.auto_heal or force_heal:
            if await self._maybe_heal():
                return True
            fighting = combat.is_fighting() or any(world.in_combat(oid) for oid in world.party)
            actions = recovery_queue(world, self.config, self._is_ready, force=force_heal, fighting=fighting)
            if await self._cast_heal_queue(actions, force=force_heal):
                return True
            if force_heal and await self._maybe_heal(force=True):
                return True
        if self._force_buff or (self.config.auto_buff and self.client.world.in_party):
            if await self._maybe_buff(force=self._force_buff):
                return True
            if self._force_buff and not self._force_buff_remaining():
                self._force_buff = False
        return False

    async def _maybe_heal(self, force: bool = False, *, only_target: int = 0) -> bool:
        if not self.config.heals:
            return False
        world = self.client.world
        queue = healing_queue(
            world, self.config, self._leader_member(), self._is_ready, force=force, only_target=only_target,
            self_under_attack=bool(self.quest.combat.aggressors()),
        )
        return await self._cast_heal_queue(queue, force=force)

    async def _cast_heal_queue(self, queue: list[HealAction], *, force: bool) -> bool:
        for action in queue:
            spec, oid = action.spec, action.target_id
            if not await self._ensure_range(oid, action.cast_range):
                if self.mode in {Mode.STAY, Mode.STOP, Mode.REST}:
                    continue
                return True
            if self.coordinator is not None and not self.coordinator.reserve_heals(self, action.recipients, force=force):
                continue
            LOGGER.info("heal_cast", extra={"skill": spec.id, "target": oid})
            confirmed = False
            try:
                confirmed = await self._cast_on(
                    oid, spec.id, hit_time_ms=spec.hit_time_ms, ctrl=False, party_wide=spec.kind == "party",
                )
                if confirmed:
                    self._arm_reuse(spec.id, spec.reuse_ms)
                    if self.coordinator is not None:
                        for target in action.recipients:
                            self.coordinator.confirm_heal(self, target, max(spec.hit_time_ms, self.client.world.own_cast_hit_time_ms))
            finally:
                if not confirmed and self.coordinator is not None:
                    for target in action.recipients:
                        self.coordinator.release_heal(self, target)
            return True
        return False

    async def _maybe_buff(self, force: bool = False) -> bool:
        world = self.client.world
        for buff in sorted(self.config.buffs, key=lambda spec: spec.priority, reverse=True):
            if not (buff.auto or force) or not self._is_ready(buff.id, buff.reuse_ms):
                continue
            stats = usable_support_skill(world, buff)
            if stats is None or stats.target not in {"ONE", "PARTY_MEMBER", "SELF", "PARTY"}:
                continue
            if self.coordinator is not None and not force and not self.coordinator.owns_buff(self, buff.id):
                continue
            party_wide = stats.target == "PARTY"
            recipients = self._eligible_buff_recipients(buff, stats)
            margin = min(self.config.buff_refresh_seconds, buff.duration_ms / 2000)
            if force:
                due = [oid for oid in recipients if (oid, buff.id) not in self._force_buff_done]
            else:
                due = [oid for oid in recipients if world.buff_expired(oid, buff.id, margin=margin)]
            if not due:
                continue
            for oid in [world.me.object_id] if party_wide else due:
                if not await self._ensure_range(oid, buff.cast_range):
                    if self.mode in {Mode.STAY, Mode.STOP, Mode.REST}:
                        continue
                    return True
                if self.coordinator is not None and not self.coordinator.may_buff(
                    self, buff.id, oid, party_wide=party_wide, force=force,
                ):
                    continue
                affected = recipients if party_wide else [oid]
                landed = False
                try:
                    landed = await self._cast_on(
                        oid, buff.id, hit_time_ms=buff.hit_time_ms, ctrl=False, party_wide=party_wide,
                    )
                    if landed:
                        for receiver in affected:
                            world.mark_buff(receiver, buff.id, buff.duration_ms)
                            if force:
                                self._force_buff_done.add((receiver, buff.id))
                        self._arm_reuse(buff.id, buff.reuse_ms)
                        if self.coordinator is not None:
                            self.coordinator.confirm_buff(
                                self, buff.id, oid, buff.duration_ms, party_wide=party_wide, recipients=affected,
                                hit_time_ms=max(buff.hit_time_ms, world.own_cast_hit_time_ms),
                            )
                    else:
                        self._arm_reuse(buff.id, 1000)
                finally:
                    if not landed and self.coordinator is not None:
                        self.coordinator.release_buff(self, buff.id, oid, party_wide=party_wide)
                return True
        return False

    def _eligible_buff_recipients(self, buff, stats) -> list[int]:
        world = self.client.world
        recipients = self._buff_recipients(buff)
        level = world.skills[buff.id].level

        def protected(oid: int) -> bool:
            return stronger_buff_active(world, oid, buff.id, level)

        if stats.target == "PARTY":
            in_range = {
                oid for oid in {world.me.object_id, *world.party}
                if not stats.radius or self._within_party_radius(oid, stats.radius)
            }
            return [] if any(protected(oid) for oid in in_range) else [oid for oid in recipients if oid in in_range]
        if stats.target == "SELF":
            recipients = [oid for oid in recipients if oid == world.me.object_id]
        return [oid for oid in recipients if not protected(oid)]

    def _within_party_radius(self, oid: int, radius: int) -> bool:
        world = self.client.world
        if oid == world.me.object_id:
            return True
        actor = world.players.get(oid)
        return bool(actor and not actor.is_dead and world.me.distance_to(actor) <= radius)

    async def _ensure_range(self, object_id: int, cast_range: int) -> bool:
        """True, если уже в радиусе. Иначе шаг к цели и False — повтор на следующем тике."""
        if object_id == self.client.world.me.object_id:
            return True
        world = self.client.world
        actor = world.players.get(object_id) or world.npcs.get(object_id)
        if actor is None and object_id in world.party:
            actor = world.party[object_id].as_actor()
        if actor is None or not (actor.x or actor.y):
            return True
        dist = world.me.distance_to(actor)
        limit = max(80, int(cast_range) - 40)
        if dist <= limit:
            return True
        if self.mode in {Mode.STAY, Mode.STOP, Mode.REST}:
            return False
        if (
            world.in_party and object_id == world.party_leader_id
            and dist > max(LONG_ROUTE_DISTANCE, self.config.follow_distance * 2)
            and getattr(self.client, "terrain", None) is not None
            and not self.quest.combat.is_fighting()
        ):
            if not self._returning_to_party:
                self._begin_regroup()
            return False
        if object_id in world.party and (leader := self._leader_member()) is not None:
            if self._regroup_if_stalled(self._sync_leader_xyz(leader), time.monotonic()):
                return False
        stay = limit / dist
        tx = int(actor.x - (actor.x - world.me.x) * stay)
        ty = int(actor.y - (actor.y - world.me.y) * stay)
        tz = int(actor.z)
        LOGGER.info("approach_target", extra={"dist": int(dist), "limit": limit, "oid": object_id})
        await self.client.move_to(tx, ty, tz)
        self._native_follow_active = False
        world.following_oid = 0
        self._busy_until = max(self._busy_until, time.monotonic() + 1.2)
        return False

    async def _select_target(self, object_id: int) -> bool:
        """Выбрать цель Action/RequestTargetCancel и дождаться подтверждения сервера."""
        world = self.client.world
        me = world.me.object_id
        if object_id == me:
            if world.target_id == me:
                return True
            if world.target_id:
                await self.client.cancel_target()
                await self.client.wait_untargeted(timeout=0.6)
            if world.target_id == me:
                return True
            await self.client.action(me)
            return await self.client.wait_target(me, timeout=1.0)
        # уже правильная цель: повторный Action запустил бы follow, а не каст
        if world.target_id == object_id:
            return True
        await self.client.action(object_id)
        return await self.client.wait_target(object_id, timeout=1.0)

    async def _cast_on(self, object_id: int, skill_id: int, hit_time_ms: int = 4000, ctrl: bool = False, party_wide: bool = False) -> bool:
        if not await self._select_target(object_id):
            LOGGER.info("cast_no_target", extra={"skill": skill_id, "wanted": object_id, "have": self.client.world.target_id})
            return False
        marker = self.client.world.own_cast_revision
        await self.client.use_skill(skill_id, ctrl=ctrl)
        landed = await self.client.wait_skill_landed(skill_id, after=marker, timeout=1.5)
        self._native_follow_active = False
        self.client.world.following_oid = 0
        if landed is None:
            LOGGER.info("cast_no_confirm", extra={"skill": skill_id, "wanted": object_id})
            self._busy_until = max(self._busy_until, time.monotonic() + 0.4)
            return False
        _, actual, _ = landed
        if actual != object_id and not party_wide:
            LOGGER.info(
                "cast_wrong_target",
                extra={"skill": skill_id, "wanted": object_id, "actual": actual},
            )
            self._busy_until = max(self._busy_until, time.monotonic() + 0.4)
            return False
        # aCis adjusts XML casting times to the character's current stats.
        duration = max(hit_time_ms, self.client.world.own_cast_hit_time_ms)
        self._busy_until = max(self._busy_until, time.monotonic() + duration / 1000.0 + 0.5)
        return True

    def _is_ready(self, skill_id: int, reuse_ms: int) -> bool:
        now = time.monotonic()
        world = self.client.world
        if (
            now < self._skill_next.get(skill_id, 0) or now < world.own_reuse_until.get(skill_id, 0)
            or now < self._busy_until or (world.own_cast_until > 0 and now < world.own_cast_until + 0.5)
        ):
            return False
        return True

    def _arm_reuse(self, skill_id: int, reuse_ms: int) -> None:
        self._skill_next[skill_id] = time.monotonic() + max(int(reuse_ms), 1000) / 1000.0

    def _force_buff_remaining(self) -> bool:
        """Есть ли ещё цели для текущей команды «бафни» (не считая кулдаун)."""
        world = self.client.world
        for buff in self.config.buffs:
            stats = usable_support_skill(world, buff)
            if stats is None or stats.target not in {"ONE", "PARTY_MEMBER", "SELF", "PARTY"}:
                continue
            for oid in self._eligible_buff_recipients(buff, stats):
                if (oid, buff.id) not in self._force_buff_done:
                    return True
        return False

    def _leader_member(self) -> PartyMember | None:
        world = self.client.world
        if world.party_leader():
            return world.party_leader()
        wanted = self.config.leader.strip().lower()
        if not wanted:
            return None
        for member in world.party.values():
            if member.name.lower() == wanted:
                return member
        # ещё не в пати — искать в players
        for pl in world.players.values():
            if pl.name.lower() == wanted:
                return PartyMember(object_id=pl.object_id, name=pl.name, x=pl.x, y=pl.y, z=pl.z)
        return None



    def _usable(self, spec) -> bool:
        """Умение должно быть в SkillList и доступно по уровню персонажа."""
        world = self.client.world
        if not world.has_skill(getattr(spec, "id", 0)):
            return False
        need = int(getattr(spec, "min_char_level", 0) or 0)
        if need and (world.me.level or 1) < need:
            return False
        return True

    def _support_holds_fire(self) -> bool:
        """Лекарь/бафер в пати не нюкает по цели лидера, если это явно не включено (party.support_nuke,
        hunt.skills или hunt.mana_policy: nuke). Его мана — на лечение и бафы."""
        if not self.client.world.in_party or self.quest.combat.profile.role not in {"healer", "buffer"}:
            return False
        explicit_skills = bool(self.hunt.skills) and not self.hunt.skills_from_preset
        return not (
            getattr(self.config, "support_nuke", False) or explicit_skills or self.hunt.mana_policy == "nuke"
        )

    def _attack_specs(self):
        specs = list(self.hunt.skills or self.quest.combat.profile.attack)
        known_ids = {s.id for s in specs}
        for spec in DEFAULT_ATTACK_SKILLS:
            if spec.id not in known_ids:
                specs.append(spec)
        return specs

    async def _solo_escape(self) -> bool:
        """В соло отступление важнее самолечения: лекарь иначе «лечится до смерти» (живой прогон Q409)."""
        combat = self.quest.combat
        if await combat.escape_tick():
            return True
        threats = combat.aggressors()
        if not threats:
            return False
        me = self.client.world.me
        return await combat.maybe_escape(min(threats, key=me.distance_to), threats)

    async def _defend_self(self) -> bool:
        """Ответить на подтверждённую атаку, пока квест или учение ждут безопасного окна."""
        if self.quest.busy or self.learn.busy:
            return False
        combat = self.quest.combat
        threats = combat.aggressors()
        if not threats:
            return False
        me = self.client.world.me
        await combat.engage(min(threats, key=me.distance_to), self._attack_specs(), threats=threats,
                            single_target=True)
        return True

    async def _solo_hunt(self) -> None:
        """В соло: дойти до рекомендованной зоны и бить только её цели. В пати не вызывается."""
        if self.client.world.in_party or self.learn.busy or self.quest.busy or self.quest.wants_go():
            return
        await self.zones.solo_tick()

    async def _try_learn(self, *, force: bool) -> bool:
        if force:
            self.learn.request_now()
        return await self.learn.tick()

    def _on_packet(self, opcode: int, _data: bytes) -> Awaitable[None] | None:
        if opcode == op.S_ASK_JOIN_PARTY:
            return self._accept_invite()
        return None
