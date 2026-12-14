"""Подход к NPC: aCis canDoInteract требует distance3D строго меньше 150."""

from __future__ import annotations

import asyncio
import logging
import math
import time
from typing import Callable

from l2bot.protocol.game import GameClient

LOGGER = logging.getLogger("l2bot.ai")

# Npc.INTERACTION_DISTANCE; isIn3DRadius — строго меньше radius.
SERVER_INTERACT = 150
# Цель подхода: запас до лимита 150.
APPROACH_WANT = 100
# Если после хода всё ещё >= 140, подходим ещё раз.
APPROACH_RETRY = 140


def approach_xy(
    npc_x: int,
    npc_y: int,
    from_x: int,
    from_y: int,
    want: int = APPROACH_WANT,
) -> tuple[int, int]:
    """Точка на расстоянии want от NPC, по лучу от персонажа к нему."""
    dx, dy = from_x - npc_x, from_y - npc_y
    if dx == 0 and dy == 0:
        dx = want
    length = math.hypot(dx, dy) or 1.0
    return int(npc_x + dx / length * want), int(npc_y + dy / length * want)


def can_interact(distance: float) -> bool:
    """Как aCis Location.isIn3DRadius: distance3D < 150."""
    return float(distance) < SERVER_INTERACT


def needs_approach(distance: float) -> bool:
    """Идём ближе, пока не окажемся с запасом (цель ~100, повтор если >= 140)."""
    return float(distance) >= APPROACH_RETRY


def apply_move_to_pawn_coords(pkt_x: int, pkt_y: int, pkt_z: int) -> tuple[int, int, int]:
    """MoveToPawn.x/y/z — текущая позиция существа на сервере, не точка остановки."""
    return int(pkt_x), int(pkt_y), int(pkt_z)


async def ensure_interact_range(
    client: GameClient,
    npc,
    *,
    want: int = APPROACH_WANT,
    aborting: Callable[[], bool] | None = None,
    tries: int = 3,
) -> tuple[bool, float]:
    """Идём к точке ~100 и проверяем позицию после хода. Повтор, если всё ещё >= 140."""
    aborting = aborting or (lambda: False)
    dist = client.world.me.distance_to(npc)
    for attempt in range(tries):
        if aborting() or client.world.me.is_dead:
            return False, client.world.me.distance_to(npc)
        dist = client.world.me.distance_to(npc)
        if not needs_approach(dist):
            ok = can_interact(dist)
            LOGGER.info(
                "quest_approach_ok",
                extra={"dist": int(dist), "npc": getattr(npc, "npc_id", 0), "try": attempt},
            )
            return ok, dist
        tx, ty = approach_xy(npc.x, npc.y, client.world.me.x, client.world.me.y, want)
        tz = int(npc.z)
        LOGGER.info(
            "quest_approach",
            extra={
                "from_dist": int(dist),
                "want": want,
                "to": f"{tx},{ty},{tz}",
                "npc": getattr(npc, "npc_id", 0),
                "try": attempt,
            },
        )
        await client.move_to(tx, ty, tz)
        end = time.monotonic() + 8.0
        last = dist
        stagnant = 0
        while time.monotonic() < end:
            if aborting() or client.world.me.is_dead:
                return False, client.world.me.distance_to(npc)
            now = client.world.me.distance_to(npc)
            if not needs_approach(now):
                break
            if abs(now - last) < 8:
                stagnant += 1
            else:
                stagnant = 0
                last = now
            if stagnant >= 12:
                break
            await asyncio.sleep(0.15)
        dist = client.world.me.distance_to(npc)
        if not needs_approach(dist) and can_interact(dist):
            LOGGER.info("quest_approach_ok", extra={"dist": int(dist), "npc": getattr(npc, "npc_id", 0)})
            return True, dist
    LOGGER.info("quest_approach_short", extra={"dist": int(dist), "npc": getattr(npc, "npc_id", 0)})
    return can_interact(dist), dist


async def open_npc_html(
    client,
    object_id: int,
    first_timeout: float = 3.0,
    retry_timeout: float = 5.0,
    attempts: int = 2,
    pause: float = 0.0,
) -> str | None:
    """Открыть диалог NPC так, как это делает игрок в Lineage 2.

    Стандартная механика L2: первый клик по NPC только выделяет его
    (MyTargetSelected), второй клик — обращение, после которого сервер
    присылает NpcHtmlMessage. Если NPC уже был выделен, страница приходит
    с первого клика. Поэтому кликаем, ждём страницу коротко и, если её нет,
    кликаем ещё раз (до ``attempts`` кликов всего).
    """
    attempts = max(1, attempts)
    html = None
    for i in range(attempts):
        client.clear_html()
        await client.action(object_id)
        html = await client.wait_html(timeout=first_timeout if i == 0 else retry_timeout)
        if html:
            return html
        if pause and i + 1 < attempts:
            await asyncio.sleep(pause)
    return html
