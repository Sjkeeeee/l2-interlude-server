"""TCP-транспорт с 2-байтовым little-endian заголовком длины (включая заголовок)."""

from __future__ import annotations

import asyncio


async def read_packet(reader: asyncio.StreamReader) -> bytes:
    header = await reader.readexactly(2)
    length = int.from_bytes(header, "little")
    if length < 2 or length > 65535:
        raise ConnectionError(f"invalid packet length {length}")
    if length == 2:
        return b""
    return await reader.readexactly(length - 2)


def frame(body: bytes) -> bytes:
    length = len(body) + 2
    if length > 65535:
        raise ValueError("packet too large")
    return length.to_bytes(2, "little") + body
