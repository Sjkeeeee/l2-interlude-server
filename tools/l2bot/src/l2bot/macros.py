"""Validate configured command sequences and advance one intent per tick."""

from collections import deque
from collections.abc import Callable
import re

from l2bot.commands.intents import MACRO_NAME, Intent, parse_party_text

MACRO_STEPS = frozenset({
    Intent.BUFF, Intent.HEAL, Intent.REST, Intent.STAND, Intent.STAY,
    Intent.FOLLOW, Intent.FOLLOW_TARGET, Intent.FOLLOW_FREE, Intent.ASSIST,
})


def parse_macros(raw: object) -> dict[str, tuple[Intent, ...]]:
    if not isinstance(raw, dict):
        raise ValueError("party.macros должен содержать имена и списки команд")
    macros = {}
    for name, sequence in raw.items():
        if not isinstance(name, str) or not re.fullmatch(MACRO_NAME, name):
            raise ValueError("party.macros содержит недопустимое имя")
        if not isinstance(sequence, list) or not 1 <= len(sequence) <= 32:
            raise ValueError(f"party.macros.{name} должен содержать от 1 до 32 команд")
        steps = []
        for text in sequence:
            command = parse_party_text(text, source="macro") if isinstance(text, str) else None
            if command is None or command.intent not in MACRO_STEPS:
                raise ValueError(f"party.macros.{name} содержит недопустимый шаг: {text!r}")
            steps.append(command.intent)
        macros[name] = tuple(steps)
    return macros


class MacroRunner:
    def __init__(self, macros: dict[str, tuple[Intent, ...]]) -> None:
        self.macros = macros
        self._pending: deque[Intent] = deque()
        self._waiting: Intent | None = None

    @property
    def active(self) -> bool:
        return bool(self._waiting or self._pending)

    def start(self, name: str) -> bool:
        if self.active or not (steps := self.macros.get(name)):
            return False
        self._pending.extend(steps)
        return True

    def advance(self, finished: Callable[[Intent], bool]) -> Intent | None:
        if self._waiting is not None and not finished(self._waiting):
            return None
        self._waiting = self._pending.popleft() if self._pending else None
        return self._waiting

    def cancel(self) -> Intent | None:
        waiting = self._waiting
        self._waiting = None
        self._pending.clear()
        return waiting
