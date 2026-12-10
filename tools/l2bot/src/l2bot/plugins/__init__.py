"""Read local plugin declarations without executing Python modules."""

from __future__ import annotations

import ast
import logging
from collections import deque
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from pathlib import Path

from l2bot.events import Event, EventBus, EventKind

LOGGER = logging.getLogger(__name__)
PLUGIN_ROOT = Path(__file__).resolve().parents[3] / "plugins"
MAX_FILE_BYTES = 16_384
WORLD_FIELDS = frozenset({"level", "class_id", "hp_percent", "mp_percent", "in_party", "mode", "leader_target_id"})
ACTION_NAMES = frozenset({"say_party", "set_mode", "select_target"})
MODES = frozenset({"follow", "stay", "assist", "rest", "stop"})

Scalar = int | float | str | bool


@dataclass(frozen=True, slots=True)
class Action:
    name: str
    value: str


@dataclass(frozen=True, slots=True)
class Rule:
    kind: EventKind
    event_checks: Mapping[str, Scalar]
    world_checks: Mapping[str, Scalar]
    action: Action


def _conditions(value: object) -> dict[str, Scalar]:
    if not isinstance(value, dict) or any(
        not isinstance(key, str) or type(expected) not in {bool, int, float, str}
        for key, expected in value.items()
    ):
        raise ValueError("условия должны быть словарём из строк и простых значений")
    return value


def _parse_rule(call: ast.Call) -> Rule:
    if not isinstance(call.func, ast.Name) or call.func.id != "on" or len(call.args) != 1:
        raise ValueError("ожидалась декларация on(event_name, ...)")
    kind = EventKind(ast.literal_eval(call.args[0]))
    settings = {}
    for keyword in call.keywords:
        key = keyword.arg
        if key not in ACTION_NAMES | {"event", "world"} or key in settings:
            raise ValueError("неизвестный или повторный параметр")
        settings[key] = ast.literal_eval(keyword.value)
    event_checks = _conditions(settings.pop("event", {}))
    world_checks = _conditions(settings.pop("world", {}))
    if world_checks.keys() - WORLD_FIELDS:
        raise ValueError("неизвестное поле мира")
    if len(settings) != 1:
        raise ValueError("укажите одно действие на декларацию")
    (name, value), = settings.items()
    if not isinstance(value, str):
        raise ValueError("действие должно иметь строковое значение")
    if name == "say_party" and (not value.strip() or len(value) > 90 or not value.isprintable()):
        raise ValueError("сообщение должно содержать от 1 до 90 печатных символов")
    if name == "set_mode" and value not in MODES:
        raise ValueError("неизвестный режим")
    if name == "select_target" and value != "leader_target":
        raise ValueError("доступна цель лидера leader_target")
    return Rule(kind, event_checks, world_checks, Action(name, value))


def _read_plugin(path: Path) -> tuple[Rule, ...]:
    with path.open("rb") as stream:
        raw = stream.read(MAX_FILE_BYTES + 1)
    if len(raw) > MAX_FILE_BYTES:
        raise ValueError("файл деклараций слишком большой")
    module = ast.parse(raw.decode("utf-8-sig"), filename=path.name)
    rules = []
    for index, statement in enumerate(module.body):
        if isinstance(statement, ast.Expr) and isinstance(statement.value, ast.Call):
            rules.append(_parse_rule(statement.value))
        elif (
            index == 0 and isinstance(statement, ast.Expr)
            and isinstance(statement.value, ast.Constant) and isinstance(statement.value.value, str)
        ):
            continue
        else:
            raise ValueError("в файле разрешены декларации on(...)")
    return tuple(rules)


def load_rules(names: tuple[str, ...], root: Path | None = None) -> tuple[Rule, ...]:
    if not names:
        return ()
    folder = (PLUGIN_ROOT if root is None else root).resolve()
    rules = []
    for name in dict.fromkeys(names):
        try:
            path = (folder / f"{name}.py").resolve()
            if path.parent != folder:
                raise ValueError("файл расширения вне каталога plugins")
            rules.extend(_read_plugin(path))
        except (OSError, ValueError, RuntimeError, TypeError, SyntaxError) as exc:
            LOGGER.warning("plugin_load_failed", extra={"plugin": name, "reason": str(exc)})
    return tuple(rules)


class PluginRuntime:
    def __init__(
        self, bus: EventBus, rules: tuple[Rule, ...], snapshot: Callable[[], Mapping[str, Scalar]],
    ) -> None:
        self._rules = rules
        self._snapshot = snapshot
        self._pending: deque[Action] = deque(maxlen=32)
        for kind in {rule.kind for rule in rules}:
            bus.subscribe(kind, self._on_event)

    def _on_event(self, event: Event) -> None:
        world = self._snapshot()
        if world["mode"] == "stop":
            return
        for rule in self._rules:
            if (rule.kind == event.kind
                    and all(event.data.get(key) == value for key, value in rule.event_checks.items())
                    and all(world.get(key) == value for key, value in rule.world_checks.items())):
                self._pending.append(rule.action)

    def clear(self) -> None:
        self._pending.clear()

    def pop(self) -> Action | None:
        return self._pending.popleft() if self._pending else None
