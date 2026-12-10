"""Offline checks against the target repository's normal client API and datapack."""
from pathlib import Path
import re
import struct
import unittest

from l2bot.config.loader import load_config
from l2bot.data.mobius import data_root, npc_level
from l2bot.protocol.buffer import PacketReader, PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.protocol.login import LoginSession
from l2bot.protocol.profiles import get_profile, require_loopback


class ProfileTests(unittest.TestCase):
    def test_mobius_normal_entry_frames(self):
        p = get_profile("mobius")
        key = bytes(128)
        self.assertEqual(p.auth_login(key, 123), b"\0" + key + struct.pack("<I", 123))
        self.assertEqual(p.server_list(1, 2), struct.pack("<BIIB", 5, 1, 2, 4))
        self.assertEqual(p.enter_world(), b"\x03" + bytes(104))
        self.assertEqual(get_profile("acis").enter_world(), b"\x03")

    def test_scope_is_same_computer(self):
        self.assertEqual(require_loopback("localhost"), "127.0.0.1")
        self.assertEqual(require_loopback("::1"), "::1")
        for target in ("0.0.0.0", "192.0.2.1", "example.invalid"):
            with self.subTest(target=target), self.assertRaises(ValueError):
                require_loopback(target)

    def test_example_does_not_ship_credentials(self):
        cfg = load_config(Path(__file__).parents[1] / "config/mobius.yaml.example")
        self.assertEqual((cfg.server, cfg.login_port, cfg.protocol), ("mobius", 2106, 746))
        self.assertFalse(cfg.account or cfg.password)

    def test_q409_ids_from_target_datapack(self):
        q = data_root() / "scripts/quests/Q00409_PathOfTheElvenOracle"
        src = (q / "Q00409_PathOfTheElvenOracle.java").read_text()
        ids = {int(v) for v in re.findall(r"static final int \w+\s*=\s*(\d+);", src)}
        self.assertTrue({30293, 30424, 30428, 1231, 1232, 1233, 1234, 1235, 1236, 1275} <= ids)
        self.assertTrue((q / "30293-01.htm").is_file())
        self.assertGreater(npc_level(20545), 0)


class CharacterOrderTests(unittest.IsolatedAsyncioTestCase):
    async def test_mobius_list_before_create_ok_is_not_discarded(self):
        client = GameClient(LoginSession("", 0, 0, 0, 0, "127.0.0.1", 7777, 1, "mobius"))
        sent = []

        async def send(packet):
            sent.append(packet)
            if packet[0] == 0x0E:
                client._dispatch(0x17, bytes([0x17]))
            if packet[0] == 0x0B:
                client._on_char_select(PacketReader(PacketWriter().d(0).to_bytes()))
                client._on_create_ok(PacketReader(b""))

        client._send = send
        client._char_list_event.set()  # Old list must not satisfy the new-character request.
        self.assertTrue(await client.create_character("Fixture", timeout=0.2))
        self.assertEqual([packet[0] for packet in sent], [0x0E, 0x0B])
        self.assertEqual(await client.wait_char_list(0.2), [])
