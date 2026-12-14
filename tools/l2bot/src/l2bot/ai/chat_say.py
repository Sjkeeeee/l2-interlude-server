"""Нарезка длинных фраз под лимит пати-чата Interlude (~100 символов)."""

from __future__ import annotations

import asyncio
import logging

LOGGER = logging.getLogger("l2bot.ai")

CHAT_LIMIT = 90


def split_chat(text: str, limit: int = CHAT_LIMIT) -> list[str]:
    text = (text or "").strip()
    if not text:
        return []
    if len(text) <= limit:
        return [text]
    parts: list[str] = []
    rest = text
    while rest:
        if len(rest) <= limit:
            parts.append(rest)
            break
        cut = rest.rfind(" ", 0, limit)
        if cut < limit // 3:
            cut = limit
        parts.append(rest[:cut].rstrip())
        rest = rest[cut:].lstrip()
    return [p for p in parts if p]


async def say_chat(client, text: str) -> None:
    chunks = split_chat(text)
    if not chunks:
        return
    party = bool(getattr(client.world, "in_party", False))
    for chunk in chunks:
        LOGGER.info("say_chat", extra={"party": int(party), "text": chunk})
        if party:
            await client.say_party(chunk)
        else:
            await client.say_all(chunk)
        await asyncio.sleep(0.2)
