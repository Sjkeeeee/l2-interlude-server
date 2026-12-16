"""Режим fresh, фильтр скиллов, тренеры datapack, разбор AcquireSkillList."""

from __future__ import annotations

import unittest
from pathlib import Path

from l2bot.ai.companion import Companion, DEFAULT_ATTACK_SKILLS
from l2bot.commands.intents import Intent, parse_party_text
from l2bot.config.loader import PartyConfig, load_config
from l2bot.config.party_file import load_party_setup
from l2bot.data.levels import exp_percent, exp_table
from l2bot.data.trainers import nearest_trainer, trainer_in_town
from l2bot.protocol import opcodes as op
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import SkillKnown
from sim.acis_fixture import requires_acis_datapack


ROOT = Path(__file__).resolve().parents[1]


class DummyClient:
    def __init__(self) -> None:
        from l2bot.world.state import WorldState
        self.world = WorldState()
        self.world.me.name = "Heal"
        self.world.me.level = 1
        self.world.me.class_id = 25

    def add_listener(self, fn) -> None:
        pass


class StartModeTests(unittest.TestCase):
    def test_default_is_fresh(self) -> None:
        cfg = load_config(ROOT / "config" / "companion.yaml.example")
        self.assertEqual(cfg.start_mode, "fresh")
        # companion.yaml может содержать learn_skills: auto → auto_full; иначе ask
        self.assertIn(cfg.party.learn_skills, {"ask", "auto_full", "off"})
        self.assertTrue(cfg.party.solo_level)

    def test_test_mode_alias(self) -> None:
        # значения по умолчанию в коде; companion.yaml не обязан содержать ключ
        from l2bot.config.loader import _norm_start_mode, _norm_learn_skills
        self.assertEqual(_norm_start_mode(None), "fresh")
        self.assertEqual(_norm_start_mode("TEST"), "test")
        self.assertEqual(_norm_learn_skills("off"), "off")
        self.assertEqual(_norm_learn_skills("command"), "ask")
        self.assertEqual(_norm_learn_skills("ask"), "ask")
        self.assertEqual(_norm_learn_skills("auto"), "auto_full")
        self.assertEqual(_norm_learn_skills("auto_full"), "auto_full")
        self.assertEqual(_norm_learn_skills(None), "ask")

    def test_party_file_defaults_fresh(self) -> None:
        setup = load_party_setup(ROOT / "config" / "party.yaml.example")
        self.assertEqual(setup.start_mode, "fresh")
        for bot in setup.bots:
            self.assertEqual(bot.cfg.start_mode, "fresh")


class SkillFilterTests(unittest.TestCase):
    def test_unknown_heal_is_skipped(self) -> None:
        bot = Companion(DummyClient(), PartyConfig(leader="TestLead", heals=[]))  # type: ignore[arg-type]
        # конфиг с хилом, которого нет в SkillList
        from l2bot.config.loader import HealSpec, BuffSpec
        bot.config.heals = [HealSpec(id=1011)]
        bot.config.buffs = [BuffSpec(id=1040)]
        self.assertFalse(bot.client.world.has_skill(1011))
        self.assertFalse(bot.client.world.has_skill(1040))

    def test_known_skill_helper(self) -> None:
        bot = Companion(DummyClient(), PartyConfig(leader="TestLead"))  # type: ignore[arg-type]
        bot.client.world.skills[1177] = SkillKnown(1177, 1)
        self.assertTrue(bot.client.world.has_skill(1177))
        self.assertFalse(bot.client.world.has_skill(1011))
        ids = {s.id for s in bot._attack_specs()}
        self.assertIn(1177, ids)

    def test_learn_command(self) -> None:
        cmd = parse_party_text("иди учи скиллы")
        self.assertIsNotNone(cmd)
        self.assertEqual(cmd.intent, Intent.LEARN)
        bot = Companion(DummyClient(), PartyConfig(leader="TestLead"))  # type: ignore[arg-type]
        text = bot.handle(cmd)
        self.assertTrue(bot._force_learn)
        self.assertIn("учи", text.lower())


class TrainerDataTests(unittest.TestCase):
    @requires_acis_datapack
    def test_esrandell_near_elf_spawn(self) -> None:
        # спавн эльфийского мистика ~46045, 41251; тренер Esrandell 45919, 52414
        t = nearest_trainer(25, 46045, 41251)
        self.assertIsNotNone(t)
        self.assertIn(25, t.classes)
        # в деревне эльфов: Greenis (30157) или Esrandell (30158)
        self.assertIn(t.npc_id, {30157, 30158})
        self.assertTrue(trainer_in_town(25, 46045, 41251) is not None)
        # Talking Island далеко — это другой город
        far = trainer_in_town(25, -70980, 258465, radius=25000)
        self.assertIsNone(far)

    def test_exp_percent(self) -> None:
        table = exp_table()
        self.assertEqual(table[1], 0)
        self.assertGreater(table[7], table[2])
        self.assertAlmostEqual(exp_percent(1, 0), 0.0)
        mid = (table[2] + table[3]) // 2
        pct = exp_percent(2, mid)
        self.assertGreater(pct, 40)
        self.assertLess(pct, 70)


class AcquireParseTests(unittest.TestCase):
    def test_opcodes(self) -> None:
        self.assertEqual(op.S_ACQUIRE_SKILL_LIST, 0x8A)
        self.assertEqual(op.C_REQUEST_ACQUIRE_SKILL, 0x6C)
        self.assertEqual(op.C_REQUEST_BYPASS, 0x21)
        self.assertEqual(op.S_NPC_HTML, 0x0F)

    def test_parse_acquire_list(self) -> None:
        w = PacketWriter()
        w.c(op.S_ACQUIRE_SKILL_LIST)
        w.d(0)  # usual
        w.d(1)
        w.d(1011); w.d(1); w.d(1); w.d(170); w.d(0)
        data = w.to_bytes()
        # GameClient._dispatch expects body including opcode
        class Sess:
            account = "x"
            play_ok1 = play_ok2 = login_ok1 = login_ok2 = 0
            game_host = "127.0.0.1"
            game_port = 7777
        client = GameClient(Sess())  # type: ignore[arg-type]
        client._dispatch(op.S_ACQUIRE_SKILL_LIST, data)
        self.assertEqual(len(client.world.acquire_skills), 1)
        offer = client.world.acquire_skills[0]
        self.assertEqual(offer.skill_id, 1011)
        self.assertEqual(offer.level, 1)
        self.assertEqual(offer.sp_cost, 170)


if __name__ == "__main__":
    unittest.main()
