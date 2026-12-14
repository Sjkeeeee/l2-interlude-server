"""Offline checks against the target repository's normal client API and datapack."""
from pathlib import Path
import re
import struct
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from l2bot.ai.quester import _dialog_link
from l2bot.config.loader import load_config
from l2bot.data.mobius import data_root, gatekeeper_routes, npc_level, server_bypass_interval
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

    def test_quest_list_keeps_mobius_rank_and_decodes_only_marked_mobius_flags(self):
        for profile, value, expected in (
            ("mobius", 3, 3), ("mobius", 7, 7), ("mobius", 0x80000007, 3), ("acis", 7, 3),
        ):
            with self.subTest(profile=profile, value=value):
                client = GameClient(LoginSession("", 0, 0, 0, 0, "127.0.0.1", 7777, 1, profile))
                client._on_quest_list(PacketReader(struct.pack("<HII", 1, 409, value)))
                self.assertEqual(client.world.quest_cond(409), expected)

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

    def test_mobius_q409_accepts_the_link_sent_by_manuel(self):
        acis_script = "Q409_PathToAnElvenOracle"
        script = get_profile("mobius").quest_script(409, acis_script)
        page = data_root() / "scripts/quests" / script / "30293-01.htm"
        html = page.read_text(encoding="utf-8")
        self.assertEqual(
            _dialog_link('<a action="bypass -h Script">Quest</a>', 100, script, ["30293-05.htm"], (), set()),
            ("Script", False),
        )
        self.assertEqual(
            _dialog_link(html, 100, script, ["30293-05.htm"], (), set()),
            (f"Script {script} 30293-05.htm", True),
        )
        self.assertIsNone(_dialog_link(html, 100, acis_script, ["30293-05.htm"], (), set()))
        self.assertEqual(get_profile("acis").quest_script(409, acis_script), acis_script)

    def test_mobius_q409_uses_raymonds_first_class_transfer_dialog(self):
        script = "ElfHumanWizardChange1"
        root = data_root()
        pages = (
            (root / "html/villagemaster/30289.htm", f"Script {script}", False),
            (root / "scripts/village_master" / script / "30289-08.htm", f"Script {script} 30289-12.htm", False),
            (root / "scripts/village_master" / script / "30289-12.htm", f"Script {script} 29", True),
        )
        for file, command, terminal in pages:
            with self.subTest(page=file.name):
                self.assertEqual(
                    _dialog_link(file.read_text(encoding="utf-8"), 100, script, ["29"], ["30289-12.htm"], set()),
                    (command, terminal),
                )

    def test_mobius_user_info_distinguishes_base_class_and_subclass(self):
        session = LoginSession("", 0, 0, 0, 0, "127.0.0.1", 7777, 1, "mobius")
        client = GameClient(session)
        base_class = 27
        header = PacketWriter().b(bytes(5 * 4)).s("Fixture")
        header.d(1).d(0).d(base_class).d(40).q(0)
        header.b(bytes(6 * 4)).d(200).d(150).d(80).d(70)
        tail = PacketWriter().b(bytes(4 * 4 + 34 * 4))  # SP, weight, weapon, paperdoll
        tail.b(bytes(14 * 2 + 4 + 12 * 2 + 4 + 4 * 2))  # augmentation
        tail.b(bytes(12 * 4 + 8 * 4 + 4 * 8 + 4 * 4)).s("")
        tail.b(bytes(5 * 4 + 3 + 2 * 4)).h(0)  # clan, store, PvP, no cubics
        tail.b(bytes(1 + 4 + 1 + 4 + 2 * 2 + 4)).h(80)
        for active_class, expected in ((base_class, True), (16, False)):
            with self.subTest(active_class=active_class):
                class_and_cp = PacketWriter().d(active_class).d(0).d(25).d(20).to_bytes()
                data = header.to_bytes() + tail.to_bytes() + class_and_cp
                client._on_user_info(PacketReader(data))
                self.assertEqual(client.world.on_base_class, expected)
        client._on_user_info(PacketReader(header.to_bytes()))
        self.assertFalse(client.world.on_base_class)

    def test_mobius_free_town_route_uses_native_normal_index(self):
        routes = gatekeeper_routes(-13550, 121541, -92310, 154223, {}, level=20, on_base_class=True, better_than_walk=True)
        self.assertTrue(routes)
        first = routes[0]
        self.assertEqual((first.gatekeeper.npc_id, first.dest.desc), (30256, "The Village of Gludin"))
        self.assertEqual((first.dest.typ, first.dest.index, first.dest.price_count), ("MOBIUS_NORMAL", 8, 0))
        self.assertFalse(gatekeeper_routes(
            -13550, 121541, -92310, 154223, {}, level=41, on_base_class=True, better_than_walk=True,
        ))

    def test_mobius_free_teleport_at_level_40_requires_base_class(self):
        points = (-13550, 121541, -92310, 154223)
        options = dict(level=40, better_than_walk=True)
        free_routes = gatekeeper_routes(*points, {}, on_base_class=True, **options)
        self.assertTrue(free_routes)
        self.assertEqual(free_routes[0].dest.price_count, 0)
        self.assertFalse(gatekeeper_routes(*points, {}, on_base_class=False, **options))
        paid_routes = gatekeeper_routes(*points, {57: 100_000}, on_base_class=False, **options)
        self.assertTrue(paid_routes)
        self.assertGreater(paid_routes[0].dest.price_count, 0)

    def test_mobius_bypass_interval_uses_game_ticks(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            config = root / "config"
            config.mkdir()
            (config / "FloodProtector.ini").write_text(
                "FloodProtectorServerBypassInterval = 7\n", encoding="utf-8",
            )
            with patch.dict("os.environ", {"L2_MOBIUS_DATAPACK": str(root / "data")}):
                self.assertEqual(server_bypass_interval(), 0.7)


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
