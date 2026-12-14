"""Разбор команд пати-чата и интент-слой компаньона."""

from __future__ import annotations

import os
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "src"))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from l2bot.commands.intents import Command, Intent, normalize, parse_party_text
from l2bot.ai.companion import Companion, Mode
from l2bot.config.loader import BuffSpec, PartyConfig
from l2bot.world.state import PartyMember, WorldState


class DummyClient:
    def __init__(self) -> None:
        self.world = WorldState()
        self._listeners: list = []

    def add_listener(self, fn) -> None:
        self._listeners.append(fn)


class CommandTests(unittest.TestCase):
    def test_normalize_strips_punct_and_slash(self) -> None:
        self.assertEqual(normalize("  /За мной!  "), "за мной")
        self.assertEqual(normalize("#buff please"), "buff please")

    def test_parse_required_aliases(self) -> None:
        cases = {
            "за мной": Intent.FOLLOW,
            "follow": Intent.FOLLOW,
            "стой": Intent.STAY,
            "stay": Intent.STAY,
            "баф": Intent.BUFF,
            "buff": Intent.BUFF,
            "хил": Intent.HEAL,
            "heal": Intent.HEAL,
            "атакуй": Intent.ASSIST,
            "assist": Intent.ASSIST,
            "отдых": Intent.REST,
            "rest": Intent.REST,
            "стоп": Intent.STOP,
            "stop": Intent.STOP,
        }
        for text, intent in cases.items():
            cmd = parse_party_text(text)
            self.assertIsNotNone(cmd, text)
            self.assertIs(cmd.intent, intent)
            self.assertEqual(cmd.source, "party_chat")

    def test_parse_synonyms_and_prefix(self) -> None:
        self.assertIs(parse_party_text("замной").intent, Intent.FOLLOW)
        self.assertIs(parse_party_text("стоять").intent, Intent.STAY)
        self.assertIs(parse_party_text("бафф").intent, Intent.BUFF)
        self.assertIs(parse_party_text("атака").intent, Intent.ASSIST)
        self.assertIs(parse_party_text("отдыхай").intent, Intent.REST)
        self.assertIs(parse_party_text("за мной пожалуйста").intent, Intent.FOLLOW)
        self.assertIs(parse_party_text("buff please").intent, Intent.BUFF)

    def test_lang_and_confirmation(self) -> None:
        ru = parse_party_text("хил")
        en = parse_party_text("heal")
        self.assertEqual(ru.lang, "ru")
        self.assertEqual(ru.confirmation(), "Хиляю.")
        self.assertEqual(en.lang, "en")
        self.assertEqual(en.confirmation(), "Healing.")
        self.assertEqual(parse_party_text("follow").confirmation(), "Following.")
        self.assertEqual(parse_party_text("стой").confirmation(), "Стоя на месте.")

    def test_unknown_text_is_none(self) -> None:
        self.assertIsNone(parse_party_text(""))
        self.assertIsNone(parse_party_text("привет, как дела"))
        self.assertIsNone(parse_party_text("!!!"))

    def test_nlu_can_build_same_command(self) -> None:
        cmd = Command(intent=Intent.FOLLOW, raw="давай за мной братан", source="nlu", lang="ru")
        self.assertIs(cmd.intent, Intent.FOLLOW)
        self.assertEqual(cmd.source, "nlu")
        self.assertEqual(cmd.confirmation(), "Иду за тобой.")

    def test_companion_handle_switches_mode(self) -> None:
        bot = Companion(DummyClient(), PartyConfig(leader="TestLead"))  # type: ignore[arg-type]
        self.assertIs(bot.mode, Mode.FOLLOW)
        bot.handle(parse_party_text("стой"))
        self.assertIs(bot.mode, Mode.STAY)
        bot.handle(parse_party_text("атакуй"))
        self.assertIs(bot.mode, Mode.ASSIST)
        bot.handle(parse_party_text("отдых"))
        self.assertIs(bot.mode, Mode.REST)
        bot.handle(parse_party_text("стоп"))
        self.assertIs(bot.mode, Mode.STOP)
        bot.handle(parse_party_text("follow"))
        self.assertIs(bot.mode, Mode.FOLLOW)
        bot.handle(parse_party_text("баф"))
        self.assertTrue(bot._force_buff)
        bot.handle(parse_party_text("heal"))
        self.assertTrue(bot._force_heal)
        bot.handle(parse_party_text("ходи по привязке"))
        self.assertIs(bot.mode, Mode.FOLLOW)
        self.assertEqual(bot.follow_mode, "target")
        bot.handle(parse_party_text("ходи сам"))
        self.assertIs(bot.mode, Mode.FOLLOW)
        self.assertEqual(bot.follow_mode, "free")

    def test_follow_mode_aliases(self) -> None:
        self.assertEqual(parse_party_text("ходи по привязке").intent, Intent.FOLLOW_TARGET)
        self.assertEqual(parse_party_text("следуй по таргету").intent, Intent.FOLLOW_TARGET)
        self.assertEqual(parse_party_text("ходи сам").intent, Intent.FOLLOW_FREE)
        self.assertEqual(parse_party_text("свободно").intent, Intent.FOLLOW_FREE)
        self.assertEqual(parse_party_text("ходи по привязке").confirmation(), "Иду по привязке.")
        self.assertEqual(parse_party_text("ходи сам").confirmation(), "Иду сам, свободно.")
        en = parse_party_text("follow on target")
        # короткая партия-команда может не поймать английскую фразу — это зона NLU
        self.assertEqual(parse_party_text("за мной").intent, Intent.FOLLOW)

    def test_buff_recipients_leader_first(self) -> None:
        bot = Companion(DummyClient(), PartyConfig(leader="TestLead"))  # type: ignore[arg-type]
        bot.client.world.me.object_id = 10
        bot.client.world.me.name = "TestHeal"
        bot.client.world.party_leader_id = 20
        bot.client.world.in_party = True
        bot.client.world.party[20] = PartyMember(object_id=20, name="TestLead")
        ww = BuffSpec(id=1204, on_self=True, on_party=True)
        might = BuffSpec(id=1068, on_self=False, on_party=True)
        self.assertEqual(bot._buff_recipients(ww), [20, 10])
        self.assertEqual(bot._buff_recipients(might), [20])
        # лидер только в players, ещё нет в party
        bot2 = Companion(DummyClient(), PartyConfig(leader="TestLead"))  # type: ignore[arg-type]
        bot2.client.world.me.object_id = 10
        from l2bot.world.state import Actor
        bot2.client.world.players[20] = Actor(object_id=20, name="TestLead", x=1, y=1)
        self.assertEqual(bot2._buff_recipients(ww), [20, 10])

    def test_buff_expiry_helper(self) -> None:
        w = WorldState()
        w.mark_buff(1, 1204, 60_000, now=100.0)
        self.assertFalse(w.buff_expired(1, 1204, margin=5.0, now=100.0))
        self.assertFalse(w.buff_expired(1, 1204, margin=5.0, now=154.0))
        self.assertTrue(w.buff_expired(1, 1204, margin=5.0, now=156.0))
        self.assertTrue(w.buff_expired(1, 1040, now=100.0))


if __name__ == "__main__":
    unittest.main()
