"""Криптография логин-сервера Interlude: Blowfish ECB + checksum + Init XOR."""

from __future__ import annotations

from cryptography.hazmat.decrepit.ciphers.algorithms import Blowfish
from cryptography.hazmat.primitives.ciphers import Cipher, modes

# Статический клиентский ключ Blowfish, которым зашифрован первый пакет Init.
STATIC_BLOWFISH_KEY = bytes([
    0x6B, 0x60, 0xCB, 0x5B, 0x82, 0xCE, 0x90, 0xB1,
    0xCC, 0x2B, 0x6C, 0x55, 0x6C, 0x6C, 0x6C, 0x6C,
])


def _swap_block(block: bytes) -> bytes:
    # aCis BlowfishEngine читает/пишет 32-битные слова little-endian,
    # тогда как стандартный Blowfish (и cryptography) — big-endian.
    return bytes([
        block[3], block[2], block[1], block[0],
        block[7], block[6], block[5], block[4],
    ])


def _bf_process(key: bytes, data: bytes, encrypt: bool) -> bytes:
    if len(data) % 8 != 0:
        raise ValueError(f"Blowfish data length must be multiple of 8, got {len(data)}")
    cipher = Cipher(Blowfish(key), modes.ECB())
    engine = cipher.encryptor() if encrypt else cipher.decryptor()
    out = bytearray()
    for i in range(0, len(data), 8):
        block = _swap_block(data[i:i + 8])
        out.extend(_swap_block(engine.update(block)))
    engine.finalize()
    return bytes(out)


def blowfish_encrypt(key: bytes, data: bytes) -> bytes:
    return _bf_process(key, data, True)


def blowfish_decrypt(key: bytes, data: bytes) -> bytes:
    return _bf_process(key, data, False)


def checksum_xor(data: bytes, offset: int = 0, size: int | None = None) -> int:
    if size is None:
        size = len(data) - offset
    if size & 3 or size <= 4:
        return 0
    chksum = 0
    count = size - 4
    i = offset
    while i < offset + count:
        chksum ^= int.from_bytes(data[i:i + 4], "little")
        i += 4
    return chksum & 0xFFFFFFFF


def verify_checksum(data: bytes, offset: int = 0, size: int | None = None) -> bool:
    if size is None:
        size = len(data) - offset
    if size & 3 or size <= 4:
        return False
    expected = checksum_xor(data, offset, size)
    actual = int.from_bytes(data[offset + size - 4:offset + size], "little")
    return expected == actual


def append_checksum(buf: bytearray, offset: int = 0, size: int | None = None) -> None:
    if size is None:
        size = len(buf) - offset
    chksum = checksum_xor(bytes(buf), offset, size)
    buf[offset + size - 4:offset + size] = chksum.to_bytes(4, "little")


def enc_xor_pass(buf: bytearray, offset: int, size: int, key: int) -> None:
    """XOR-проход Init (как NewCrypt.encXORPass в aCis)."""
    stop = size - 8
    pos = 4 + offset
    ecx = key & 0xFFFFFFFF
    while pos < stop:
        edx = int.from_bytes(buf[pos:pos + 4], "little")
        ecx = (ecx + edx) & 0xFFFFFFFF
        edx ^= ecx
        buf[pos:pos + 4] = edx.to_bytes(4, "little")
        pos += 4
    buf[pos:pos + 4] = ecx.to_bytes(4, "little")


def dec_xor_pass(buf: bytearray, offset: int = 0, size: int | None = None) -> None:
    """Обратный XOR-проход для расшифровки Init."""
    if size is None:
        size = len(buf) - offset
    pos = offset + size - 8
    ecx = int.from_bytes(buf[pos:pos + 4], "little")
    pos -= 4
    while pos >= 4 + offset:
        stored = int.from_bytes(buf[pos:pos + 4], "little")
        edx = stored ^ ecx
        buf[pos:pos + 4] = edx.to_bytes(4, "little")
        ecx = (ecx - edx) & 0xFFFFFFFF
        pos -= 4


def encrypt_init(plain: bytes, xor_key: int) -> bytes:
    """Зашифровать тело Init (для тестов): checksum+xor-место + pad + XOR + static BF."""
    body = bytearray(plain)
    body.extend(b"\x00" * 8)  # checksum + xor key space
    pad = (8 - (len(body) % 8)) % 8
    body.extend(b"\x00" * pad)
    enc_xor_pass(body, 0, len(body), xor_key)
    return blowfish_encrypt(STATIC_BLOWFISH_KEY, bytes(body))


def decrypt_init(cipher: bytes) -> bytes:
    plain = bytearray(blowfish_decrypt(STATIC_BLOWFISH_KEY, cipher))
    dec_xor_pass(plain, 0, len(plain))
    return bytes(plain)


def pad8_with_checksum(payload: bytes) -> bytearray:
    """payload + 4 байта checksum + pad до кратности 8."""
    buf = bytearray(payload)
    buf.extend(b"\x00" * 4)
    pad = (8 - (len(buf) % 8)) % 8
    buf.extend(b"\x00" * pad)
    append_checksum(buf)
    return buf


def encrypt_login(key: bytes, payload: bytes) -> bytes:
    buf = pad8_with_checksum(payload)
    return blowfish_encrypt(key, bytes(buf))


def decrypt_login(key: bytes, cipher: bytes) -> bytes:
    plain = blowfish_decrypt(key, cipher)
    if not verify_checksum(plain):
        raise ValueError("login checksum mismatch")
    return plain
