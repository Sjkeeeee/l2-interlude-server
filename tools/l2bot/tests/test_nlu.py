"""Свободный текст пати-чата: правила, сленг, нечёткий разбор, цепочки, JSON LLM."""

from __future__ import annotations

import os
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "src"))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from l2bot.commands.intents import Intent
from l2bot.commands.nlu import format_reply, understand, unknown_reply, split_clauses
from l2bot.commands.ollama_nlu import _parse_whitelist


def intents(text: str) -> list[Intent]:
    return [c.intent for c in understand(text)]


class UnderstandTests(unittest.TestCase):
    def test_spec_examples(self) -> None:
        self.assertEqual(intents("бафни меня и иди к тем мобам"), [Intent.BUFF, Intent.ASSIST])
        self.assertEqual(intents("подлечи"), [Intent.HEAL])
        self.assertEqual(intents("бей что я бью"), [Intent.ASSIST])
        self.assertEqual(intents("жди тут"), [Intent.STAY])

    def test_russian_buff_slang(self) -> None:
        for text in (
            "бафни",
            "бафани",
            "баффни меня",
            "набаффай",
            "пробаффай",
            "кинь баф",
            "кинь бафы",
            "раздай бафы",
            "бафнись",
            "бафай",
            "баф",
            "бафф",
        ):
            self.assertEqual(intents(text), [Intent.BUFF], text)

    def test_russian_heal_slang(self) -> None:
        for text in (
            "подлечи",
            "подхиль",
            "хильни",
            "вылечи",
            "хиль меня",
            "подлечи меня",
            "хильни нас",
            "хиль",
            "хил",
            "подхилюй",
        ):
            self.assertEqual(intents(text), [Intent.HEAL], text)

    def test_russian_assist_slang(self) -> None:
        for text in (
            "бей что я бью",
            "бей то что я бью",
            "бей мою цель",
            "атакуй мою цель",
            "бей с меня",
            "помоги бить",
            "дамажь",
            "в бой",
            "по мобу",
            "бей мобов",
            "иди к тем мобам",
            "атакуй",
        ):
            self.assertEqual(intents(text), [Intent.ASSIST], text)

    def test_russian_stay_follow_rest_stop(self) -> None:
        for text in ("жди тут", "жди здесь", "стой тут", "постой", "никуда не уходи", "не двигайся", "стой"):
            self.assertEqual(intents(text), [Intent.STAY], text)
        for text in ("за мной", "иди за мной", "пошли", "погнали", "ко мне", "следуй за мной", "давай за мной"):
            self.assertEqual(intents(text), [Intent.FOLLOW], text)
        for text in ("отдохни", "сядь", "присядь", "восстанавливайся", "садись", "отдых"):
            self.assertEqual(intents(text), [Intent.REST], text)
        for text in ("хватит", "прекрати", "перестань", "достаточно", "стоп", "не делай"):
            self.assertEqual(intents(text), [Intent.STOP], text)

    def test_english_phrasings(self) -> None:
        self.assertEqual(intents("buff me"), [Intent.BUFF])
        self.assertEqual(intents("rebuff"), [Intent.BUFF])
        self.assertEqual(intents("heal me"), [Intent.HEAL])
        self.assertEqual(intents("heal up"), [Intent.HEAL])
        self.assertEqual(intents("hit what I hit"), [Intent.ASSIST])
        self.assertEqual(intents("attack my target"), [Intent.ASSIST])
        self.assertEqual(intents("go to those mobs"), [Intent.ASSIST])
        self.assertEqual(intents("wait here"), [Intent.STAY])
        self.assertEqual(intents("stay here"), [Intent.STAY])
        self.assertEqual(intents("follow me"), [Intent.FOLLOW])
        self.assertEqual(intents("come with me"), [Intent.FOLLOW])
        self.assertEqual(intents("sit down"), [Intent.REST])
        self.assertEqual(intents("take a rest"), [Intent.REST])
        self.assertEqual(intents("stop it"), [Intent.STOP])
        self.assertEqual(intents("halt"), [Intent.STOP])

    def test_sequences(self) -> None:
        self.assertEqual(intents("подлечи и стой"), [Intent.HEAL, Intent.STAY])
        self.assertEqual(intents("buff me and follow"), [Intent.BUFF, Intent.FOLLOW])
        self.assertEqual(intents("хиль, потом за мной"), [Intent.HEAL, Intent.FOLLOW])
        self.assertEqual(intents("stay here and rest"), [Intent.STAY, Intent.REST])
        self.assertEqual(intents("бафни нас, затем бей что я бью"), [Intent.BUFF, Intent.ASSIST])

    def test_fuzzy(self) -> None:
        # опечатки рядом с известными фразами
        self.assertEqual(intents("подлеч"), [Intent.HEAL])
        self.assertEqual(intents("бафнни"), [Intent.BUFF])
        self.assertEqual(intents("folow"), [Intent.FOLLOW])

    def test_follow_modes(self) -> None:
        for text in ("ходи по привязке", "следуй по таргету", "по привязке", "follow by target"):
            self.assertEqual(intents(text), [Intent.FOLLOW_TARGET], text)
        for text in ("ходи сам", "ходи свободно", "свободно", "free run"):
            self.assertEqual(intents(text), [Intent.FOLLOW_FREE], text)
        # обычное «за мной» не переключается в режим привязки
        self.assertEqual(intents("иди за мной"), [Intent.FOLLOW])
        self.assertEqual(format_reply(understand("ходи по привязке")), "Иду по привязке.")
        self.assertEqual(format_reply(understand("ходи сам")), "Иду сам, свободно.")

    def test_unknown_and_reply(self) -> None:
        self.assertEqual(intents("привет, как дела"), [])
        self.assertEqual(intents(""), [])
        self.assertIn("перефразируй", unknown_reply("что это такое"))
        self.assertIn("rephrase", unknown_reply("what is this"))

    def test_format_reply_sequence(self) -> None:
        cmds = understand("бафни меня и иди к тем мобам")
        self.assertEqual(format_reply(cmds), "Бафаю и бью твою цель.")
        en = understand("heal me and follow")
        self.assertEqual(format_reply(en), "Healing and on my way.")

    def test_split_clauses(self) -> None:
        self.assertEqual(split_clauses("бафни меня и иди к тем мобам"), ["бафни меня", "иди к тем мобам"])

    def test_ollama_json_whitelist(self) -> None:
        cmds = _parse_whitelist('{"intents":["buff","follow"],"lang":"ru"}', "бафни и за мной")
        self.assertEqual([c.intent for c in cmds], [Intent.BUFF, Intent.FOLLOW])
        self.assertTrue(all(c.source == "ollama" for c in cmds))
        # мусор и неизвестные интенты отбрасываются
        self.assertEqual(_parse_whitelist('{"intents":["explode","heal"],"lang":"en"}', "boom heal"),
                         _parse_whitelist('{"intents":["heal"],"lang":"en"}', "boom heal"))
        self.assertEqual(_parse_whitelist('{"intents":[],"lang":"ru"}', "??"), [])
        self.assertEqual(_parse_whitelist("not json at all", "x"), [])

    def test_ollama_rejects_malformed_or_unlisted_intents(self) -> None:
        for content in (
            '{"intents":{"stop": true}}',
            '{"intents":42}',
            '{"intents":["craft","run_macro","quest_go",{"name":"stay"}]}',
            '{"intents":[],"intent":"stay"}',
        ):
            with self.subTest(content=content):
                self.assertEqual(_parse_whitelist(content, "dummy"), [])
        self.assertEqual(_parse_whitelist('{"intent":"stay"}', "dummy")[0].intent, Intent.STAY)

    def test_source_is_nlu(self) -> None:
        cmd = understand("подлечи")[0]
        self.assertEqual(cmd.source, "nlu")
        self.assertEqual(cmd.lang, "ru")


if __name__ == "__main__":
    unittest.main()
