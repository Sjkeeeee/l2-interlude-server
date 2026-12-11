"""Leave death through the restart options announced by aCis."""

from __future__ import annotations

import logging
from collections.abc import Awaitable, Callable
from dataclasses import dataclass

from l2bot.data.travel import town_at
from l2bot.protocol.game import GameClient
from l2bot.world.state import RestartPoint

LOGGER = logging.getLogger(__name__)


@dataclass(frozen=True)
class RecoveryResult:
    location: tuple[int, int, int] | None
    lost_exp: int | None

    def report(self) -> str:
        town = town_at(*self.location[:2]) if self.location is not None else None
        if town is not None:
            text = f"Воскрес у города «{town.name_ru}»."
        else:
            text = "Воскрес."
        if self.lost_exp:
            text += f" Потеря опыта — {self.lost_exp} EXP."
        return text


def _source_name(label: str) -> str:
    if label.startswith("npc:"):
        try:
            from l2bot.data.datapack import xml_entry
            entry = xml_entry("npcs", int(label[4:]))
            if entry is not None and entry.get("name"):
                return entry.get("name")
        except (ValueError, ImportError):
            pass
    return label


def death_message(client) -> str:
    report = client.death_report() if hasattr(client, "death_report") else {}
    killer = report.get("killer") if isinstance(report, dict) else ""
    if not killer:
        return "Я погиб. Восстанавливаюсь."
    damage = report.get("damage", {})
    sources = ", ".join(f"{_source_name(src)} {dmg}" for src, dmg in sorted(damage.items(), key=lambda kv: -kv[1])[:3])
    return f"Я погиб: убил {_source_name(killer)} (урон за {report.get('seconds', 0)} с: {sources}). Восстанавливаюсь."


class DeathRecovery:
    def __init__(self, client: GameClient, clock: Callable[[], float], sleep: Callable[[float], Awaitable[None]]) -> None:
        self.client = client
        self.clock = clock
        self.sleep = sleep
        self._death_sequence: int | None = None
        self._retry_at = 0.0
        self._pending_restart = False

    async def attempt(self, restart_at: str, say: Callable[[str], Awaitable[None]]) -> RecoveryResult | None:
        world = self.client.world
        if not world.entered or not world.me.is_dead:
            return None
        if self._death_sequence != world.death_sequence:
            self._death_sequence = world.death_sequence
            self._retry_at = 0
            self._pending_restart = False
            await say(death_message(self.client))
        if not world.me.is_dead:
            return self._completed(None)

        coords = world.last_teleport if self._pending_restart else None
        if coords is None and self.clock() < self._retry_at:
            return None
        try:
            if coords is None:
                wanted = RestartPoint.__members__.get(restart_at.upper(), RestartPoint.TOWN)
                point = wanted if wanted in world.restart_points else min(world.restart_points, default=RestartPoint.TOWN)
                self.client.clear_teleport()
                self._pending_restart = True
                await self.client.request_restart_point(point)
                coords = await self.client.wait_teleport(15.0)
            if coords is not None:
                self._pending_restart = False
                await self.client.appearing()
                await self.client.validate_position()
                deadline = self.clock() + 4.0
                while world.me.is_dead and self.clock() < deadline:
                    await self.sleep(0.2)
            if not world.me.is_dead:
                return self._completed(coords)
        except (OSError, TimeoutError) as exc:
            LOGGER.warning("restart_unavailable %s", exc)
        self._retry_at = self.clock() + 6.0
        return None

    def _completed(self, coords: tuple[int, int, int] | None) -> RecoveryResult:
        world = self.client.world
        self._pending_restart = False
        self._death_sequence = None
        if coords is not None:
            world.attack_stance.pop(world.me.object_id, None)
            world.last_combat_at.pop(world.me.object_id, None)
            world.last_aggressors.clear()
            world.sitting = False
        lost_exp = None
        if world.death_experience is not None:
            previous_exp, previous_revision = world.death_experience
            if world.experience_revision > previous_revision:
                lost_exp = max(0, previous_exp - world.exp)
        return RecoveryResult(coords, lost_exp)
