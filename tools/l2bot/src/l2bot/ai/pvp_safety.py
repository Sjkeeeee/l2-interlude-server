"""Preserve PvE targeting and optionally step away from unrelated players."""

from __future__ import annotations

import logging
import time
from collections.abc import Awaitable, Callable
from math import hypot

from l2bot.events import EventKind
from l2bot.protocol.game import GameClient

LOGGER = logging.getLogger(__name__)
RETREAT_STEP = 500


class PlayerSafety:
    def __init__(self, client: GameClient, clock: Callable[[], float]) -> None:
        self.client = client
        self.clock = clock
        self._seen: frozenset[int] = frozenset()
        self._next_move = 0.0

    async def tick(self, policy: str, radius: int, stop_pet: Callable[[], Awaitable[bool]]) -> bool:
        world = self.client.world
        me = world.me
        if not world.entered or me.is_dead:
            return False
        nearby = [player for player in world.foreign_players() if me.distance_to(player) <= radius]
        presence = frozenset(player.object_id for player in nearby)
        changed = presence != self._seen
        if changed:
            arrivals = presence - self._seen
            self._seen = presence
            for player in nearby:
                if player.object_id in arrivals:
                    world.event_bus.emit(EventKind.PLAYER_NEARBY, object_id=player.object_id, name=player.name)
            if nearby:
                LOGGER.info("nearby_players", extra={
                    "count": len(nearby), "flagged": sum(player.pvp_flag > 0 or player.karma > 0 for player in nearby),
                    "attacking": sum(time.time() - world.player_hits.get(oid, 0) < 8.0 for oid in presence),
                    "policy": policy,
                })
        if policy != "retreat" or not nearby:
            return False
        now = self.clock()
        if now < self._next_move:
            return True
        self._next_move = now + 1.0
        await stop_pet()
        if changed and world.target_id:
            await self.client.cancel_target()
        if world.sitting:
            await self.client.stand()
        nearest = min(nearby, key=me.distance_to)
        dx, dy = me.x - nearest.x, me.y - nearest.y
        if not (dx or dy):
            dx = 1
        scale = RETREAT_STEP / hypot(dx, dy)
        ux, uy = dx * scale, dy * scale
        moves = [(ux, uy), (ux - uy, uy + ux), (ux + uy, uy - ux)]
        candidates = [
            (me.x + round(x * RETREAT_STEP / hypot(x, y)), me.y + round(y * RETREAT_STEP / hypot(x, y)), me.z)
            for x, y in moves
        ]

        def clearance(point: tuple[int, int, int]) -> float:
            return min(player.distance_to(point) for player in nearby)

        goal = max(candidates, key=clearance)
        if clearance(goal) > clearance((me.x, me.y, me.z)):
            await self.client.move_to(*goal)
        return True
