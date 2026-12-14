"""Чтение и запись пакетов Interlude (little-endian, строки UTF-16LE)."""

from __future__ import annotations


class PacketReader:
    def __init__(self, data: bytes, offset: int = 0):
        self.data = data
        self.pos = offset

    def remaining(self) -> int:
        return len(self.data) - self.pos

    def c(self) -> int:
        v = self.data[self.pos]
        self.pos += 1
        return v

    def h(self) -> int:
        v = int.from_bytes(self.data[self.pos:self.pos + 2], "little", signed=False)
        self.pos += 2
        return v

    def d(self) -> int:
        v = int.from_bytes(self.data[self.pos:self.pos + 4], "little", signed=True)
        self.pos += 4
        return v

    def du(self) -> int:
        v = int.from_bytes(self.data[self.pos:self.pos + 4], "little", signed=False)
        self.pos += 4
        return v

    def q(self) -> int:
        v = int.from_bytes(self.data[self.pos:self.pos + 8], "little", signed=True)
        self.pos += 8
        return v

    def f(self) -> float:
        import struct
        v = struct.unpack_from("<d", self.data, self.pos)[0]
        self.pos += 8
        return v

    def raw(self, n: int) -> bytes:
        v = self.data[self.pos:self.pos + n]
        self.pos += n
        return v

    def s(self) -> str:
        chars = []
        while self.pos + 1 < len(self.data):
            ch = int.from_bytes(self.data[self.pos:self.pos + 2], "little")
            self.pos += 2
            if ch == 0:
                break
            chars.append(chr(ch))
        return "".join(chars)


class PacketWriter:
    def __init__(self) -> None:
        self._buf = bytearray()

    def c(self, v: int) -> "PacketWriter":
        self._buf.append(v & 0xFF)
        return self

    def h(self, v: int) -> "PacketWriter":
        self._buf.extend(int(v & 0xFFFF).to_bytes(2, "little"))
        return self

    def d(self, v: int) -> "PacketWriter":
        self._buf.extend(int(v & 0xFFFFFFFF).to_bytes(4, "little"))
        return self

    def q(self, v: int) -> "PacketWriter":
        self._buf.extend(int(v & 0xFFFFFFFFFFFFFFFF).to_bytes(8, "little"))
        return self

    def b(self, data: bytes) -> "PacketWriter":
        self._buf.extend(data)
        return self

    def s(self, text: str | None) -> "PacketWriter":
        if text:
            self._buf.extend(text.encode("utf-16le"))
        self._buf.extend(b"\x00\x00")
        return self

    def to_bytes(self) -> bytes:
        return bytes(self._buf)

    def __len__(self) -> int:
        return len(self._buf)
