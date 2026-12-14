"""Опциональный адаптер Ollama: строгий JSON, только белый список интентов."""

from __future__ import annotations

import json
import urllib.request

from l2bot.commands.intents import Command, Intent, detect_lang

_ALLOWED = {intent.value: intent for intent in (
    Intent.FOLLOW, Intent.FOLLOW_TARGET, Intent.FOLLOW_FREE, Intent.STAY,
    Intent.BUFF, Intent.HEAL, Intent.ASSIST, Intent.REST, Intent.STOP,
)}
_SYSTEM = (
    "You map a Lineage 2 party-chat phrase to bot commands. "
    f"Reply with JSON only. Set intents to an array with these values: {', '.join(_ALLOWED)}. "
    'Set lang to "ru" or "en". Use an empty intents list if the text is not a command. '
    "Never invent other keys or values."
)


def complete(
    text: str,
    *,
    host: str = "http://127.0.0.1:11434",
    model: str = "llama3.2",
    timeout: float = 3.0,
) -> list[Command]:
    payload = json.dumps(
        {
            "model": model,
            "stream": False,
            "format": "json",
            "messages": [
                {"role": "system", "content": _SYSTEM},
                {"role": "user", "content": text},
            ],
        }
    ).encode("utf-8")
    url = host.rstrip("/") + "/api/chat"
    req = urllib.request.Request(
        url, data=payload, headers={"Content-Type": "application/json"}, method="POST"
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = json.loads(resp.read().decode("utf-8"))
    if not isinstance(raw, dict):
        return []
    message = raw.get("message")
    content = message.get("content") if isinstance(message, dict) else None
    content = content or raw.get("response")
    return _parse_whitelist(content, text) if isinstance(content, str) else []


def _parse_whitelist(content: str, raw_text: str) -> list[Command]:
    content = content.strip()
    if content.startswith("```"):
        content = content.strip("`")
        if content.startswith("json"):
            content = content[4:]
        content = content.strip()
    try:
        data = json.loads(content)
    except json.JSONDecodeError:
        return []
    if not isinstance(data, dict):
        return []
    lang = data.get("lang") if data.get("lang") in ("ru", "en") else detect_lang(raw_text)
    items = data.get("intents", data.get("intent", []))
    if isinstance(items, str):
        items = [items]
    if not isinstance(items, list):
        return []
    out: list[Command] = []
    for item in items:
        if not isinstance(item, str):
            continue
        name = item.strip().lower()
        intent = _ALLOWED.get(name)
        if intent is None:
            continue
        out.append(Command(intent=intent, raw=raw_text, source="ollama", lang=lang))
    return out
