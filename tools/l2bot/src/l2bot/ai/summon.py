"""Maintain an owned pet or servitor using the normal aCis actions."""

from __future__ import annotations

from collections.abc import Awaitable, Callable
from functools import lru_cache
import logging

from l2bot.config.loader import PetConfig
from l2bot.data.combat_stats import skill_combat_stats
from l2bot.data.datapack import xml_entry, xml_sets
from l2bot.protocol import opcodes as op
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor, PetKind, PetState

LOGGER = logging.getLogger("l2bot.ai.pet")


@lru_cache(maxsize=64)
def _item_handler(item_id: int) -> str:
    entry = xml_entry("items", item_id)
    return xml_sets(entry).get("handler", "").casefold() if entry is not None else ""


class PetController:
    def __init__(self, client: GameClient, clock: Callable[[], float]) -> None:
        self.client = client
        self.clock = clock
        self.parked = False
        self._order = ""
        self._summon_item_ready = 0.0
        self._summon_skill_ready: dict[int, float] = {}
        self._spawn_by = 0.0
        self._food_ready = 0.0
        self._given_food: tuple[int, int, int] | None = None
        self._used_food: tuple[int, int, int] | None = None
        self._attack_target: tuple[int, int] | None = None
        self._dismiss_retry = 0.0
        self._dismiss_until = 0.0
        self._dead_pet: int = 0
        self._dead_since = 0.0
        self._revive_ready = 0.0

    # aCis Pet.doDie: «воскресите питомца в течение 20 минут», потом DecayTask → deleteMe → destroyControlItem
    # (ошейник пропадает). Пока труп висит, сервер не даст призвать нового: Summon при живом/мёртвом _summon
    # отказывает. Поэтому мёртвого питомца не «перепризываем», а пробуем свиток воскрешения (6387, 737:
    # TargetCorpsePlayer принимает любой мёртвый Playable) и предупреждаем владельца.
    PET_REVIVE_SCROLLS = (6387, 737)
    PET_DECAY_SECONDS = 1200.0
    # Сервер отказывает в отзыве, пока питомец «в бою» (~15 с после последнего удара):
    # PET_CANNOT_SENT_BACK_DURING_BATTLE. Живой прогон: одна попытка сразу после боя — питомец остался.
    DISMISS_RETRY_SECONDS = 3.0
    DISMISS_GIVE_UP_SECONDS = 40.0

    @property
    def summon_pending(self) -> bool:
        return self.client.world.pet is None and self.clock() < self._spawn_by

    def request(self, *, summon: bool) -> None:
        self.parked = not summon
        self._order = "summon" if summon else "dismiss"
        self._dismiss_retry = 0.0
        self._dismiss_until = 0.0

    async def stop(self) -> bool:
        pet = self.client.world.pet
        if pet is None or pet.dead or self._attack_target is None:
            return False
        self._attack_target = None
        await self.client.pet_action(op.PET_STOP)
        return True

    async def maintain(self, config: PetConfig, summons: tuple[int, ...], *, busy: bool, paused: bool = False) -> bool:
        world = self.client.world
        if self._order:
            LOGGER.debug("pet_order", extra={"order": self._order, "busy": busy, "paused": paused,
                                             "enabled": config.enabled, "pet": bool(world.pet)})
        if not config.enabled or not world.entered or world.me.is_dead:
            return False
        if paused:
            return await self.stop()
        pet = world.pet
        if pet is not None:
            self._spawn_by = 0.0
        if pet is not None and pet.dead:
            return await self._dead_pet_tick(pet, busy=busy)
        self._dead_pet = 0
        if busy or world.in_dangerous_zone():
            return False
        now = self.clock()
        if self._order == "dismiss":
            if pet is None or pet.dead:
                self._order = ""
                return False
            if not self._dismiss_until:
                self._dismiss_until = now + self.DISMISS_GIVE_UP_SECONDS
            if now >= self._dismiss_until:
                self._order = ""
                return False
            if now < self._dismiss_retry:
                return False
            self._dismiss_retry = now + self.DISMISS_RETRY_SECONDS
            action = op.PET_DISMISS if pet.kind == PetKind.PET else op.SERVITOR_DISMISS
            self._attack_target = None
            LOGGER.info("pet_dismiss", extra={"pet": pet.object_id, "action": action})
            await self.client.pet_action(action)
            return True
        if pet is not None:
            if self._order == "summon":
                self._order = ""
            return await self._feed(pet, config, now)
        self._attack_target = None
        if now < self._spawn_by:
            return True
        manual = self._order == "summon"
        if self.parked or world.sitting or not (config.auto_summon or manual):
            return False
        if config.summon_item_id:
            if now < self._summon_item_ready:
                return False
            if manual:
                self._order = ""
            oid = world.item_object_id(config.summon_item_id)
            if oid is None or _item_handler(config.summon_item_id) != "summonitems":
                return False
            self._spawn_by = now + 5.0
            self._summon_item_ready = now + 10.0
            await self.client.use_item(oid)
            return True
        choices = (config.summon_skill_id,) if config.summon_skill_id else summons
        ready = [skill_id for skill_id in choices if now >= self._summon_skill_ready.get(skill_id, 0.0)]
        if choices and not ready:
            return False
        if manual:
            self._order = ""
        for skill_id in ready:
            if not world.has_skill(skill_id):
                continue
            stats = skill_combat_stats(skill_id, world.skills[skill_id].level)
            if (not stats or stats.skill_type != "SUMMON" or stats.target != "SELF" or stats.mp > world.me.mp
                    or (stats.item_count and world.item_count(stats.item_id) < stats.item_count)):
                continue
            self._spawn_by = now + stats.hit_seconds + 3.0
            self._summon_skill_ready[skill_id] = max(self._spawn_by, now + stats.reuse_seconds)
            await self.client.use_skill(skill_id, ctrl=False)
            return True
        return False

    async def _dead_pet_tick(self, pet: PetState, *, busy: bool) -> bool:
        now = self.clock()
        if self._dead_pet != pet.object_id:
            self._dead_pet = pet.object_id
            self._dead_since = now
            self._attack_target = None
            if self._order == "summon":
                self._order = ""
            LOGGER.info("pet_dead", extra={"pet": pet.object_id, "npc": pet.npc_id, "kind": int(pet.kind)})
            from l2bot.ai.chat_say import say_chat
            if pet.kind == PetKind.PET:
                await say_chat(self.client, "Питомец погиб. Его нужно воскресить в течение 20 минут, иначе ошейник "
                                            "пропадёт; нового призвать нельзя, пока лежит труп.")
            else:
                await say_chat(self.client, "Слуга погиб, призову снова, когда исчезнет тело.")
        if self._order == "dismiss":
            self._order = ""
            LOGGER.info("pet_dismiss_skipped_dead", extra={"pet": pet.object_id})
        if pet.kind != PetKind.PET or busy or now < self._revive_ready:
            return False
        world = self.client.world
        scroll = next((item_id for item_id in self.PET_REVIVE_SCROLLS if world.item_object_id(item_id) is not None), 0)
        if not scroll:
            return False
        if world.target_id != pet.object_id:
            await self.client.action(pet.object_id)
            self._revive_ready = now + 1.0
            return True
        self._revive_ready = now + 15.0
        LOGGER.info("pet_revive_scroll", extra={"pet": pet.object_id, "item": scroll})
        await self.client.use_item(world.item_object_id(scroll))
        return True

    async def _feed(self, pet: PetState, config: PetConfig, now: float) -> bool:
        world = self.client.world
        food_id = config.food_item_id
        if (pet.kind != PetKind.PET or pet.dead or self.parked or not food_id or pet.max_fed <= 0
                or 100 * pet.fed >= config.feed_below_percent * pet.max_fed or now < self._food_ready
                or _item_handler(food_id) != "petfoods"):
            return False
        food = next((item for item in pet.inventory.values() if item.item_id == food_id and item.count > 0), None)
        if food is not None:
            signature = (pet.object_id, food.object_id, food.count)
            if signature == self._used_food:
                return False
            self._used_food = signature
            self._food_ready = now + 2.0
            await self.client.use_pet_item(food.object_id)
            return True
        oid = world.item_object_id(food_id)
        if oid is None:
            return False
        signature = (pet.object_id, oid, world.item_count(food_id))
        if signature == self._given_food:
            return False
        self._given_food = signature
        self._food_ready = now + 3.0
        await self.client.give_pet_item(oid, 1)
        return True

    async def assist(
        self, config: PetConfig, target_id: int, select: Callable[[int], Awaitable[bool]],
        live: Callable[[int], Actor | None],
    ) -> bool:
        world = self.client.world
        pet = world.pet
        if not config.enabled or self.parked or pet is None or pet.dead or world.in_dangerous_zone():
            return False
        wanted = (pet.object_id, target_id)
        if wanted == self._attack_target:
            return True
        if not await select(target_id):
            return False
        current = world.pet
        if (world.target_id != target_id or live(target_id) is None
                or current is None or current.dead or current.object_id != pet.object_id):
            return False
        await self.client.pet_action(op.PET_ATTACK)
        self._attack_target = wanted
        return True
