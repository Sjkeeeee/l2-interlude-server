"""Сборка/разборка scrambled RSA-модуля и шифрование логина (RSA/ECB/nopadding)."""

from __future__ import annotations

RSA_EXPONENT = 65537


def scramble_modulus(modulus: bytes) -> bytes:
    if len(modulus) == 0x81 and modulus[0] == 0x00:
        modulus = modulus[1:]
    if len(modulus) != 0x80:
        raise ValueError(f"RSA modulus must be 128 bytes, got {len(modulus)}")
    m = bytearray(modulus)
    for i in range(4):
        m[i], m[0x4D + i] = m[0x4D + i], m[i]
    for i in range(0x40):
        m[i] ^= m[0x40 + i]
    for i in range(4):
        m[0x0D + i] ^= m[0x34 + i]
    for i in range(0x40):
        m[0x40 + i] ^= m[i]
    return bytes(m)


def unscramble_modulus(scrambled: bytes) -> bytes:
    if len(scrambled) != 0x80:
        raise ValueError(f"scrambled modulus must be 128 bytes, got {len(scrambled)}")
    m = bytearray(scrambled)
    for i in range(0x40):
        m[0x40 + i] ^= m[i]
    for i in range(4):
        m[0x0D + i] ^= m[0x34 + i]
    for i in range(0x40):
        m[i] ^= m[0x40 + i]
    for i in range(4):
        m[i], m[0x4D + i] = m[0x4D + i], m[i]
    return bytes(m)


def encrypt_credentials(modulus: bytes, login: str, password: str) -> bytes:
    """128-байтовый блок: логин с 0x5E (14 байт), пароль с 0x6C (16 байт)."""
    block = bytearray(128)
    user = login.lower().encode("ascii")[:14]
    pwd = password.encode("ascii")[:16]
    block[0x5E:0x5E + len(user)] = user
    block[0x6C:0x6C + len(pwd)] = pwd
    n = int.from_bytes(modulus, "big")
    cipher = pow(int.from_bytes(block, "big"), RSA_EXPONENT, n)
    return cipher.to_bytes(128, "big")
