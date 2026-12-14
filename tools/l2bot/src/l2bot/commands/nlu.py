"""Офлайн NLU поверх Command: правила, нечёткий разбор, цепочки команд.

Позже тот же список Command может вернуть LLM-адаптер (source='nlu' / 'ollama').
"""

from __future__ import annotations

import asyncio
import re
from difflib import SequenceMatcher
from typing import TYPE_CHECKING

from l2bot.commands.intents import Command, Intent, detect_lang, normalize, parse_party_text

if TYPE_CHECKING:
    from l2bot.config.loader import NluConfig

# Расширенные фразы (уже нормализованные). Длинные первыми.
PHRASES: list[tuple[str, Intent]] = [
    # assist / follow — сначала длинные и специфичные
    ("бей то что я бью", Intent.ASSIST),
    ("бей что я бью", Intent.ASSIST),
    ("бей мою цель", Intent.ASSIST),
    ("атакуй мою цель", Intent.ASSIST),
    ("hit what i hit", Intent.ASSIST),
    ("attack my target", Intent.ASSIST),
    ("hit my target", Intent.ASSIST),
    ("иди к тем мобам", Intent.ASSIST),
    ("беги к тем мобам", Intent.ASSIST),
    ("иди к мобам", Intent.ASSIST),
    ("беги к мобам", Intent.ASSIST),
    ("go to those mobs", Intent.ASSIST),
    ("go to the mobs", Intent.ASSIST),
    ("помоги бить", Intent.ASSIST),
    ("бей с меня", Intent.ASSIST),
    ("бей мобов", Intent.ASSIST),
    ("по мобу", Intent.ASSIST),
    ("в бой", Intent.ASSIST),
    ("давай бить", Intent.ASSIST),
    ("assist me", Intent.ASSIST),
    ("атакуй", Intent.ASSIST),
    ("атака", Intent.ASSIST),
    ("дамажь", Intent.ASSIST),
    ("assist", Intent.ASSIST),
    ("attack", Intent.ASSIST),
    ("fight", Intent.ASSIST),
    ("бей", Intent.ASSIST),
    # stay
    ("nowhere не уходи", Intent.STAY),  # placeholder, real phrase below
    ("никуда не уходи", Intent.STAY),
    ("стой здесь", Intent.STAY),
    ("стой тут", Intent.STAY),
    ("жди здесь", Intent.STAY),
    ("жди тут", Intent.STAY),
    ("жди меня", Intent.STAY),
    ("stay here", Intent.STAY),
    ("wait here", Intent.STAY),
    ("hold position", Intent.STAY),
    ("stand still", Intent.STAY),
    ("не двигайся", Intent.STAY),
    ("постой", Intent.STAY),
    ("застынь", Intent.STAY),
    ("стоять", Intent.STAY),
    ("wait", Intent.STAY),
    ("stay", Intent.STAY),
    ("hold", Intent.STAY),
    ("стой", Intent.STAY),
    # follow mode
    ("следуй по таргету", Intent.FOLLOW_TARGET),
    ("ходи по привязке", Intent.FOLLOW_TARGET),
    ("иди по привязке", Intent.FOLLOW_TARGET),
    ("беги по привязке", Intent.FOLLOW_TARGET),
    ("иди по таргету", Intent.FOLLOW_TARGET),
    ("следуй по цели", Intent.FOLLOW_TARGET),
    ("follow by target", Intent.FOLLOW_TARGET),
    ("follow on target", Intent.FOLLOW_TARGET),
    ("follow target", Intent.FOLLOW_TARGET),
    ("по привязке", Intent.FOLLOW_TARGET),
    ("по таргету", Intent.FOLLOW_TARGET),
    ("привязка", Intent.FOLLOW_TARGET),
    ("ходи свободно", Intent.FOLLOW_FREE),
    ("иди свободно", Intent.FOLLOW_FREE),
    ("беги свободно", Intent.FOLLOW_FREE),
    ("свободный бег", Intent.FOLLOW_FREE),
    ("free follow", Intent.FOLLOW_FREE),
    ("free run", Intent.FOLLOW_FREE),
    ("ходи сам", Intent.FOLLOW_FREE),
    ("иди сам", Intent.FOLLOW_FREE),
    ("свободно", Intent.FOLLOW_FREE),
    ("freely", Intent.FOLLOW_FREE),
    # follow
    ("следуй за мной", Intent.FOLLOW),
    ("иди за мной", Intent.FOLLOW),
    ("беги за мной", Intent.FOLLOW),
    ("пошли за мной", Intent.FOLLOW),
    ("давай за мной", Intent.FOLLOW),
    ("за мной давай", Intent.FOLLOW),
    ("come with me", Intent.FOLLOW),
    ("follow me", Intent.FOLLOW),
    ("come here", Intent.FOLLOW),
    ("walk with me", Intent.FOLLOW),
    ("за мной", Intent.FOLLOW),
    ("замной", Intent.FOLLOW),
    ("ко мне", Intent.FOLLOW),
    ("погнали", Intent.FOLLOW),
    ("пошли", Intent.FOLLOW),
    ("сюда", Intent.FOLLOW),
    ("следуй", Intent.FOLLOW),
    ("follow", Intent.FOLLOW),
    ("come", Intent.FOLLOW),
    # buff
    ("кинь бафы", Intent.BUFF),
    ("кинь баф", Intent.BUFF),
    ("раздай бафы", Intent.BUFF),
    ("бафни меня", Intent.BUFF),
    ("бафни нас", Intent.BUFF),
    ("бафани меня", Intent.BUFF),
    ("баффни меня", Intent.BUFF),
    ("набаффай", Intent.BUFF),
    ("пробаффай", Intent.BUFF),
    ("buff yourself", Intent.BUFF),
    ("recast buffs", Intent.BUFF),
    ("buff me", Intent.BUFF),
    ("buff us", Intent.BUFF),
    ("бафнись", Intent.BUFF),
    ("баффни", Intent.BUFF),
    ("бафани", Intent.BUFF),
    ("бафни", Intent.BUFF),
    ("бафай", Intent.BUFF),
    ("rebuff", Intent.BUFF),
    ("бафф", Intent.BUFF),
    ("buff", Intent.BUFF),
    ("баф", Intent.BUFF),
    # heal
    ("подлечи меня", Intent.HEAL),
    ("подлечи нас", Intent.HEAL),
    ("хильни меня", Intent.HEAL),
    ("хиль меня", Intent.HEAL),
    ("хильни нас", Intent.HEAL),
    ("top me off", Intent.HEAL),
    ("heal me", Intent.HEAL),
    ("heal us", Intent.HEAL),
    ("heal up", Intent.HEAL),
    ("подхилюй", Intent.HEAL),
    ("подлечи", Intent.HEAL),
    ("подхиль", Intent.HEAL),
    ("вылечи", Intent.HEAL),
    ("хильни", Intent.HEAL),
    ("хиль", Intent.HEAL),
    ("heal", Intent.HEAL),
    ("хил", Intent.HEAL),
    # rest
    ("присядь отдохни", Intent.REST),
    ("take a rest", Intent.REST),
    ("восстанавливайся", Intent.REST),
    ("sit down", Intent.REST),
    ("rest up", Intent.REST),
    ("отдохни", Intent.REST),
    ("отдыхай", Intent.REST),
    ("присядь", Intent.REST),
    ("садись", Intent.REST),
    ("отдых", Intent.REST),
    ("сядь", Intent.REST),
    ("сиди", Intent.REST),
    ("rest", Intent.REST),
    ("sit", Intent.REST),
    # stop
    ("всё хватит", Intent.STOP),
    ("stop it", Intent.STOP),
    ("прекрати", Intent.STOP),
    ("перестань", Intent.STOP),
    ("не делай", Intent.STOP),
    ("достаточно", Intent.STOP),
    ("хватит", Intent.STOP),
    ("cancel", Intent.STOP),
    ("halt", Intent.STOP),
    ("стоп", Intent.STOP),
    ("stop", Intent.STOP),
]

PHRASES = [(p, i) for p, i in PHRASES if p != "nowhere не уходи"]
PHRASES.sort(key=lambda kv: -len(kv[0]))

_SPLIT = re.compile(
    r"\s+(?:и ещё|а потом|а также|потом|затем|и|and|then|&)\s+|,"
    r"|\+|/(?=\s)|(?:^|\s)after that(?:\s|$)",
    re.IGNORECASE,
)

NATURAL: dict[Intent, dict[str, str]] = {
    Intent.FOLLOW: {"ru": "Иду за тобой.", "en": "On my way."},
    Intent.FOLLOW_TARGET: {"ru": "Иду по привязке.", "en": "Following on target."},
    Intent.FOLLOW_FREE: {"ru": "Иду сам, свободно.", "en": "Free running."},
    Intent.STAY: {"ru": "Жду здесь.", "en": "Waiting here."},
    Intent.BUFF: {"ru": "Бафаю.", "en": "Buffing."},
    Intent.HEAL: {"ru": "Лечу.", "en": "Healing."},
    Intent.ASSIST: {"ru": "Бью твою цель.", "en": "Attacking your target."},
    Intent.REST: {"ru": "Отдыхаю.", "en": "Resting."},
    Intent.STOP: {"ru": "Останавливаюсь.", "en": "Stopping."},
    Intent.WHERE_TO_HUNT: {"ru": "Сейчас подскажу, где качаться", "en": "Here is where to hunt"},
    Intent.QUEST: {"ru": "Сейчас скажу, как квест", "en": "Here is the quest progress"},
    Intent.QUEST_GO: {"ru": "Иду на квест на профессию, как будет безопасно", "en": "Going on the profession quest when it is safe"},

}

UNKNOWN: dict[str, str] = {
    "ru": "Не понял, перефразируй, пожалуйста.",
    "en": "I didn't get that, please rephrase.",
}

_FUZZY = 0.80


def _match_clause(text: str) -> Intent | None:
    if not text:
        return None
    exact = parse_party_text(text)
    if exact is not None:
        return exact.intent
    norm = normalize(text)
    if not norm:
        return None
    for phrase, intent in PHRASES:
        if norm == phrase or norm.startswith(phrase + " ") or phrase in norm.split():
            return intent
        if phrase in norm:
            return intent
    # нечётко: сравнение с известными фразами
    best_ratio = 0.0
    best: Intent | None = None
    for phrase, intent in PHRASES:
        ratio = SequenceMatcher(None, norm, phrase).ratio()
        if ratio > best_ratio:
            best_ratio = ratio
            best = intent
    if best is not None and best_ratio >= _FUZZY:
        return best
    return None


def split_clauses(text: str) -> list[str]:
    norm_src = text.strip()
    if not norm_src:
        return []
    parts = [p.strip() for p in _SPLIT.split(norm_src) if p and p.strip()]
    return parts or [norm_src]


def understand(
    text: str,
    source: str = "nlu",
    *,
    ollama: bool = False,
    ollama_host: str = "http://127.0.0.1:11434",
    ollama_model: str = "llama3.2",
    ollama_timeout: float = 3.0,
) -> list[Command]:
    """Правила и нечёткий разбор; если пусто и ollama=True — локальная LLM."""
    if not text or not text.strip():
        return []
    exact = parse_party_text(text, source=source)
    if exact is not None and exact.intent in {
        Intent.STANCE, Intent.CRAFT, Intent.PET_SUMMON, Intent.PET_DISMISS, Intent.STAND, Intent.RUN_MACRO,
    }:
        return [exact]
    lang = detect_lang(text)
    clauses = split_clauses(text)
    found: list[Command] = []
    if len(clauses) == 1:
        intent = _match_clause(clauses[0])
        if intent is not None:
            found.append(Command(intent=intent, raw=text, source=source, lang=lang))
    else:
        for clause in clauses:
            intent = _match_clause(clause)
            if intent is not None:
                found.append(Command(intent=intent, raw=clause, source=source, lang=lang))
    if found:
        return found
    if ollama:
        try:
            from l2bot.commands.ollama_nlu import complete as ollama_complete

            extra = ollama_complete(
                text, host=ollama_host, model=ollama_model, timeout=ollama_timeout
            )
            if extra:
                return extra
        except Exception:
            pass
    return []


async def understand_configured(text: str, nlu: NluConfig, *, source: str) -> list[Command]:
    if not nlu.enabled:
        command = parse_party_text(text, source=source)
        return [command] if command is not None else []
    if not nlu.ollama:
        return understand(text, source=source)
    return await asyncio.to_thread(
        understand, text, source=source, ollama=True,
        ollama_host=nlu.ollama_host, ollama_model=nlu.ollama_model,
        ollama_timeout=nlu.ollama_timeout,
    )


def unknown_reply(text: str = "", lang: str | None = None) -> str:
    if lang is None:
        lang = detect_lang(text) if text else "ru"
    return UNKNOWN.get(lang, UNKNOWN["ru"])


def format_reply(commands: list[Command], lang: str | None = None) -> str:
    if not commands:
        return unknown_reply(lang=lang or "ru")
    lang = lang or commands[0].lang or "ru"
    parts = []
    for i, cmd in enumerate(commands):
        if cmd.slots.get("say"):
            phrase = str(cmd.slots["say"])
        else:
            pack = NATURAL.get(cmd.intent) or {}
            phrase = pack.get(lang) or pack.get("ru") or cmd.confirmation()
        if i > 0:
            phrase = phrase[0].lower() + phrase[1:] if phrase else phrase
            phrase = phrase.rstrip(".")
        else:
            phrase = phrase.rstrip(".")
        parts.append(phrase)
    joiner = " и " if lang == "ru" else " and "
    return joiner.join(parts) + "."
