"""Разбор адресата команды: все / имя бота / роль, затем обычный NLU-текст."""

from __future__ import annotations

import asyncio
import re
from dataclasses import dataclass
from typing import TYPE_CHECKING

from l2bot.commands.intents import Command, Intent, parse_party_text
from l2bot.commands.nlu import format_reply, understand, unknown_reply

if TYPE_CHECKING:
    from l2bot.config.loader import NluConfig

ROLE_ALIASES: dict[str, str] = {
    "хилер": "healer",
    "хилеры": "healer",
    "хиллер": "healer",
    "лекарь": "healer",
    "лекари": "healer",
    "healer": "healer",
    "healers": "healer",
    "бафер": "buffer",
    "баферы": "buffer",
    "баффер": "buffer",
    "buffer": "buffer",
    "buffers": "buffer",
    "танк": "tank",
    "танки": "tank",
    "tank": "tank",
    "tanks": "tank",
    "дд": "melee_dd",
    "ддшки": "melee_dd",
    "dd": "melee_dd",
    "мили": "melee_dd",
    "melee": "melee_dd",
    "маг": "mage",
    "маги": "mage",
    "mage": "mage",
    "mages": "mage",
    "саппорт": "support",
    "сап": "support",
    "support": "support",
    "лучник": "archer",
    "лучники": "archer",
    "archer": "archer",
    "саммон": "summoner",
    "summoner": "summoner",
}

ALL_ALIASES = {"все", "всем", "everybody", "everyone", "all", "всему"}

# Интенты, которые без адреса идут не всем, а только подходящей роли.
ROLE_INTENTS = {
    Intent.BUFF: {"buffer", "healer", "support"},
    Intent.HEAL: {"healer", "support"},
}


@dataclass
class Directed:
    text: str
    command_text: str
    scope: str  # all | name | role
    names: tuple[str, ...] = ()
    role: str = ""
    commands: list[Command] | None = None
    unknown: bool = False
    reply: str = ""


def split_address(text: str, bot_names: list[str]) -> tuple[str, str, tuple[str, ...], str]:
    """Вернёт (scope, rest, names, role). scope=all если адреса нет."""
    raw = (text or "").strip()
    if not raw:
        return "all", "", (), ""
    names_lc = {n.lower(): n for n in bot_names if n}
    # «все за мной», «all stay»
    m = re.match(r"^(?P<a>[^\s,:+]+)\s*[,:]?\s+(?P<rest>.+)$", raw, re.S)
    if not m:
        return "all", raw, (), ""
    token = m.group("a").strip().lower().strip(",: ")
    rest = m.group("rest").strip()
    if not rest:
        return "all", raw, (), ""
    if token in ALL_ALIASES:
        return "all", rest, (), ""
    if token in ROLE_ALIASES:
        return "role", rest, (), ROLE_ALIASES[token]
    if token in names_lc:
        return "name", rest, (names_lc[token],), ""
    # «TestHeal, TestChant за мной»
    parts = re.split(r"\s*,\s*", token)
    if len(parts) > 1 and all(p.lower() in names_lc for p in parts):
        return "name", rest, tuple(names_lc[p.lower()] for p in parts), ""
    return "all", raw, (), ""


def understand_directed(
    text: str,
    bot_names: list[str],
    *,
    nlu_enabled: bool = True,
    ollama: bool = False,
    ollama_host: str = "",
    ollama_model: str = "",
    ollama_timeout: float = 3.0,
    source: str = "party_chat",
) -> Directed:
    scope, rest, names, role = split_address(text, bot_names)
    directed = Directed(text=text, command_text=rest, scope=scope, names=names, role=role)
    if not rest:
        directed.unknown = True
        directed.reply = unknown_reply(text)
        directed.commands = []
        return directed
    if nlu_enabled:
        cmds = understand(
            rest,
            source=source,
            ollama=ollama,
            ollama_host=ollama_host,
            ollama_model=ollama_model,
            ollama_timeout=ollama_timeout,
        )
    else:
        one = parse_party_text(rest, source=source)
        cmds = [one] if one is not None else []
    if not cmds:
        directed.unknown = True
        directed.reply = unknown_reply(rest)
        directed.commands = []
        return directed
    directed.commands = cmds
    directed.reply = format_reply(cmds)
    return directed


async def understand_directed_configured(
    text: str, bot_names: list[str], nlu: NluConfig | None, *, source: str,
) -> Directed:
    if nlu and nlu.enabled and nlu.ollama:
        return await asyncio.to_thread(
            understand_directed, text, bot_names, ollama=True,
            ollama_host=nlu.ollama_host, ollama_model=nlu.ollama_model,
            ollama_timeout=nlu.ollama_timeout, source=source,
        )
    return understand_directed(text, bot_names, nlu_enabled=bool(nlu and nlu.enabled), source=source)


def recipients(
    directed: Directed,
    bots: list[tuple[str, str]],
    *,
    implicit_roles: bool = True,
) -> list[str]:
    """bots — список (name, role). Возвращает имена получателей в исходном порядке."""
    if directed.scope == "name":
        wanted = {n.lower() for n in directed.names}
        return [name for name, _ in bots if name.lower() in wanted]
    if directed.scope == "role":
        return [name for name, role in bots if role == directed.role]
    # all — возможно, сузим по интенту
    if implicit_roles and directed.commands:
        roles: set[str] = set()
        for cmd in directed.commands:
            roles |= ROLE_INTENTS.get(cmd.intent, set())
        if roles and all(cmd.intent in ROLE_INTENTS for cmd in directed.commands):
            picked = [name for name, role in bots if role in roles]
            if picked:
                return picked
    return [name for name, _ in bots]
