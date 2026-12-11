"""Подбор лежащих на земле предметов."""

from __future__ import annotations

from collections.abc import Callable
from math import dist

from l2bot.ai.combat import Combat
from l2bot.config.loader import HuntConfig
from l2bot.data.loot import loot_rank
from l2bot.data.shops import item_data
from l2bot.world.state import GroundItem

PICKUP_WAIT_SECONDS = 4.0


class LootPickup:
    def __init__(self, config: HuntConfig) -> None:
        self.config = config
        self._next_pickup = 0.0
        self._attempted: set[int] = set()
        self._pending: tuple[int, float, float] | None = None

    async def tick(
        self, combat: Combat, claim: Callable[[int], bool] | None = None, *,
        area: tuple[tuple[int, int, int], int] | None = None,
    ) -> bool:
        world = combat.world
        # Подбираем сразу после убийства: боевая стойка держится ~15 с, но если живых нападающих
        # за последние 4 с нет — бой окончен (живой прогон пати: лут ждал конца стойки, травы исчезали).
        if (not self.config.pickup or world.me.is_dead or world.sitting or combat.casting
                or combat.aggressors(window=4.0)):
            return False
        if world.in_party and (not self.config.party_pickup or world.party_loot_rule() is None):
            return False
        now = combat.clock()
        if now < self._next_pickup:
            return False
        low_hp = world.me.max_hp and world.hp_percent() <= self.config.sit_hp_percent
        low_mp = world.me.max_mp and world.mp_percent() <= self.config.sit_mp_percent

        if self._pending is not None:
            oid, deadline, fail_at = self._pending
            if oid in world.items and now < deadline and world.last_action_fail <= fail_at:
                if low_hp:
                    return await combat.sip_potion(under=self.config.sit_hp_percent + 1)
                return not low_mp
            self._pending = None

        self._attempted.intersection_update(world.items)
        skipped = self._attempted.copy()
        free_slots = None if world.inventory_slot_limit is None else world.inventory_slot_limit - world.inventory_slots_used()
        free_weight = None
        if world.inventory_weight_limit is not None and world.inventory_weight is not None:
            free_weight = world.inventory_weight_limit - world.inventory_weight

        def rank(item: GroundItem) -> int | None:
            if item.object_id in skipped or (area is not None and dist((item.x, item.y, item.z), area[0]) > area[1]):
                return None
            if (free_slots is not None or free_weight is not None) and (info := item_data(item.item_id)) is not None:
                slots = item.count if not info.stackable else int(world.item_count(item.item_id) == 0)
                if free_slots is not None and slots > max(0, free_slots):
                    return None
                if free_weight is not None and info.weight is not None and item.count * info.weight > max(0, free_weight):
                    return None
            return loot_rank(item.item_id, self.config.loot_allow, self.config.loot_ignore, self.config.loot_required)

        while (item := world.nearest_item(self.config.pickup_radius, rank)) is not None:
            if low_hp:
                return await combat.sip_potion(under=self.config.sit_hp_percent + 1)
            if low_mp:
                return False
            if claim is not None and not claim(item.object_id):
                skipped.add(item.object_id)
                continue
            self._attempted.add(item.object_id)
            self._next_pickup = now + 0.4
            self._pending = (item.object_id, now + PICKUP_WAIT_SECONDS, world.last_action_fail)
            await combat.client.action(item.object_id)
            return True
        return False
