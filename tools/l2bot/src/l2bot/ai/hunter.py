"""Базовый соло-фарм: ближайший моб, удар, 1–2 скилла, лут, сидеть на реген."""

from __future__ import annotations

import logging

from l2bot.ai.chat_say import say_chat
from l2bot.ai.combat import Combat
from l2bot.ai.learner import run_learn_mission
from l2bot.ai.loot import LootPickup
from l2bot.ai.recovery import DeathRecovery
from l2bot.ai.shopper import ShopController, shop_mode
from l2bot.ai.zone_guide import travel_to_point
from l2bot.config.loader import HuntConfig, PartyConfig
from l2bot.protocol.game import GameClient

LOGGER = logging.getLogger("l2bot.ai")


class Hunter:
    def __init__(
        self, client: GameClient, config: HuntConfig, *, combat: Combat | None = None, party: PartyConfig | None = None,
    ) -> None:
        self.client = client
        self.config = config
        self.combat = combat or Combat(client, hunt=config)
        self._running = False
        self._last_validate = 0.0
        self.loot = LootPickup(config)
        self.recovery = DeathRecovery(client, self.combat.clock, self.combat.sleep)
        self.shop = ShopController(client, party) if party is not None and shop_mode(party.shop_mode) == "auto" else None

    async def run(self, *, max_kills: int | None = None, max_seconds: float | None = None) -> None:
        self._running = True
        started = self.combat.clock()
        world = self.client.world
        last_alive: tuple[int, int, int] | None = None

        def exhausted() -> bool:
            return max_seconds is not None and self.combat.clock() - started >= max_seconds

        def return_blocked() -> bool:
            return not self._running or exhausted() or world.me.is_dead or world.in_dangerous_zone() or self.combat.is_fighting()

        LOGGER.info("hunt_start", extra={"radius": self.config.radius, "skills": [s.id for s in self.config.skills]})
        try:
            while self._running:
                world.poll_combat_event()
                if exhausted():
                    LOGGER.info("hunt_timeout", extra={"kills": world.kills, "pickups": world.pickups})
                    break
                if max_kills is not None and world.kills >= max_kills:
                    if self.combat.profile.spoil and (self.combat.casting or await self.combat.sweep_corpse()):
                        await self.combat.sleep(0.2)
                        continue
                    LOGGER.info("hunt_done", extra={"kills": world.kills, "pickups": world.pickups})
                    break
                if world.me.is_dead:
                    result = await self.recovery.attempt(self.config.restart_at, lambda message: say_chat(self.client, message))
                    if result is None:
                        await self.combat.sleep(0.5)
                        continue
                    await say_chat(self.client, result.report())
                    if self.shop is not None and not return_blocked() and self.shop.wants_go():
                        plan = self.shop.mission_plan()
                        report = await run_learn_mission(self.client, should_abort=return_blocked, do_learn=False, shop_plan=plan)
                        await say_chat(self.client, report)
                        if plan.warehouse:
                            self.shop.defer_warehouse()
                    if last_alive is not None and result.location is not None and not return_blocked():
                        ok, note = await travel_to_point(self.client, *last_alive, return_blocked)
                        if not ok:
                            LOGGER.info("hunt_return_failed", extra={"note": note})
                    continue
                if await self.combat.pause_in_protected_area():
                    await self.combat.sleep(0.5)
                    continue
                last_alive = world.me.x, world.me.y, world.me.z
                if await self.combat.avoid_players():
                    await self.combat.sleep(0.25)
                    continue
                now = self.combat.clock()
                if self.combat.casting:
                    await self.combat.sleep(0.2)
                    continue
                if now - self._last_validate >= 2.0:
                    await self.client.validate_position()
                    self._last_validate = now

                if await self.combat.escape_tick():
                    await self.combat.sleep(0.3)
                    continue
                if await self.combat.pet_tick():
                    await self.combat.sleep(0.25)
                    continue
                if await self.combat.sweep_corpse() or await self.loot.tick(self.combat):
                    await self.combat.sleep(0.25)
                    continue
                if await self.combat.regenerate(self.config):
                    await self.combat.sleep(0.8)
                    continue

                mob = self.combat.find(self.config.radius, avoid_ids=self.combat.dangerous_templates() or None)
                if mob is None:
                    await self.combat.sleep(0.4)
                    continue
                await self.combat.engage(
                    mob, self.config.skills or None, threats=[mob, *self.combat.aggressors()],
                    attack_interval=self.config.attack_interval_ms / 1000, spoil=True, use_pet=True,
                )
                await self.combat.sleep(0.2)
        finally:
            self._running = False

    def stop(self) -> None:
        self._running = False
