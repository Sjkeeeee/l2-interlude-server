"""Общее состояние пати в локальном IPC multiprocessing."""

from __future__ import annotations

import time
from dataclasses import dataclass


@dataclass(frozen=True)
class Presence:
    name: str
    role: str
    leader_id: int
    alive: bool
    leader_target_id: int
    target_updated_at: float
    buffs: dict[int, tuple[int, int]]
    updated_at: float
    leader_position: tuple[int, int, int] | None = None


class PartyIpc:
    """Manager использует локальный именованный канал или Unix-сокет."""

    def __init__(self, manager) -> None:
        self.presences = manager.dict()
        self.buff_locks = manager.dict()
        self.heal_locks = manager.dict()
        self.loot_locks = manager.dict()
        self.cast_lock = manager.RLock()

    def active(self) -> list[Presence]:
        oldest = time.monotonic() - 4.0
        return [state for state in self.presences.values() if state.updated_at >= oldest]
