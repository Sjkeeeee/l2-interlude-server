"""XOR GameCrypt Interlude (динамический ключ + известная статическая часть)."""

from __future__ import annotations

# Последние 8 байт ключа всегда такие (aCis BlowFishKeygen / официальный клиент).
STATIC_KEY_TAIL = bytes([0xC8, 0x27, 0x93, 0x01, 0xA1, 0x6C, 0x31, 0x97])


def compose_key(dynamic8: bytes) -> bytes:
    if len(dynamic8) < 8:
        raise ValueError("dynamic game key must be 8 bytes")
    return bytes(dynamic8[:8]) + STATIC_KEY_TAIL


class GameCrypt:
    def __init__(self) -> None:
        self._in = bytearray(16)
        self._out = bytearray(16)
        self._decrypt_enabled = False
        self._encrypt_enabled = False

    def set_key(self, key16: bytes, *, enable: bool = True) -> None:
        if len(key16) != 16:
            raise ValueError("game crypt key must be 16 bytes")
        self._in = bytearray(key16)
        self._out = bytearray(key16)
        self._decrypt_enabled = enable
        self._encrypt_enabled = enable

    def decrypt(self, raw: bytearray, offset: int = 0, size: int | None = None) -> None:
        if not self._decrypt_enabled:
            return
        if size is None:
            size = len(raw) - offset
        temp = 0
        for i in range(size):
            temp2 = raw[offset + i]
            raw[offset + i] = (temp2 ^ self._in[i & 15] ^ temp) & 0xFF
            temp = temp2
        self._bump(self._in, size)

    def encrypt(self, raw: bytearray, offset: int = 0, size: int | None = None) -> None:
        if not self._encrypt_enabled:
            return
        if size is None:
            size = len(raw) - offset
        temp = 0
        for i in range(size):
            temp2 = raw[offset + i]
            temp = (temp2 ^ self._out[i & 15] ^ temp) & 0xFF
            raw[offset + i] = temp
        self._bump(self._out, size)

    @staticmethod
    def _bump(key: bytearray, size: int) -> None:
        old = int.from_bytes(key[8:12], "little")
        old = (old + size) & 0xFFFFFFFF
        key[8:12] = old.to_bytes(4, "little")
