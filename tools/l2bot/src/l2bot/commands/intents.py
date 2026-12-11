"""Интенты компаньона. Разбор чата отделён от исполнения: позже NLU/LLM может
собрать тот же Command из свободного текста и отдать в CommandHandler."""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from enum import Enum
from typing import Any


class Intent(Enum):
    FOLLOW = "follow"
    FOLLOW_TARGET = "follow_target"
    FOLLOW_FREE = "follow_free"
    STAY = "stay"
    BUFF = "buff"
    HEAL = "heal"
    ASSIST = "assist"
    REST = "rest"
    STAND = "stand"
    STOP = "stop"
    LEARN = "learn"
    SHOP = "shop"
    WHERE_TO_HUNT = "where_to_hunt"
    QUEST = "quest"
    QUEST_GO = "quest_go"
    STANCE = "stance"
    CRAFT = "craft"
    PET_SUMMON = "pet_summon"
    PET_DISMISS = "pet_dismiss"
    RUN_MACRO = "run_macro"


# Короткие подтверждения: язык берётся из исходной фразы.
CONFIRMATIONS: dict[Intent, dict[str, str]] = {
    Intent.FOLLOW: {"ru": "Иду за тобой.", "en": "Following."},
    Intent.FOLLOW_TARGET: {"ru": "Иду по привязке.", "en": "Following on target."},
    Intent.FOLLOW_FREE: {"ru": "Иду сам, свободно.", "en": "Free running."},
    Intent.STAY: {"ru": "Стоя на месте.", "en": "Staying."},
    Intent.BUFF: {"ru": "Бафаю.", "en": "Buffing."},
    Intent.HEAL: {"ru": "Хиляю.", "en": "Healing."},
    Intent.ASSIST: {"ru": "Атакую твою цель.", "en": "Assisting."},
    Intent.REST: {"ru": "Отдыхаю.", "en": "Resting."},
    Intent.STAND: {"ru": "Встаю.", "en": "Standing up."},
    Intent.STOP: {"ru": "Стоп.", "en": "Stopped."},
    Intent.LEARN: {"ru": "Иду учить скиллы.", "en": "Going to learn skills."},
    Intent.SHOP: {"ru": "Иду закупиться, как будет безопасно.", "en": "Going shopping when it is safe."},
    Intent.WHERE_TO_HUNT: {"ru": "Сейчас подумаю, где качаться.", "en": "Looking up hunting zones."},
    Intent.QUEST: {"ru": "Сейчас скажу, как квест.", "en": "Checking quest progress."},
    Intent.QUEST_GO: {"ru": "Иду на квест на профессию, как будет безопасно.", "en": "Going on the profession quest when it is safe."},
    Intent.STANCE: {"ru": "Проверю стойку.", "en": "Checking stance."},
    Intent.CRAFT: {"ru": "Проверю рецепт и материалы.", "en": "Checking recipe and ingredients."},
    Intent.PET_SUMMON: {"ru": "Запросил призыв питомца.", "en": "Pet summon requested."},
    Intent.PET_DISMISS: {"ru": "Запросил отзыв питомца.", "en": "Pet dismissal requested."},
    Intent.RUN_MACRO: {"ru": "Запускаю макрос.", "en": "Starting macro."},
}

# Нормализованная фраза (нижний регистр, без знаков) → интент.
# Двуязычные алиасы из ТЗ плюс пара близких синонимов.
ALIASES: dict[str, Intent] = {
    "за мной": Intent.FOLLOW,
    "замной": Intent.FOLLOW,
    "follow": Intent.FOLLOW,
    "ходи по привязке": Intent.FOLLOW_TARGET,
    "следуй по таргету": Intent.FOLLOW_TARGET,
    "следуй по цели": Intent.FOLLOW_TARGET,
    "иди по привязке": Intent.FOLLOW_TARGET,
    "по привязке": Intent.FOLLOW_TARGET,
    "по таргету": Intent.FOLLOW_TARGET,
    "ходи сам": Intent.FOLLOW_FREE,
    "ходи свободно": Intent.FOLLOW_FREE,
    "иди сам": Intent.FOLLOW_FREE,
    "свободно": Intent.FOLLOW_FREE,
    "follow by target": Intent.FOLLOW_TARGET,
    "follow on target": Intent.FOLLOW_TARGET,
    "follow target": Intent.FOLLOW_TARGET,
    "free run": Intent.FOLLOW_FREE,
    "free follow": Intent.FOLLOW_FREE,
    "стой": Intent.STAY,
    "стоять": Intent.STAY,
    "stay": Intent.STAY,
    "баф": Intent.BUFF,
    "бафф": Intent.BUFF,
    "buff": Intent.BUFF,
    "хил": Intent.HEAL,
    "heal": Intent.HEAL,
    "атакуй": Intent.ASSIST,
    "атака": Intent.ASSIST,
    "assist": Intent.ASSIST,
    "отдых": Intent.REST,
    "отдыхай": Intent.REST,
    "сядь": Intent.REST,
    "сесть": Intent.REST,
    "rest": Intent.REST,
    "встань": Intent.STAND,
    "встать": Intent.STAND,
    "stand": Intent.STAND,
    "stand up": Intent.STAND,
    "стоп": Intent.STOP,
    "иди учи скиллы": Intent.LEARN,
    "иди учиться": Intent.LEARN,
    "учи скиллы": Intent.LEARN,
    "выучи скиллы": Intent.LEARN,
    "учить скиллы": Intent.LEARN,
    "learn skills": Intent.LEARN,
    "learn skill": Intent.LEARN,
    "закупись": Intent.SHOP,
    "закупи": Intent.SHOP,
    "докупи": Intent.SHOP,
    "докупись": Intent.SHOP,
    "buy": Intent.SHOP,
    "магазин": Intent.SHOP,
    "где качаться": Intent.WHERE_TO_HUNT,
    "куда качаться": Intent.WHERE_TO_HUNT,
    "где качатся": Intent.WHERE_TO_HUNT,
    "where to hunt": Intent.WHERE_TO_HUNT,
    "hunt zone": Intent.WHERE_TO_HUNT,
    "квест": Intent.QUEST,
    "профа": Intent.QUEST,
    "профессия": Intent.QUEST,
    "quest": Intent.QUEST,
    "иди на квест": Intent.QUEST_GO,
    "идти на квест": Intent.QUEST_GO,
    "делай квест": Intent.QUEST_GO,
    "квест на профессию": Intent.QUEST_GO,
    "go quest": Intent.QUEST_GO,
    "go profession": Intent.QUEST_GO,
    "go learn": Intent.LEARN,
    "stop": Intent.STOP,
}


@dataclass(slots=True)
class Command:
    intent: Intent
    raw: str = ""
    source: str = "party_chat"  # party_chat | nlu | api
    lang: str = "ru"
    slots: dict[str, Any] = field(default_factory=dict)

    def confirmation(self) -> str:
        if self.slots.get("say"):
            return str(self.slots["say"])
        pack = CONFIRMATIONS[self.intent]
        return pack.get(self.lang, pack["ru"])


_PUNCT = re.compile(r"[\"'`.,!?:;…]+", re.UNICODE)
_SPACE = re.compile(r"\s+")
MACRO_NAME = r"[a-zа-яё0-9][a-zа-яё0-9_-]{0,47}"
_PET_ORDERS = {
    "призови питомца": Intent.PET_SUMMON, "summon pet": Intent.PET_SUMMON,
    "отзови питомца": Intent.PET_DISMISS, "dismiss pet": Intent.PET_DISMISS,
}


def normalize(text: str) -> str:
    t = text.strip().lower()
    t = t.lstrip("#/.").strip()
    t = _PUNCT.sub(" ", t)
    return _SPACE.sub(" ", t).strip()


def detect_lang(text: str) -> str:
    return "ru" if re.search(r"[а-яё]", text.lower()) else "en"


def parse_party_text(text: str, source: str = "party_chat") -> Command | None:
    """Разбор фиксированных команд пати-чата. Свободный текст позже закроет NLU,
    возвращая тот же Command (source='nlu')."""
    if not text:
        return None
    norm = normalize(text)
    if not norm:
        return None
    if macro := re.fullmatch(rf"(?:макрос|macro) ({MACRO_NAME})", norm):
        return Command(Intent.RUN_MACRO, raw=text, source=source, lang=detect_lang(text), slots={"name": macro[1]})
    if norm in _PET_ORDERS:
        return Command(intent=_PET_ORDERS[norm], raw=text, source=source, lang=detect_lang(text))
    if stance := re.fullmatch(r"(?:стойка|stance) ([0-9]{1,8}) (вкл|выкл|on|off)", norm):
        return Command(
            intent=Intent.STANCE, raw=text, source=source, lang=detect_lang(text),
            slots={"skill_id": int(stance[1]), "enabled": stance[2] in {"вкл", "on"}},
        )
    if craft := re.fullmatch(r"(?:крафт|скрафти|craft) ([1-9][0-9]{0,9})", norm):
        recipe_id = int(craft[1])
        if recipe_id >= 1 << 31:
            return None
        return Command(intent=Intent.CRAFT, raw=text, source=source, lang=detect_lang(text), slots={"recipe_id": recipe_id})
    intent = ALIASES.get(norm)
    if intent is None:
        # префикс: «за мной пожалуйста», «buff please»
        for alias, value in sorted(ALIASES.items(), key=lambda kv: -len(kv[0])):
            if norm == alias or norm.startswith(alias + " "):
                intent = value
                break
    if intent is None:
        return None
    return Command(intent=intent, raw=text, source=source, lang=detect_lang(text))
