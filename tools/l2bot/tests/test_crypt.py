"""Автотесты криптографии логин- и game-протокола."""

from __future__ import annotations

import os
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "src"))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from l2bot.protocol.game_crypt import STATIC_KEY_TAIL, GameCrypt, compose_key
from l2bot.protocol.login_crypt import (
    STATIC_BLOWFISH_KEY,
    append_checksum,
    blowfish_decrypt,
    blowfish_encrypt,
    checksum_xor,
    dec_xor_pass,
    decrypt_init,
    decrypt_login,
    enc_xor_pass,
    encrypt_init,
    encrypt_login,
    verify_checksum,
)
from l2bot.protocol.rsa_login import encrypt_credentials, scramble_modulus, unscramble_modulus


class ChecksumTests(unittest.TestCase):
    def test_append_and_verify(self) -> None:
        buf = bytearray(b"\x07\x01\x02\x03\x04\x05\x06\x07" + b"\x00" * 8)
        # pad already 16 bytes
        append_checksum(buf)
        self.assertTrue(verify_checksum(buf))
        buf[0] ^= 0xFF
        self.assertFalse(verify_checksum(buf))

    def test_checksum_known(self) -> None:
        data = bytes([1, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0])
        self.assertEqual(checksum_xor(data), 1 ^ 2)


class XorPassTests(unittest.TestCase):
    def test_roundtrip(self) -> None:
        payload = bytearray(b"INITDATA!!" + os.urandom(40))
        # size must be multiple of 8 and > 8
        while len(payload) % 8:
            payload.append(0)
        original = bytes(payload)
        key = 0xA1B2C3D4
        enc_xor_pass(payload, 0, len(payload), key)
        self.assertNotEqual(bytes(payload), original)
        dec_xor_pass(payload, 0, len(payload))
        # байты 0..3 и последние 8 не обязаны совпасть с исходными (ключ/резерв)
        self.assertEqual(payload[4:-8], original[4:-8])


class InitCryptTests(unittest.TestCase):
    def test_init_roundtrip(self) -> None:
        # имитация Init: opcode + session + proto + 128 + 16 + 16 + 0
        from l2bot.protocol.buffer import PacketWriter

        w = PacketWriter()
        w.c(0x00).d(0x11223344).d(0x0000C621)
        w.b(os.urandom(128))
        w.b(b"\x00" * 16)
        w.b(os.urandom(16))
        w.c(0)
        plain = w.to_bytes()
        cipher = encrypt_init(plain, xor_key=0x55667788)
        self.assertNotEqual(cipher, plain)
        recovered = decrypt_init(cipher)
        self.assertEqual(recovered[0], 0x00)
        self.assertEqual(int.from_bytes(recovered[1:5], "little"), 0x11223344)
        self.assertEqual(recovered[9:9 + 128], plain[9:9 + 128])


class LoginSessionCryptTests(unittest.TestCase):
    def test_encrypt_decrypt(self) -> None:
        key = os.urandom(16)
        payload = bytes([0x07, 0x44, 0x33, 0x22, 0x11, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0])
        cipher = encrypt_login(key, payload)
        self.assertEqual(len(cipher) % 8, 0)
        plain = decrypt_login(key, cipher)
        self.assertEqual(plain[0], 0x07)
        self.assertEqual(plain[1:5], bytes([0x44, 0x33, 0x22, 0x11]))


class GameCryptTests(unittest.TestCase):
    def test_compose_key(self) -> None:
        dyn = bytes(range(8))
        key = compose_key(dyn)
        self.assertEqual(len(key), 16)
        self.assertEqual(key[:8], dyn)
        self.assertEqual(key[8:], STATIC_KEY_TAIL)

    def test_encrypt_decrypt_and_key_bump(self) -> None:
        key = compose_key(bytes([1, 2, 3, 4, 5, 6, 7, 8]))
        enc = GameCrypt()
        dec = GameCrypt()
        enc.set_key(key)
        dec.set_key(key)
        original = bytearray(b"\x08test-payload-0123456789")
        work = bytearray(original)
        enc.encrypt(work)
        self.assertNotEqual(bytes(work), bytes(original))
        dec.decrypt(work)
        self.assertEqual(bytes(work), bytes(original))
        # второй пакет тоже должен сходиться (ключ инкрементируется)
        p2 = bytearray(b"\x03\x00\x00\x00\x00")
        w2 = bytearray(p2)
        enc.encrypt(w2)
        dec.decrypt(w2)
        self.assertEqual(bytes(w2), bytes(p2))

    def test_disabled_is_noop(self) -> None:
        c = GameCrypt()
        data = bytearray(b"\x00\x01\x02\x03")
        c.encrypt(data)
        self.assertEqual(bytes(data), b"\x00\x01\x02\x03")


class RsaScrambleTests(unittest.TestCase):
    def test_unscramble_inverse(self) -> None:
        original = os.urandom(128)
        scrambled = scramble_modulus(original)
        self.assertNotEqual(scrambled, original)
        self.assertEqual(unscramble_modulus(scrambled), original)

    def test_encrypt_credentials_block_size(self) -> None:
        # 1024-bit modulus from a known pair is not needed: use a random odd modulus-like integer.
        n = int.from_bytes(b"\x80" + os.urandom(127), "big") | 1
        mod = n.to_bytes(128, "big")
        cipher = encrypt_credentials(mod, "TestUser", "secret")
        self.assertEqual(len(cipher), 128)
        self.assertNotEqual(cipher, b"\x00" * 128)


if __name__ == "__main__":
    unittest.main()

class L2BlowfishTests(unittest.TestCase):
    def test_acis_vector(self) -> None:
        # Вектор получен вызовом aCis NewCrypt на JDK 21 (статический ключ Init).
        pt = bytes(range(8))
        ct = bytes.fromhex("458ef8cb40966a79")
        self.assertEqual(blowfish_encrypt(STATIC_BLOWFISH_KEY, pt), ct)
        self.assertEqual(blowfish_decrypt(STATIC_BLOWFISH_KEY, ct), pt)
