"""Typed game and command events shared by the core and local extensions."""

from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
import logging
from types import MappingProxyType

LOGGER = logging.getLogger(__name__)


class EventKind(StrEnum):
    LEVEL_UP = "level_up"
    DEATH = "death"
    ENTER_COMBAT = "enter_combat"
    LEAVE_COMBAT = "leave_combat"
    CHAT_COMMAND = "chat_command"
    ITEM_OBTAINED = "item_obtained"
    QUEST_COND = "quest_cond"
    PLAYER_NEARBY = "player_nearby"
    HP_LOW = "hp_low"


@dataclass(frozen=True, slots=True)
class Event:
    kind: EventKind
    data: Mapping[str, int | str | float]


class EventBus:
    def __init__(self) -> None:
        self._listeners: dict[EventKind, list[Callable[[Event], None]]] = {}

    def subscribe(self, kind: EventKind, listener: Callable[[Event], None]) -> None:
        listeners = self._listeners.setdefault(kind, [])
        if listener not in listeners:
            listeners.append(listener)

    def has_subscribers(self, *kinds: EventKind) -> bool:
        return any(self._listeners.get(kind) for kind in kinds)

    def emit(self, kind: EventKind, **data: int | str | float) -> None:
        if not (listeners := self._listeners.get(kind)):
            return
        event = Event(kind, MappingProxyType(data))
        for listener in tuple(listeners):
            try:
                listener(event)
            except Exception:
                LOGGER.exception("event_listener_failed", extra={"kind": kind.value})
