"""Исполнитель квестов профессии: разговор с NPC, убийства на дроп, смена класса."""

from __future__ import annotations

from dataclasses import replace
from math import ceil, inf

import logging
import re
import time
from collections.abc import Callable, Sequence
from pathlib import Path

from l2bot.ai.combat import BEAST_SOULSHOT, Combat, HUNT_SKILLS
from l2bot.ai.craft import COMBAT_STANCE_SECONDS, craft_item
from l2bot.ai.learner import Safety, _tid, _wait_visible, _walk_to
from l2bot.ai.quest_conditions import allowed_weapon_ids, equipment_matches, holds_items, quest_blocker
from l2bot.ai.quest_progress import progress_path, read_observed, write_progress
from l2bot.ai.recovery import DeathRecovery
from l2bot.ai.zone_guide import travel_to_point
from l2bot.data.quests import (
    ClassChangePath,
    ProfessionQuest,
    QuestStep,
    class_change_master,
    class_change_path,
    common_mark_ids,
    cond_from_flags,
    load_quests,
    pick_profession_quest,
    pick_second_class_path,
    second_class_paths,
)
from l2bot.data.recipes import load_recipes
from l2bot.data.trainers import INTERACT_DISTANCE
from l2bot.data.spawns import spawn_search_points
from l2bot.ai.approach import (
    APPROACH_WANT,
    approach_xy,
    can_interact,
    ensure_interact_range,
    open_npc_html,
)
from l2bot.ai.chat_say import say_chat
from l2bot.protocol.game import GameClient
from l2bot.world.state import PetKind

LOGGER = logging.getLogger("l2bot.ai")

BYPASS_RE = re.compile(r"bypass(?:\s+-h)?\s+([^<\"'\n]+)", re.I)
YES_WORDS = {"да", "иди", "yes", "go", "давай", "ага", "ок", "ok", "хорошо"}
MAX_QUEST_ATTEMPTS = 3
MAX_TRAVEL_TRIES = 3
NPC_SERVER_WALK = 600  # ближе — кликаем NPC и даём серверу довести (MoveToPawn)
MAX_TRAVEL_FIGHTS = 15  # боёв по дороге на один переход (поле агрессивных мобов)
MAX_HUNT_POINTS = 3
HUNT_APPROACH_DISTANCE = 220
HUNT_IDLE_SECONDS = 240.0

def is_fightable_reason(reason: str | None) -> bool:
    return reason in {"я в бою", "моб в агрессии рядом", "мало HP", "моб бьёт лидера", "член пати в бою", "лидер в бою"}



def quest_mode(value: str | None) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto", "auto_full", "full"}:
        return "auto"
    return "ask"


def is_quest_yes(text: str) -> bool:
    norm = re.sub(r"[^\w\sа-яё]+", "", (text or "").strip().lower(), flags=re.I)
    return norm in YES_WORDS


def html_bypasses(html: str) -> list[str]:
    return [m.strip() for m in BYPASS_RE.findall(html or "") if m.strip()]


def pick_bypass(html: str, want: list[str]) -> str | None:
    links = html_bypasses(html)
    wants = [w.strip().lower() for w in want if w and str(w).strip()]
    for w in wants:
        for link in links:
            if w in link.lower():
                return link
    for link in links:
        if re.search(r"npc_\d+_Quest\b", link, re.I):
            return link
    return None


def _dialog_link(
    html: str, npc_oid: int, script: str, want: list[str], via: Sequence[str], visited: set[str]
) -> tuple[str, bool] | None:
    """Выбираем только опубликованные ссылки нужного NPC и скрипта."""
    events: dict[str, str] = {}
    menu = ""
    expected_script = script.casefold()
    npc_prefix = f"npc_{npc_oid}_"
    for link in html_bypasses(html):
        text = link.casefold()
        if text in visited:
            continue
        if text == "script":
            menu = link
            continue
        if text.startswith(npc_prefix):
            text = text[len(npc_prefix):]
            if text == "quest":
                menu = link
                continue
        words = text.split()
        if words and words[0] in {"quest", "script"}:
            words = words[1:]
        if not words or words[0] != expected_script:
            continue
        event = " ".join(words[1:])
        events.setdefault(event, link)

    for desired in want:
        event = " ".join(desired.casefold().split())
        if event in events:
            return events[event], True
    for page in via:
        event = page.strip().casefold()
        if event and event in events:
            return events[event], False
    if "" in events:
        return events[""], not want
    if menu:
        return menu, False
    return None


class QuestController:
    def __init__(self, client: GameClient, config, persist_path: Path | None = None) -> None:
        self.client = client
        self.combat = Combat(client, role=str(getattr(config, "role", "") or ""))
        self.recovery = DeathRecovery(client, lambda: self.combat.clock(), lambda seconds: self.combat.sleep(seconds))
        self.config = config
        self.persist_path = persist_path
        self.busy = False
        self.approved = False
        self.force = False
        self.interrupted = False
        self.last_report = ""
        self.quest: ProfessionQuest | None = None
        self._last_ask_at: float | None = None
        self._said_wait_combat = False
        self._last_flags = ""
        self._next_try = 0.0
        self._fail_count = 0
        self._observed_steps: set[tuple[int, str]] = set()
        self._summon_duel: tuple[str, int, int] | None = None
        self._restored_identity: tuple[int, str, int] | None = None
        self._persisted_state: tuple | None = None
        self.restock_after_death = False
        self.assist_target = 0
        self.escort_target = 0
        self.escort_mob_ids: set[int] = set()
        self._asked_for_help = False
        self.has_assist_peer: Callable[[], bool] = lambda: False
        self.gave_up = False
        self.safety = Safety(
            min_hp=int(getattr(config, "learn_min_hp_percent", 50) or 50),
            min_mp=int(getattr(config, "learn_min_mp_percent", 20) or 20),
            combat_window=float(getattr(config, "learn_combat_timeout", 8) or 8),
        )

    @property
    def protected_mob_ids(self) -> set[int]:
        return self.combat.quest_mob_ids

    def mode(self) -> str:
        return quest_mode(getattr(self.config, "quest_mode", "ask"))

    def remind_sec(self) -> float:
        mins = int(getattr(self.config, "quest_remind_minutes", 5) or 5)
        return max(0.0, mins * 60)

    def chosen(self) -> ProfessionQuest | None:
        me = self.client.world.me
        prefer = str(getattr(self.config, "quest_prefer", "auto") or "auto")
        paths = second_class_paths(me.class_id)
        if paths:
            path = self.second_path(paths)
            quests = load_quests()
            if path:
                candidates = [quests[qid] for qid in path.required_quest_ids if qid in quests]
            else:
                common = common_mark_ids(paths)
                candidates = [q for q in quests.values() if q.mark_item_id in common and q.profession_level == 2]
            missing = [q for q in candidates if not self.has_mark(q)]
            q = next((q for q in missing if me.level >= q.min_level and self.flags_for(q.quest_id)), None)
            if q is None:
                q = next(iter(missing), candidates[-1] if path and candidates else None)
        else:
            q = pick_profession_quest(me.class_id, role=str(getattr(self.config, "role", "") or ""), prefer=prefer)
        self.quest = q
        return q

    def second_path(self, paths: Sequence[ClassChangePath] | None = None) -> ClassChangePath | None:
        if paths is None:
            paths = second_class_paths(self.client.world.me.class_id)
        items = {item for path in paths for item in path.mark_item_ids}
        held = {item for item in items if self.client.world.item_count(item) > 0}
        return pick_second_class_path(paths, str(getattr(self.config, "quest_prefer", "auto") or "auto"), held)

    def _profession_choice_text(self) -> str:
        class_id = self.client.world.me.class_id
        paths = second_class_paths(class_id)
        if len(paths) > 1 and self.second_path(paths) is None:
            options = ", ".join(path.target_slug for path in paths)
            return f"Выбери вторую профессию в quest_prefer. Варианты: {options}."
        completed = class_change_path(class_id)
        if completed and completed.profession_level == 2:
            return "Квесты третьей профессии отсутствуют в локальном справочнике."
        return ""

    def flags_for(self, quest_id: int) -> int:
        return int((getattr(self.client.world, "quests", None) or {}).get(int(quest_id), 0) or 0)

    def cond(self, quest: ProfessionQuest) -> int | str:
        if self._is_complete(quest):
            return "completed"
        return self.client.world.quest_cond(quest.quest_id) or "created"

    def _is_complete(self, quest: ProfessionQuest) -> bool:
        me = self.client.world.me
        return bool(quest.target_class_id and me.class_id == quest.target_class_id)

    def has_mark(self, quest: ProfessionQuest) -> bool:
        return bool(quest.mark_item_id and self.client.world.item_count(quest.mark_item_id) > 0)

    def needs_work(self) -> bool:
        q = self.chosen()
        if q is None:
            return False
        if self._is_complete(q):
            return False
        lvl = self.client.world.me.level or 1
        cond = self.cond(q)
        if cond not in (0, "created"):
            if q.profession_level == 2 and not self.has_mark(q):
                _, _, required_level = _eligible_step(self, q)
                return required_level is None
            return True
        if self.has_mark(q):
            # марка есть, но после смерти мог упасть уровень (живой Q409: 20 → 19):
            # смена класса недоступна — сначала добрать уровень охотой, а не крутить квест
            return lvl >= 20 if q.profession_level <= 1 else True
        if q.profession_level <= 1:
            return lvl >= 20
        return lvl >= q.min_level

    def wants_go(self) -> bool:
        if self.gave_up and not self.force:
            return False
        if self.mode() == "off" and not self.force:
            return False
        if not self.needs_work():
            return False
        return bool(self.force or self.approved or self.mode() == "auto")

    def wants_ask(self) -> bool:
        if self.mode() != "ask" or self.force or self.approved:
            return False
        return self.needs_work()

    def accept_yes(self) -> None:
        self.approved = True
        self.force = True
        self.gave_up = False
        self._fail_count = 0

    def request_now(self) -> None:
        self.approved = True
        self.force = True
        self.gave_up = False
        self._fail_count = 0

    def on_attacked(self) -> None:
        if self.busy:
            self.interrupted = True

    def progress_text(self) -> str:
        q = self.chosen()
        if q is None:
            return self._profession_choice_text() or "Для моего класса нет квеста на профессию в справочнике."
        if self._is_complete(q):
            return f"Квест «{q.display()}» уже выполнен, класс сменён."
        if self.has_mark(q) and self.flags_for(q.quest_id) == 0:
            me = self.client.world.me
            path = self.second_path() if q.profession_level == 2 else class_change_path(q.target_class_id)
            master = class_change_master(q, path, (me.x, me.y, me.z)) if path else None
            who = master.name if master else "мастеру"
            return f"Квест «{q.display()}» сдан, есть знак. Осталась смена класса у {who}."
        cond = self.cond(q)
        total = len(q.steps)
        idx = 0
        current = None
        for i, step in enumerate(q.steps, 1):
            if _cond_matches(cond, step.cond_from):
                idx, current = i, step
                break
        if current is None:
            return f"Квест «{q.display()}»: cond={cond}."
        hint = current.notes or current.id
        if len(hint) > 80:
            hint = current.id
        return f"Квест «{q.display()}»: шаг {idx}/{total}, cond {cond} ({hint})."

    def ask_text(self) -> str:
        q = self.chosen()
        if q is None:
            return "Можно идти на квест на профессию?"
        return f"Можно идти на квест на профессию «{q.display()}»?"

    def persist(self) -> None:
        world = self.client.world
        if not world.quest_updated or not world.me.name:
            return
        state = (
            world.me.name, world.me.class_id, world.me.level, world.inv_revision,
            dict(world.quests), set(self._observed_steps),
        )
        if state != self._persisted_state and write_progress(
            self.persist_path or progress_path(self.client), world, self._observed_steps
        ):
            self._persisted_state = state

    async def tick(self) -> bool:
        try:
            return await self._tick_body()
        except Exception:
            LOGGER.exception("quest_tick_failed")
            return False

    async def _tick_body(self) -> bool:
        world = self.client.world
        if not world.entered or self.busy:
            return self.busy
        if self.gave_up and not self.force:
            return False
        if self.mode() == "off" and not self.force:
            return False
        if not self.needs_work() or self.combat.clock() < self._next_try:
            return False
        if self.client.world.me.is_dead:
            if not self.wants_go():
                return False
            self.restock_after_death = await self._revive_to_town()
            self._next_try = self.combat.clock() + 6
            return True
        now = self.combat.clock()
        if not self.wants_go():
            if self._last_ask_at is None or now - self._last_ask_at >= self.remind_sec():
                await self._say(self.ask_text())
                self._last_ask_at = now
            return False
        reason = self.safety.reason(self.client)
        if reason == "мало MP" and _can_resume_mithril_without_mp(self):
            reason = self.safety.reason(self.client, check_mp=False)
        if reason:
            if is_fightable_reason(reason) and await self._defend_pending_step():
                return True
            if not self._said_wait_combat:
                await self._say(f"Пойду на квест, когда будет безопасно. Сейчас {reason}.")
                self._said_wait_combat = True
            return False
        self._said_wait_combat = False
        await self._run_mission()
        return True

    async def _defend_pending_step(self) -> bool:
        quest = self.chosen()
        if quest is None:
            return False
        step, _, _ = _eligible_step(self, quest)
        if step is None or step.summon_duel_active_item_id:
            return False
        fighting_step = step.type in {"kill", "collect"}
        needs_weapon = fighting_step and not equipment_matches(self.client.world, step.prerequisites)
        if needs_weapon and not step.swap_weapon_in_combat:
            return False
        if fighting_step:
            ids = set(step.mob_ids or step.script_spawns)
        else:
            ids = set(_leftover_mob_ids(quest, step))
        ids.update(step.guard_mob_ids)
        if not ids:
            return False
        combat = self.combat
        with combat.allow_quest_targets(ids):
            threats = [mob for mob in combat.aggressors() if _tid(mob.npc_id) in ids]
            if not threats or (target := combat.pick(threats)) is None:
                return False
            self.busy = True
            self.escort_mob_ids = _wave_mob_ids(quest, step) - ids if step.requires_owner_kill else set()
            try:
                if needs_weapon and not await _equip_for_step(self, step):
                    return False
                await combat.engage(target, combat.profile.attack or HUNT_SKILLS, threats=threats, single_target=True)
            finally:
                self.busy = False
                self.escort_mob_ids.clear()
            return True

    async def _say(self, text: str) -> None:
        if not text:
            return
        try:
            await say_chat(self.client, text)
        except Exception:
            LOGGER.debug("quest_say_failed", exc_info=True)

    async def _revive_to_town(self) -> bool:
        result = await self.recovery.attempt("town", self._say)
        if result is not None:
            await self._say(result.report())
        return result is not None

    async def _refresh_quests(self) -> bool:
        world = self.client.world
        previous_update = world.quest_updated
        previous_quests = dict(world.quests)
        try:
            await self.client.request_quest_list()
            await self.client.wait_quests(3.0)
        except Exception:
            LOGGER.debug("quest_list_refresh_failed", exc_info=True)
            return False
        if previous_update == world.quest_updated:
            return False
        identity = (world.me.object_id, world.me.name, world.me.class_id)
        if self._restored_identity != identity:
            self._observed_steps = read_observed(self.persist_path or progress_path(self.client), world)
            self._restored_identity = identity
        else:
            self._observed_steps = {
                (qid, step) for qid, step in self._observed_steps
                if previous_quests.get(qid) == world.quests.get(qid) and world.quests.get(qid)
            }
        self.persist()
        return True

    def _progress_snapshot(self) -> tuple[dict, dict[int, int]]:
        """cond всех квестов + количество квестовых предметов (drop/give/собираемых)."""
        world = self.client.world
        ids: set[int] = set()
        for quest in load_quests().values():
            if quest.quest_id not in world.quests:
                continue
            for step in quest.steps:
                ids.update(int(item.id) for item in (*step.drop_items, *step.give_items))
        counts = world.item_counts()
        return dict(world.quests), {item_id: counts.get(item_id, 0) for item_id in ids}

    @staticmethod
    def _made_progress(before: tuple[dict, dict[int, int]], after: tuple[dict, dict[int, int]]) -> bool:
        if before[0] != after[0]:
            return True
        return any(after[1].get(item_id, 0) > count for item_id, count in before[1].items())

    async def _run_mission(self) -> None:
        try:
            before = self._progress_snapshot()
        except Exception:
            before = None
        self.busy = True
        self.interrupted = False
        try:
            text = await run_profession_quest(self, should_abort=lambda: self.interrupted)
        except Exception:
            LOGGER.exception("quest_failed")
            text = "Не получилось пройти квест на профессию."
        finally:
            self.busy = False
            self.assist_target = 0
            self._asked_for_help = False
            self.protected_mob_ids.clear()
        failed = not text or any(
            reason in text.casefold()
            # «Нет подходящего доступного телепорта» тоже провал: раньше считался успехом, и квест-цикл
            # без паузы повторял шаг и писал это в чат каждые полсекунды (живой прогон Q211, раунд 3: 144 раза)
            for reason in ("не дошёл", "не получилось", "прерван", "не сдвинул", "не открыл", "смерть",
                           "нет подходящего", "не могу добраться", "нет свитка", "отложен")
        )
        if failed:
            if self.client.world.me.is_dead:
                self.approved = True
                self.force = True
                self._next_try = 0.0
                self.last_report = text
                return
            try:
                progressed = before is not None and self._made_progress(before, self._progress_snapshot())
            except Exception:
                progressed = False
            # Живой баг (Q401 Warrior): шанс меча 40 %, бот собрал 2 из 10 и бросил
            # квест «после 3 неудачных попыток». Попытка с прогрессом неудачей не считается.
            self._fail_count = 0 if progressed else self._fail_count + 1
            if self._fail_count >= MAX_QUEST_ATTEMPTS:
                self.gave_up = True
                self.approved = False
                self.force = False
                text = f"Останавливаю квест после {self._fail_count} неудачных попыток. {text}".strip()
            else:
                self.approved = True
                self.force = True
                self._next_try = self.combat.clock() + 10
        else:
            self._fail_count = 0
            self.gave_up = False
            self.approved = False
            self.force = False
            self._next_try = 0.0
        self.last_report = text
        await self._say(text)


def _script_only(script_ids: set[int], origin) -> set[int]:
    """Мобы/NPC, которых есть только скриптовый спаун.

    Живой баг Q211: Shyslassys (27110) в данных помечен как скриптовый, но в aCis он стоит
    в обычном spawnlist (19_19.xml, респаун 3 мин) — бот стоял у Kash 3 попытки по 4 мин.
    Если spawnlist знает точку, ищем там.
    """
    return {npc_id for npc_id in script_ids if not spawn_search_points({npc_id}, origin)}


def _cond_matches(current: int | str, expected: int | str) -> bool:
    if expected in (None, "", 0) and current in (0, "created"):
        return True
    if expected == "created" and current in (0, "created"):
        return True
    if expected == "completed":
        return current == "completed"
    try:
        return int(current) == int(expected)
    except (TypeError, ValueError):
        return str(current) == str(expected)


def _step_done(controller: QuestController, quest: ProfessionQuest, step: QuestStep) -> bool:
    world = controller.client.world
    if controller.has_mark(quest) or (step.skip_if_has_mark_item_id and world.item_count(step.skip_if_has_mark_item_id)):
        return True
    cond = controller.cond(quest)
    if cond == "completed":
        return True
    if isinstance(step.cond_to, int) and step.cond_to != step.cond_from:
        return isinstance(cond, int) and cond >= step.cond_to
    if step.cond_to == "completed":
        return False
    if not _cond_matches(cond, step.cond_from):
        return isinstance(cond, int) and isinstance(step.cond_from, int) and cond > step.cond_from
    if step.give_any_item_ids:
        return any(world.item_count(item_id) > 0 for item_id in step.give_any_item_ids)
    if step.type == "kill" and step.drop_items:
        return holds_items(world, step.drop_items)
    if step.script_spawns and _spawn_visible(controller.client, quest, step):
        return True
    if holds_items(world, step.give_items) or holds_items(world, step.drop_items):
        return True
    return (quest.quest_id, step.id) in controller._observed_steps


def _spawn_visible(client: GameClient, quest: ProfessionQuest, step: QuestStep) -> bool:
    npc = quest.npc(step.npc_id)
    for actor in client.world.npcs.values():
        if actor.is_dead or _tid(actor.npc_id) not in step.script_spawns:
            continue
        points = [(x, y, z) for npc_id, x, y, z in step.script_spawn_points if npc_id == _tid(actor.npc_id)]
        if not points and npc and (npc.x or npc.y):
            points = [(npc.x, npc.y, npc.z)]
        if points and any(actor.distance_to(point) <= 1500 for point in points):
            return True
        if not points and client.world.me.distance_to(actor) <= 1500:
            return True
    return False


def _eligible_step(controller: QuestController, quest: ProfessionQuest) -> tuple[QuestStep | None, str, int | None]:
    cond = controller.cond(quest)
    world = controller.client.world
    eligible = []
    blockers = []
    level_requirements = []
    for step in quest.steps:
        if step.optional or step.is_class_change or not _cond_matches(cond, step.cond_from):
            continue
        if _step_done(controller, quest, step):
            continue
        if step.type == "other" and not (step.mob_ids or step.give_items or step.take_items):
            # Переход уже выполняется в момент последнего дропа или обмена.
            continue
        reason = quest_blocker(world, step.prerequisites, quest.profession_level)
        if reason:
            blockers.append(f"{step.id}: {reason}")
            min_level = int(step.prerequisites.get("min_level", 0))
            if min_level > world.me.level:
                other_requirements = {key: value for key, value in step.prerequisites.items() if key != "min_level"}
                if not quest_blocker(world, other_requirements, quest.profession_level):
                    level_requirements.append(min_level)
        else:
            eligible.append(step)
    # При прежнем cond готовый обмен продолжает ветку после релога, даже
    # если предыдущий NPC уже забрал письмо или другой промежуточный предмет.
    ready = next(
        (step for step in eligible if step.type == "deliver" and holds_items(world, step.take_items)), None,
    )
    if eligible:
        return ready or eligible[0], "", None
    return None, ", ".join(blockers), min(level_requirements, default=None)


async def run_profession_quest(controller: QuestController, should_abort) -> str:
    client = controller.client
    if not await client.wait_inventory(3.0):
        return "Не получилось получить инвентарь. Продолжу после ответа сервера."
    if not await controller._refresh_quests():
        return "Не получилось получить QuestList. Продолжу после ответа сервера."
    quest = controller.chosen()
    if quest is None:
        return controller._profession_choice_text() or "Нет квеста на профессию для моего класса."
    if quest.profession_level == 2 and not controller.has_mark(quest) and client.world.me.level < quest.min_level:
        return f"Для квеста «{quest.display()}» нужен {quest.min_level} уровень."
    for _ in range(2 * len(quest.steps) + 1):
        if client.world.me.is_dead:
            return "Квест прерван: смерть."
        if controller._is_complete(quest):
            return f"Готово: «{quest.display()}», класс сменён."
        if controller.has_mark(quest):
            if quest.profession_level == 2:
                path = controller.second_path()
                if path and path.mark_item_ids and all(client.world.item_count(item) for item in path.mark_item_ids):
                    return await _do_class_change(controller, quest, should_abort, path=path)
                choice = controller._profession_choice_text()
                return f"Готово: получена марка «{quest.display()}». {choice}".rstrip()
            return await _do_class_change(controller, quest, should_abort)
        step, blockers, required_level = _eligible_step(controller, quest)
        if step is None:
            if required_level is not None:
                return f"Для следующего шага «{quest.display()}» нужен {required_level} уровень."
            detail = f" ({blockers})" if blockers else ""
            return f"Не получилось продолжить «{quest.display()}» при cond={controller.cond(quest)}{detail}."
        # шаг убийства как раз начинается из боя (спавн квестовых мобов). Не прерываем.
        if step.type not in {"kill", "collect"}:
            if client.world.in_combat(client.world.me.object_id, 3.0) or should_abort():
                combat = controller.combat
                with combat.allow_quest_targets((*_leftover_mob_ids(quest, step), *step.guard_mob_ids)):
                    clear = await _fight_nearby(combat, timeout=60, combat_window=controller.safety.combat_window)
                if not clear:
                    if client.world.me.is_dead:
                        return "Квест прерван: смерть."
                    return "Квест прерван: бой продолжается."
                controller.interrupted = False
            if client.world.me.is_dead:
                return "Квест прерван: смерть."
            reason = controller.safety.reason(client)
            if quest.quest_id == 409 and reason == "мало HP":
                reason = await _recover_q409_between_steps(controller, should_abort)
            if reason:
                return f"Квест прерван: {reason}. Продолжу, когда будет безопасно."
        LOGGER.info("quest_step", extra={"quest": quest.quest_id, "step": step.id, "type": step.type})
        ok, note = await _run_step(controller, quest, step, should_abort)
        await controller._refresh_quests()
        if not ok:
            return note or f"Не получилось шаг «{step.id}»."
        # сдача квеста: QuestList приходит раньше, чем предмет-марка в инвентаре
        # (живой прогон Q409: Leaf пришёл через ~1 с, бот успел засчитать неудачу)
        waits = 5 if step.cond_to == "completed" else 1
        for _ in range(waits):
            if _step_done(controller, quest, step):
                break
            await controller.combat.sleep(0.8)
            await controller._refresh_quests()
        if not _step_done(controller, quest, step):
            return note or f"Шаг «{step.id}» не сдвинул квест (cond={controller.cond(quest)})."

    return f"Не получилось завершить «{quest.display()}» за допустимое число шагов."


async def _run_step(controller: QuestController, quest: ProfessionQuest, step: QuestStep, aborting) -> tuple[bool, str]:
    world = controller.client.world
    previous_weapon = None
    if not equipment_matches(world, step.prerequisites):
        previous_weapon = world.right_hand_item_id
        if not await _equip_for_step(controller, step):
            return False, f"Не получилось подтвердить экипировку для шага «{step.id}»."
    if step.type in {"talk", "event", "deliver"}:
        with controller.combat.allow_quest_targets((*step.script_spawns, *step.guard_mob_ids)):
            return await _do_talk(controller, quest, step, aborting)
    if step.summon_duel_active_item_id:
        return await _do_summon_duel(controller, quest, step, aborting)
    if step.type in {"kill", "collect"} or (step.type == "other" and step.mob_ids and (step.script_spawns or step.cond_to != step.cond_from)):
        quest_weapon = world.right_hand_item_id
        ok, note = await _do_kill(controller, quest, step, aborting)
        if (ok and previous_weapon and quest_weapon and previous_weapon != quest_weapon
                and any(item.id == quest_weapon for item in step.take_items)):
            await _restore_previous_weapon(controller, previous_weapon, quest_weapon)
        return ok, note
    if step.type == "craft":
        return await _craft_quest_step(controller, step, aborting)
    if step.type == "travel":
        npc = quest.npc(step.npc_id)
        if npc and (npc.x or npc.y):
            ok, note = await _travel_for_quest(controller, npc.x, npc.y, npc.z, aborting, stop_at=APPROACH_WANT)
            if ok and step.cond_to in (None, step.cond_from):
                controller._observed_steps.add((quest.quest_id, step.id))
            return ok, note
    return False, f"Не получилось выполнить шаг «{step.id}» автоматически."


async def _craft_quest_step(controller: QuestController, step: QuestStep, aborting) -> tuple[bool, str]:
    client = controller.client
    world = client.world
    recipe = next((r for r in load_recipes().values() if r.scroll_id == step.recipe_scroll_id), None)
    if recipe is None:
        return False, f"Не получилось найти в датапаке рецепт для шага «{step.id}»."
    product = next((item for item in step.give_items if item.id == recipe.product_id and not item.optional), None)
    if product is None:
        return False, f"Не получилось сверить результат рецепта для шага «{step.id}»."

    combat = controller.combat
    until = combat.clock() + COMBAT_STANCE_SECONDS
    while (combat.clock() < until and not aborting() and not world.me.is_dead
           and world.in_combat(world.me.object_id, COMBAT_STANCE_SECONDS)):
        await combat.sleep(1.0)

    while (remaining := product.count - world.item_count(product.id)) > 0:
        if recipe.mp and world.me.mp < recipe.mp <= world.me.max_mp:
            affordable_crafts = world.me.max_mp // recipe.mp
            crafts_to_finish = ceil(remaining / recipe.product_count)
            batch_mp = min(affordable_crafts, crafts_to_finish) * recipe.mp
            await _rest_before_travel(controller, aborting, minimum_mp=ceil(100 * batch_mp / world.me.max_mp))
        ok, note = await craft_item(client, recipe.id, aborting, learn_recipe=True)
        if not ok:
            return False, f"Не получилось изготовить {product.name}. {note}"
        if world.item_count(product.id) < product.count:
            # aCis может ещё отклонять следующий крафт после обновления инвентаря.
            await combat.sleep(2.0)
    return True, ""


async def _equip_for_step(controller: QuestController, step: QuestStep) -> bool:
    world = controller.client.world
    allowed = allowed_weapon_ids(world, step.prerequisites)

    def find() -> int | None:
        return next(
            (item.object_id for item in world.inventory.values() if item.item_id in allowed and item.count > 0), None,
        )

    combat = controller.combat
    swap_in_combat = getattr(step, "swap_weapon_in_combat", False)
    # Q401: оружие может ещё не появиться в инвентаре. Q224: предыдущий выстрел может заканчиваться.
    wait_until = combat.clock() + 3.0
    while not world.me.is_dead and combat.clock() < wait_until:
        oid = find()
        busy_casting = swap_in_combat and combat.casting
        if oid is not None and not busy_casting:
            break
        await combat.sleep(0.3)
    else:
        return False
    if combat.is_fighting() and not swap_in_combat:
        return False
    return await _use_and_confirm_equipment(controller, oid, step.prerequisites)


async def _use_and_confirm_equipment(controller: QuestController, oid: int, conditions: dict) -> bool:
    world = controller.client.world
    combat = controller.combat
    await controller.client.use_item(oid)
    deadline = combat.clock() + 2.0
    while not world.me.is_dead and combat.clock() < deadline:
        if equipment_matches(world, conditions):
            return True
        await combat.sleep(0.2)
    return False


async def _restore_previous_weapon(controller: QuestController, previous_weapon: int, spent_weapon: int) -> None:
    world = controller.client.world
    combat = controller.combat
    # Q218 может прислать новый cond раньше списания копья из инвентаря.
    deadline = combat.clock() + 3.0
    while not world.me.is_dead and combat.clock() < deadline:
        hand = world.right_hand_item_id
        if hand and hand != spent_weapon:
            return
        oid = world.item_object_id(previous_weapon)
        if not oid:
            return
        if not hand and not world.item_count(spent_weapon) and not combat.casting:
            if await _use_and_confirm_equipment(controller, oid, {"equipped_right_hand_item_id": previous_weapon}):
                LOGGER.info("quest_weapon_restored", extra={"item": previous_weapon})
            return
        await combat.sleep(0.2)


def _leftover_mob_ids(quest: ProfessionQuest, step: QuestStep) -> list[int]:
    if step.type not in {"talk", "event", "deliver"} or not step.npc_id:
        return []
    battles = [s for s in quest.steps if s.type == "kill" and s.cond_to == step.cond_from]
    summoned = [s for s in quest.steps if s.script_spawns]
    spawned_here = {mob for s in summoned if s.npc_id == step.npc_id for mob in s.script_spawns}
    ids = {mob for battle in battles for mob in battle.mob_ids if mob in spawned_here}
    for battle in battles:
        ids.update(_wave_mob_ids(quest, battle))
    return sorted(ids)


def _wave_mob_ids(quest: ProfessionQuest, battle: QuestStep) -> set[int]:
    targets = set(battle.mob_ids or battle.script_spawns)
    return {
        mob for wave in quest.steps
        if wave.cond_to == battle.cond_from and targets.intersection(wave.script_spawns)
        for mob in wave.script_spawns
    }


async def _do_talk(
    controller: QuestController, quest: ProfessionQuest, step: QuestStep, aborting,
    *, recover_for: QuestStep | None = None,
) -> tuple[bool, str]:
    client = controller.client
    me = client.world.me
    npc = quest.npc(step.npc_id)
    visible = _visible_by_id(client, step.npc_id)
    if visible is not None:
        point = (visible.x, visible.y, visible.z)
    elif npc and (npc.x or npc.y):
        point = (npc.x, npc.y, npc.z)
    else:
        origin = (me.x, me.y, me.z)
        world_spawns = spawn_search_points({step.npc_id} - _script_only(quest.script_mob_ids, origin), origin)
        point = world_spawns[0] if world_spawns else None
    if point is None:
        return False, f"Не знаю точку NPC {step.npc_id}."
    name = npc.name if npc else f"NPC {step.npc_id}"
    ok, note = await _travel_for_quest(controller, *point, aborting, stop_at=max(80, INTERACT_DISTANCE - 20))
    if not ok:
        return False, note or f"Не дошёл до {name}."
    combat = controller.combat
    # NPC может ждать исчезновения мобов предыдущего шага.
    leftover = _leftover_mob_ids(quest, step)
    if leftover and _visible_mobs(client, leftover):
        with combat.allow_quest_targets(leftover):
            clear = await _fight_nearby(combat, leftover, timeout=80)
        if not clear:
            note = "смерть" if client.world.me.is_dead else "бой продолжается"
            return False, f"Квест прерван: {note}."
    if not await _fight_nearby(combat, timeout=40):
        note = "смерть" if client.world.me.is_dead else "бой продолжается"
        return False, f"Квест прерван: {note}."
    controller.interrupted = False
    await combat.sip_potion()

    before = {item.id: client.world.item_count(item.id) for item in step.take_items}
    same_cond = step.cond_to in (None, step.cond_from)
    observed = (quest.quest_id, step.id)

    async def advanced() -> bool:
        await controller._refresh_quests()
        if recover_for is not None:
            return _step_done(controller, quest, recover_for) or _spawn_visible(client, quest, step)
        if same_cond and step.take_items and not (step.give_items or step.script_spawns):
            if all(
                before[item.id] > 0 and client.world.item_count(item.id) <=
                (0 if item.count < 0 else before[item.id] - item.count)
                for item in step.take_items
            ):
                controller._observed_steps.add(observed)
        return _step_done(controller, quest, step)

    want = step.dialog_bypass or step.dialog or step.dialog_start
    profile = getattr(client, "profile", None)
    script = profile.quest_script(quest.quest_id, quest.script) if profile else quest.script
    for attempt in range(MAX_QUEST_ATTEMPTS):
        html, clicked = await talk_npc_quest(
            client, step.npc_id, *point,
            want=[want] if want else [],
            via=[*step.dialog_via, step.dialog_start],
            script=script,
            aborting=aborting,
            combat=combat,
            advanced=advanced,
            reuse_open_dialog=step.reuse_open_dialog,
        )
        if await advanced():
            return True, ""
        if (
            clicked or client.world.me.is_dead or attempt + 1 == MAX_QUEST_ATTEMPTS
            or not (controller.interrupted or _dialog_has_threat(combat))
        ):
            break
        if not await _fight_nearby(combat, timeout=40):
            note = "смерть" if client.world.me.is_dead else "бой продолжается"
            return False, f"Квест прерван: {note}."
        controller.interrupted = False
    if clicked and (
        step.cond_to == "completed" or (same_cond and (step.give_items or step.give_any_item_ids))
    ):
        # Q409 и Q213: ответ на диалог приходит раньше обновления инвентаря.
        for _ in range(6):
            await combat.sleep(0.7)
            if await advanced():
                return True, ""
    if client.world.me.is_dead:
        return False, "Квест прерван: смерть."
    if same_cond and not (step.give_items or step.give_any_item_ids or step.take_items or step.script_spawns):
        hint = step.completed_dialog_text
        confirmed_html = bool(hint and html and hint.casefold() in html.casefold())
        if confirmed_html or (clicked and html and (want or step.dialog_start)):
            controller._observed_steps.add(observed)
            return True, ""
    if not html and not clicked:
        return False, f"{name} не открыл диалог."
    if step.script_spawns and clicked:
        deadline = combat.clock() + 12
        while combat.clock() < deadline and not client.world.me.is_dead:
            await combat.sleep(0.3)
            if await advanced():
                return True, ""
    return False, f"Шаг «{step.id}» не сдвинул квест (cond={controller.cond(quest)})."



def _dialog_has_threat(combat: Combat) -> bool:
    if combat.aggressors():
        return True
    world = combat.world
    if not world.in_combat(world.me.object_id, TRAVEL_COMBAT_WINDOW):
        return False
    now = time.time()
    return any(
        now - attacked_at <= TRAVEL_COMBAT_WINDOW
        for oid, attacked_at in world.last_aggressors.items()
        if (mob := world.npcs.get(oid)) is None or not mob.is_dead
    )


async def talk_npc_quest(
    client: GameClient,
    npc_id: int,
    x: int, y: int, z: int,
    *,
    want: list[str],
    script: str,
    aborting,
    clicks: int = 8,
    via: Sequence[str] = (),
    combat: Combat | None = None,
    advanced=None,
    reuse_open_dialog: bool = False,
) -> tuple[str | None, bool]:
    world = client.world
    combat = combat or Combat(client)

    def blocked() -> bool:
        return aborting() or world.me.is_dead or _dialog_has_threat(combat)

    if blocked():
        return None, False
    npc = await _wait_visible(client, npc_id, x, y, timeout=12.0)
    if npc is None:
        npc = _visible_by_id(client, npc_id)
    if npc is None or blocked():
        return None, False
    dist = world.me.distance_to(npc)
    # Не стоим внутри модели NPC. В остальном используем обычный подход.
    if dist < 40:
        tx, ty = approach_xy(npc.x, npc.y, world.me.x, world.me.y, 90)
        await _walk_to(client, tx, ty, npc.z, 40, blocked, timeout=20)
    ok, dist = await ensure_interact_range(client, npc, aborting=blocked)
    server_walk = False
    if (not ok or not can_interact(dist)) and not blocked() and dist <= NPC_SERVER_WALK:
        # Живой круг 5 (Filaur, Dwarven Village): прямой подход упирался в 168 (стойка/стена), диалога не было.
        # Сначала путь по геодате, потом клик — сервер сам доводит игрока до NPC (MoveToPawn), как у игрока.
        await _walk_to(client, npc.x, npc.y, npc.z, 90, blocked, timeout=15)
        dist = world.me.distance_to(npc)
        server_walk = not can_interact(dist)
        LOGGER.info("quest_npc_fallback", extra={"npc": npc_id, "dist": int(dist), "server_walk": server_walk})
    elif not ok or not can_interact(dist) or blocked():
        return None, False
    if blocked():
        return None, False

    html = ""
    if reuse_open_dialog and want and world.last_html_npc == npc.object_id:
        current = _dialog_link(world.last_html, npc.object_id, script, want, (), set())
        if current is not None and current[1]:
            html = world.last_html
    for _ in range(3):
        if html:
            break
        if blocked() or (not server_walk and not can_interact(world.me.distance_to(npc))):
            return None, False
        html = await open_npc_html(client, npc.object_id, first_timeout=3.0, retry_timeout=5.0) or ""
        if advanced and await advanced():
            return html or None, False
        if html and world.last_html_npc in (0, npc.object_id):
            break
        html = ""
        await combat.sleep(1.2)
    if not html:
        return None, False

    visited: set[str] = set()
    clicked = False
    for _ in range(clicks):
        if blocked():
            break
        link = _dialog_link(html, npc.object_id, script, want, via, visited)
        if link is None:
            break
        command, terminal = link
        ok, dist = await ensure_interact_range(client, npc, aborting=blocked)
        if not ok or not can_interact(dist) or blocked():
            break
        await combat.sleep(0.4)
        if blocked() or not can_interact(world.me.distance_to(npc)):
            break
        client.clear_html()
        LOGGER.info("quest_bypass", extra={"cmd": command, "npc": npc_id, "dist": int(dist)})
        await client.bypass(command)
        visited.add(command.casefold())
        clicked = True
        # Событие может менять мир и возвращать null вместо HTML.
        if advanced and await advanced():
            break
        html = await client.wait_html(5.0)
        if world.last_html_npc not in (0, npc.object_id):
            html = ""
        if terminal or not html:
            break
    return html or None, clicked


async def _fight_nearby(
    combat: Combat, mob_ids: list[int] | None = None, timeout: float = 45.0, *, combat_window: float = 2.0
) -> bool:
    """Отбиваемся от видимых агрессоров или остатков указанного спавна."""
    client = combat.client
    deadline = combat.clock() + timeout
    while combat.clock() < deadline and not client.world.me.is_dead:
        mobs = _visible_mobs(client, mob_ids) if mob_ids else combat.aggressors()
        mob = combat.pick(mobs)
        if mob:
            # HUNT_SKILLS — только магические нюки; боец здесь стоял с n=0 навыков (живой прогон TestDD)
            await combat.engage(mob, combat.profile.attack or HUNT_SKILLS, threats=mobs, single_target=bool(mob_ids))
        elif not client.world.in_combat(client.world.me.object_id, combat_window):
            return True
        else:
            await combat.sip_potion()
        await combat.sleep(0.2)
    return False


TRAVEL_REST_HP = 80   # квестовый переход по полям агрессивных мобов — выходим почти с полным HP
TRAVEL_REST_MP = 50
TRAVEL_REST_LIMIT = 150.0
Q409_REST_RETRY_LIMIT = 150.0
TRAVEL_COMBAT_WINDOW = 3.0


def _can_resume_mithril_without_mp(
    controller: QuestController, destination: tuple[int, int, int] | None = None,
) -> bool:
    """A solo melee fighter can finish an existing walk between fights."""
    client = controller.client
    route = getattr(client, "_mithril_route", None)
    world = client.world
    if (
        route is None or destination not in (None, route.goal) or world.in_party
        or controller.combat.profile.role != "melee_dd" or world.me.distance_to(route.goal) <= route.stop_at
    ):
        return False
    quest = controller.chosen()
    if quest is None:
        return False
    step, _, _ = _eligible_step(controller, quest)
    if (
        step is None or step.type not in {"kill", "collect"} or step.required_damage_skill_id
        or step.summon_duel_active_item_id
    ):
        return False
    if step.hunt_approach is not None:
        return route.goal == step.hunt_approach
    origin = (world.me.x, world.me.y, world.me.z)
    return route.goal in spawn_search_points(set(step.mob_ids or step.script_spawns), origin)


async def _rest_before_travel(
    controller: QuestController, abort, *, minimum_mp: int = 0, recover_mp: bool = True,
) -> None:
    """Живой круг 4 (Q211, Bee Hive → Baraham): после боя по дороге шёл дальше на 40–50 % HP, второй Hatu добивал."""
    combat = controller.combat
    hunt = combat.hunt
    stand_mp = max(hunt.stand_mp_percent, TRAVEL_REST_MP, minimum_mp) if recover_mp else minimum_mp
    config = replace(hunt, stand_hp_percent=max(hunt.stand_hp_percent, TRAVEL_REST_HP), stand_mp_percent=stand_mp)
    until = combat.clock() + TRAVEL_REST_LIMIT
    rested = False
    while combat.clock() < until and not combat.aggressors() and not abort():
        if not await combat.regenerate(config, before_travel=True):
            break
        rested = True
        await combat.sleep(1.0)
    if rested:
        world = controller.client.world
        LOGGER.info("quest_travel_rest", extra={"hp": world.hp_percent(), "mp": world.mp_percent()})
        if world.sitting and not combat.aggressors():
            await controller.client.stand()


async def _recover_q409_between_steps(controller: QuestController, should_abort) -> str:
    """Recover in place between Q409 steps, never bypass the quest safety check."""
    client = controller.client
    world = client.world

    def danger() -> bool:
        return bool(should_abort() or world.me.is_dead or controller.combat.aggressors())

    def in_combat() -> bool:
        return world.in_combat(world.me.object_id, TRAVEL_COMBAT_WINDOW)

    LOGGER.info("q409_rest_check hp=%d mp=%d", world.hp_percent(), world.mp_percent())
    # The last hit can leave the character in combat briefly even after all
    # enemies are gone. Wait upright; do not rest while anyone is attacking.
    for _ in range(10):
        if danger() or not in_combat():
            break
        await controller.combat.sleep(1.0)

    def unsafe() -> bool:
        return danger() or in_combat()

    if unsafe():
        LOGGER.info("q409_rest_blocked hp=%d mp=%d", world.hp_percent(), world.mp_percent())
        return controller.safety.reason(client) or "бой продолжается"
    await _rest_before_travel(controller, unsafe)
    # Отдых перед переходом прерывается, если рядом ещё числится недавний агрессор,
    # и встаёт с низким HP. Пока безопасно и HP ниже порога безопасности, отдыхаем снова
    # (живой Q409: отдых 7 с, HP 36 -> 39 %, шаг обрывался «мало HP»).
    deadline = time.monotonic() + Q409_REST_RETRY_LIMIT
    while (
        not unsafe()
        and getattr(world.me, "max_hp", 1) and world.hp_percent() < getattr(controller.safety, "min_hp", 50)
        and time.monotonic() < deadline
    ):
        hp_before = world.hp_percent()
        await _rest_before_travel(controller, unsafe)
        if world.hp_percent() <= hp_before and not getattr(world, "sitting", False):
            # Отдых ничего не дал: дальше ждать нечего.
            break
    LOGGER.info("q409_rest_end hp=%d mp=%d", world.hp_percent(), world.mp_percent())
    if unsafe():
        return controller.safety.reason(client) or "бой продолжается"
    return controller.safety.reason(client) or ""


async def _travel_for_quest(controller: QuestController, x: int, y: int, z: int, aborting, stop_at: int) -> tuple[bool, str]:
    """Идём к точке; если по дороге агро — отбиваемся и продолжаем."""
    client = controller.client
    destination = (x, y, z)
    arrival_distance = max(int(stop_at), 250)

    def arrived() -> bool:
        return client.world.me.distance_to(destination) <= arrival_distance

    def remaining_descent_waypoints() -> float:
        route = getattr(client, "_mithril_route", None)
        return len(route.waypoints) if route is not None and route.goal == destination else inf

    last_note = ""
    tries = fights = 0
    fewest_waypoints = remaining_descent_waypoints()
    while tries < MAX_TRAVEL_TRIES and fights <= MAX_TRAVEL_FIGHTS:
        tries += 1
        if client.world.me.is_dead:
            return False, "Квест прерван: смерть."
        if client.world.in_combat(client.world.me.object_id, TRAVEL_COMBAT_WINDOW) or controller.combat.aggressors():
            if not await _fight_nearby(controller.combat, timeout=60, combat_window=TRAVEL_COMBAT_WINDOW):
                note = "смерть" if client.world.me.is_dead else "бой продолжается"
                return False, f"Квест прерван: {note}."
            controller.interrupted = False
        if client.world.me.is_dead:
            return False, "Квест прерван: смерть."

        hit = []

        def abort() -> bool:
            world = client.world
            # on_attacked() ставит interrupted, даже когда удар не дошёл до in_combat (промах/только агро)
            if world.in_combat(world.me.object_id, TRAVEL_COMBAT_WINDOW) or (getattr(controller, "interrupted", False)
                                                            and not world.me.is_dead):
                hit.append(True)
                return True
            return world.me.is_dead or aborting() or arrived()

        if client.world.me.distance_to((x, y, z)) > stop_at + 1500:
            await _rest_before_travel(
                controller, abort, recover_mp=not _can_resume_mithril_without_mp(controller, destination),
            )
        # До точки спауна избегаем постороннего агро. Подход к видимой квестовой цели ведёт Combat.
        ok, note = await travel_to_point(client, x, y, z, abort, stop_at=stop_at, avoid_aggro=True)
        last_note = note or last_note
        if hit or client.world.in_combat(client.world.me.object_id, TRAVEL_COMBAT_WINDOW) or controller.combat.aggressors():
            # Живой круг 5 (Q211, Bee Hive): переход прерывал бой, а к возврату из travel_to_point 3-секундное
            # окно боя уже истекало — квест считал это «нет телепорта» и после 3 раз бросал шаг.
            # внешний aborting квеста — это тот же флаг interrupted от on_attacked, т.е. тоже «на нас напали»
            controller.interrupted = False
            if not client.world.me.is_dead:
                await _fight_nearby(controller.combat, timeout=60, combat_window=TRAVEL_COMBAT_WINDOW)
                controller.interrupted = False
                tries -= 1  # бой по дороге — не неудачная попытка пути
                fights += 1
                remaining = remaining_descent_waypoints()
                if remaining < fewest_waypoints:
                    # The confirmed rejoin shortened the descent since the last interruption.
                    fewest_waypoints = remaining
                    fights = 0
                continue
        if client.world.me.is_dead or aborting():
            return False, "Квест прерван: смерть." if client.world.me.is_dead else "Квест прерван."
        if ok or arrived():
            return True, ""
        return False, note or "Не дошёл до точки."
    if fights > MAX_TRAVEL_FIGHTS:
        return False, "Переход отложен. Повторные бои не дали продвинуться."
    return False, last_note or "Не дошёл до точки."


def _visible_by_id(client: GameClient, npc_id: int):
    tid = _tid(npc_id)
    me = client.world.me
    best = None
    best_d = 4000
    for actor in client.world.npcs.values():
        if actor.is_dead or _tid(getattr(actor, "npc_id", 0) or 0) != tid:
            continue
        d = me.distance_to(actor)
        if d < best_d:
            best, best_d = actor, d
    return best


def _visible_mobs(client: GameClient, ids: list[int]) -> list:
    want = {_tid(i) for i in ids}
    found = []
    for actor in client.world.npcs.values():
        if actor.is_dead or not actor.is_attackable:
            continue
        if _tid(getattr(actor, "npc_id", 0) or 0) in want:
            found.append(actor)
    return found


async def _do_summon_duel(controller: QuestController, quest: ProfessionQuest, step: QuestStep, aborting) -> tuple[bool, str]:
    """Q230 accepts attacks from the same owned servitor from first hit to victory."""
    world = controller.client.world
    combat = controller.combat
    pet_config = replace(combat.hunt.pet, enabled=True, auto_summon=True, summon_item_id=0)
    active_id = step.summon_duel_active_item_id
    # On a rematch aCis issues a new starting crystal and leaves the old in-progress crystal in the bag.
    starting = any(
        item_id != active_id and world.item_count(item_id)
        for item_id in step.prerequisites.get("required_any_items", ())
    )
    active = bool(world.item_count(active_id)) and not starting
    pet = world.pet
    targets = set(step.mob_ids)
    target_id = 0
    if combat.pet.parked:
        return False, "Квест отложен. Для дуэли нужен разрешённый к бою слуга."
    if active:
        duel = controller._summon_duel
        if duel is None or pet is None or pet.dead or duel[:2] != (step.id, pet.object_id):
            return False, "Не получилось подтвердить прежнего слугу для начатой дуэли."
        target_id = duel[2]
    else:
        visible = _visible_mobs(controller.client, step.mob_ids)
        opponent = min(visible, key=world.me.distance_to, default=None)
        if opponent is None or world.me.distance_to(opponent) > 400:
            origin = (world.me.x, world.me.y, world.me.z)
            points = [(opponent.x, opponent.y, opponent.z)] if opponent else spawn_search_points(targets, origin)
            if not points:
                return False, "Не получилось найти точку появления противника дуэли."
            ok, note = await _travel_for_quest(controller, *points[0], aborting, stop_at=400)
            if not ok:
                return False, note

    if not active and world.pet is None:
        skills = tuple(dict.fromkeys((*combat.profile.summons, *world.skills)))
        deadline = combat.clock() + 25.0
        while world.pet is None and not world.me.is_dead and combat.clock() < deadline:
            if not combat.pet.summon_pending:
                if aborting() or not await combat.pet.maintain(pet_config, skills, busy=combat.is_fighting()):
                    break
            await combat.sleep(0.5)
    pet = world.pet
    if pet is None or pet.dead or pet.kind != PetKind.SERVITOR:
        return False, "Квест отложен. Для дуэли нужен живой слуга и ресурсы для его призыва."

    await combat.ensure_shots((BEAST_SOULSHOT,))
    try:
        with combat.allow_quest_targets(targets):
            deadline = combat.clock() + HUNT_IDLE_SECONDS
            while not world.me.is_dead and combat.clock() < deadline:
                if _step_done(controller, quest, step):
                    return True, ""
                current = world.pet
                if current is None or current.dead or current.object_id != pet.object_id:
                    break
                if world.in_dangerous_zone():
                    break
                if not target_id:
                    if aborting():
                        break
                    if combat.casting or await combat.heal_servitor(under=90):
                        await combat.sleep(0.5)
                        continue
                    mob = combat.pick(_visible_mobs(controller.client, step.mob_ids))
                    if mob and await combat._select(mob.object_id):
                        # StatusUpdate from the normal target selection can follow MyTargetSelected.
                        await combat.sleep(0.3)
                        if mob.max_hp and mob.hp < mob.max_hp:
                            return False, "Квест отложен. Противник дуэли должен восстановить HP."
                        if await combat.pet.assist(pet_config, mob.object_id, combat._select, combat.live):
                            target_id = mob.object_id
                            controller._summon_duel = (step.id, pet.object_id, target_id)
                            LOGGER.info("quest_summon_duel", extra={"quest": quest.quest_id, "step": step.id,
                                                                  "pet": pet.object_id, "target": target_id})
                elif combat.live(target_id) is None or not await combat.pet.assist(
                    pet_config, target_id, combat._select, combat.live
                ):
                    break
                await combat.sip_potion()
                if target_id:
                    await combat.heal_servitor()
                await combat.sleep(0.5)

            # The duel's inventory reward can lag behind the opponent's death or disappearance.
            opponent_gone = target_id != 0 and combat.live(target_id) is None
            result_deadline = combat.clock() + (10.0 if opponent_gone else 1.5)
            while not world.me.is_dead and combat.clock() < result_deadline:
                if _step_done(controller, quest, step) and not combat.casting:
                    return True, ""
                if opponent_gone and world.pet is pet:
                    await combat.heal_servitor()
                await combat.sleep(0.5)
            if _step_done(controller, quest, step):
                return True, ""
            return False, "Не получилось подтвердить победу в дуэли."
    finally:
        await combat.pet.stop()
        if not world.item_count(active_id):
            controller._summon_duel = None


async def _do_kill(controller: QuestController, quest: ProfessionQuest, step: QuestStep, aborting) -> tuple[bool, str]:
    targets = set(step.mob_ids or step.script_spawns)
    controller.escort_mob_ids = _wave_mob_ids(quest, step) - targets if step.requires_owner_kill else set()
    try:
        allowed = targets.union(step.guard_mob_ids)
        with controller.combat.allow_quest_targets(allowed), controller.combat.limit_kiting(step.hunt_approach):
            return await _hunt_for_quest(controller, quest, step, aborting)
    finally:
        controller.assist_target = 0
        controller.escort_target = 0
        controller.escort_mob_ids.clear()
        controller._asked_for_help = False


async def _hunt_for_quest(
    controller: QuestController, quest: ProfessionQuest, step: QuestStep, aborting,
) -> tuple[bool, str]:
    client = controller.client
    world = client.world
    combat = controller.combat
    ids = set(step.mob_ids or step.script_spawns)

    if world.me.is_dead:
        return False, "Квест прерван: смерть."
    if not ids:
        return False, f"Не получилось найти подтверждённые цели для «{step.id}»."
    required_skill = step.required_damage_skill_id
    if required_skill and not world.has_skill(required_skill):
        return False, f"Для шага «{step.id}» нужно изучить умение {required_skill}."
    drops = [item for item in step.drop_items if not item.optional]

    def hunt_finished() -> bool:
        # Inventory can be updated before a condition-changing QuestList arrives.
        return _step_done(controller, quest, step) or holds_items(world, drops)

    def stop_travel() -> bool:
        return aborting() or hunt_finished()

    approach = step.hunt_approach
    if (approach is not None and world.me.distance_to(approach) > HUNT_APPROACH_DISTANCE
            and not hunt_finished()):
        ok, note = await _travel_for_quest(controller, *approach, stop_travel, stop_at=HUNT_APPROACH_DISTANCE)
        if not ok and not hunt_finished():
            return False, note
    tried: set[tuple[int, int, int]] = set()
    next_search = combat.clock()
    attacked: set[int] = set()
    controlled: set[int] = set()
    confirmed_kills: set[int] = set()
    script_escorts = controller.escort_mob_ids
    same_cond = step.cond_to in (None, step.cond_from)
    next_refresh = next_search
    previous_missing: tuple[tuple[int, int], ...] | None = None
    ask_after = combat.clock() + 15
    respawn_wait_until: float | None = None
    respawn_asked = False

    deadline = combat.clock() + HUNT_IDLE_SECONDS
    rest_budget = 120.0
    while combat.clock() < deadline:
        if world.me.is_dead:
            return False, "Квест прерван: смерть."
        if hunt_finished():
            return True, ""
        missing = [item for item in drops if world.item_count(item.id) < max(1, item.count)]
        progress = tuple((item.id, world.item_count(item.id)) for item in missing)
        if previous_missing is not None and progress != previous_missing:
            tried.clear()
            next_search = combat.clock()
            # лапки Q401 шли раз в 35–60 с: окна 40 с не хватало, и бот писал в чат «не получилось» после
            # каждой второй лапки, хотя всё шло нормально
            deadline = max(deadline, combat.clock() + 90)
        previous_missing = progress
        if drops or (same_cond and step.script_spawns):
            killed = {
                oid for oid in attacked - confirmed_kills
                if (actor := world.npcs.get(oid)) is not None and actor.is_dead
            }
            if killed:
                confirmed_kills.update(killed)
                deadline = max(deadline, combat.clock() + HUNT_IDLE_SECONDS)
                LOGGER.debug("quest_kill_progress", extra={"quest": quest.quest_id, "step": step.id, "mobs": sorted(killed)})
        if not drops and not step.script_spawns and same_cond and any(
            actor.is_dead for oid in attacked if (actor := world.npcs.get(oid)) is not None
        ):
            controller._observed_steps.add((quest.quest_id, step.id))
            return True, ""
        if combat.clock() >= next_refresh and attacked and not combat.casting:
            await controller._refresh_quests()
            next_refresh = combat.clock() + 2.0
        if await combat.escape_tick():
            deadline = max(deadline, combat.clock() + 30)
            await combat.sleep(0.3)
            continue
        sources = {mob for item in missing for mob in item.from_mob_ids}
        needed = ids & sources if missing and all(item.from_mob_ids for item in missing) else ids
        assist_peer = world.in_party and controller.has_assist_peer()
        if step.requires_owner_kill and assist_peer and not step.script_spawns:
            # A completed material source can still attack a party member during the next fight.
            controller.escort_mob_ids = script_escorts | (ids - needed - quest.script_mob_ids)
        else:
            controller.escort_mob_ids = script_escorts
        if controller.escort_target and (not assist_peer or combat.live(controller.escort_target) is None):
            controller.escort_target = 0
        threats = combat.aggressors()
        aggressors = {attacker.object_id for attacker in threats}
        mobs = [
            mob for mob in _visible_mobs(client, sorted(needed))
            if mob.object_id != controller.escort_target
            and (approach is None or mob.distance_to(approach) <= combat.hunt.radius or mob.object_id in aggressors)
        ]
        mob = combat.pick(mobs)
        if (
            step.requires_owner_kill and assist_peer and not controller.escort_target
            and mob is not None and mob.object_id in aggressors
            and not step.script_spawns and _tid(mob.npc_id) not in quest.script_mob_ids
        ):
            # Владелец сохраняет текущую цель и передаёт бойцу второго подтверждённого нападающего.
            main_id = _tid(mob.npc_id)
            interchangeable = {main_id}
            for item in missing:
                sources = set(item.from_mob_ids) or ids
                if item.from_any_of and main_id in sources:
                    interchangeable.update(sources - quest.script_mob_ids)
            extra = combat.pick([
                attacker for attacker in threats
                if attacker.object_id != mob.object_id and _tid(attacker.npc_id) in interchangeable
            ])
            if extra is not None:
                controller.escort_target = extra.object_id
                mobs = [candidate for candidate in mobs if candidate.object_id != extra.object_id]
                LOGGER.info("quest_escort_target", extra={"quest": quest.quest_id, "target": mob.object_id,
                                                        "escort": extra.object_id})
        if mob is None or mob.object_id not in world.own_npc_hits:
            quest_npc_ids = needed | controller.escort_mob_ids
            ambush = [attacker for attacker in threats if _tid(attacker.npc_id) not in quest_npc_ids]
            if ambush and (attacker := combat.pick(ambush)) is not None:
                controller.assist_target = 0
                await combat.engage(attacker, combat.profile.attack or HUNT_SKILLS, threats=threats, single_target=True)
                await combat.sleep(0.2)
                continue
        if (mob and rest_budget > 0 and not threats and not combat.is_fighting()
                and await combat.regenerate(combat.hunt, before_travel=True)):
            # Живой баг Q401: боец брал нового моба на 9–60 % HP и погибал (2 смерти за 20 мин).
            # Отдых ограничен 120 с на шаг, чтобы не зависнуть, если HP не растёт.
            rest_budget -= 1.0
            deadline = max(deadline, combat.clock() + 30)
            await combat.sleep(1.0)
            continue
        if world.sitting:
            await client.stand()
            await combat.sleep(0.2)
            continue
        if mob:
            if (
                world.in_party and controller.mode() == "ask" and not controller._asked_for_help
                and (len(mobs) > 1 or world.hp_percent() <= controller.safety.min_hp or combat.clock() >= ask_after)
            ):
                controller._asked_for_help = True
                if step.requires_owner_kill:
                    await controller._say("Помоги с квестовым боем лечением и бафами. Цель должен добить я.")
                else:
                    await controller._say("Помоги с квестовым боем. Сначала я должен ударить цель.")
            # В Q215 aCis выдаёт предмет персонажу, нанесшему смертельный удар.
            assist = assist_peer and not step.requires_owner_kill
            first_hit_pending = assist and mob.object_id not in world.own_npc_hits
            controller.assist_target = mob.object_id if assist and not first_hit_pending else 0
            # Квестовое оружие (Q401: меч 1142) скрипт aCis проверяет только в правой руке при убийстве —
            # навыки им бить можно. Раньше бой шёл без навыков, и воин 20 ур. умирал от пауков (7 смертей).
            control_skill = step.opening_control_skill_id
            if required_skill:
                # Q227 требует попадания Disrupt Undead по каждому Revenant до его гибели.
                await combat.engage(mob, threats=mobs, single_target=True, required_damage_skill_id=required_skill)
            elif (
                control_skill and not first_hit_pending and mob.object_id not in controlled
                and await combat.try_quest_control(mob, control_skill)
            ):
                controlled.add(mob.object_id)
            else:
                skills = () if first_hit_pending else combat.profile.attack or HUNT_SKILLS
                await combat.engage(mob, skills, threats=mobs, single_target=True)
            attacked.add(mob.object_id)
        else:
            controller.assist_target = 0
            if LOGGER.isEnabledFor(logging.DEBUG) and combat.clock() >= getattr(controller, "_dbg_at", 0):
                controller._dbg_at = combat.clock() + 1
                near = [(a.object_id, a.npc_id, a.is_dead, a.is_attackable, round(world.me.distance_to(a)))
                        for a in world.npcs.values() if _tid(a.npc_id or 0) in {_tid(i) for i in needed}]
                LOGGER.debug("quest_no_target", extra={"visible": len(mobs), "near": near,
                                                       "blocked": sorted(combat._blocked_targets())})
            await combat.sip_potion()
            if combat.clock() >= next_search and len(tried) < MAX_HUNT_POINTS and not combat.is_fighting():
                origin = (world.me.x, world.me.y, world.me.z)
                world_ids = needed - _script_only(quest.script_mob_ids, origin)
                points = []
                if world_ids:
                    points = [approach] if approach is not None else spawn_search_points(world_ids, origin)
                if not points and not world_ids:
                    # Скриптовые мобы стоят у NPC, который их призвал. После
                    # смерти или релога возвращаемся к нему: aCis не даст
                    # новый спаун, пока живы прежние мобы этого игрока.
                    spawners = [s for s in quest.steps if s.npc_id and set(s.script_spawns) & needed]
                    if spawners:
                        spawner = next((s for s in spawners if s.cond_to == step.cond_from), spawners[0])
                    else:
                        spawner = None
                    npc = quest.npc(spawner.npc_id) if spawner else None
                    if npc and (npc.x or npc.y):
                        points = [(npc.x, npc.y, npc.z)]
                        if world.me.distance_to(points[0]) <= 600 and not respawn_asked:
                            if respawn_wait_until is None:
                                respawn_wait_until = combat.clock() + 10
                            elif combat.clock() >= respawn_wait_until:
                                respawn_asked = True
                                LOGGER.info("quest_respawn_request", extra={"quest": quest.quest_id, "npc": npc.id})
                                with combat.allow_quest_targets(spawner.script_spawns):
                                    await _do_talk(controller, quest, spawner, aborting, recover_for=step)
                                deadline = max(deadline, combat.clock() + 60)
                                continue
                if point := next((point for point in points if point not in tried), None):
                    tried.add(point)
                    next_search = combat.clock() + 20
                    stop_at = HUNT_APPROACH_DISTANCE if point == approach else 400
                    if world.me.distance_to(point) > stop_at:
                        ok, note = await _travel_for_quest(controller, *point, stop_travel, stop_at=stop_at)
                        if not ok and not hunt_finished():
                            return False, note
                        deadline = max(deadline, combat.clock() + 40)
        await combat.sleep(0.2)
    if world.me.is_dead:
        return False, "Квест прерван: смерть."
    return False, f"Не получилось подтвердить добычу или спаун шага «{step.id}»."


async def _do_class_change(
    controller: QuestController, quest: ProfessionQuest, aborting, *, path: ClassChangePath | None = None,
) -> str:
    client = controller.client
    me = client.world.me
    path = path or class_change_path(quest.target_class_id)
    if path and me.class_id == path.target_class_id:
        return f"Готово: «{quest.display()}», класс уже сменён."
    if path is None or path.source_class_id != me.class_id or not path.change_script:
        return f"Не получилось найти путь смены класса для «{quest.display()}»."
    second = path.profession_level == 2
    min_level = path.min_level if second else 20
    if (me.level or 1) < min_level:
        return f"Для смены класса нужен {min_level} уровень."
    required = path.mark_item_ids if second else (quest.mark_item_id,)

    def has_marks() -> bool:
        return bool(required) and all(client.world.item_count(item) > 0 for item in required)

    if not has_marks():
        return f"Для смены класса на {path.target_class} нужны все знаки выбранной ветки."
    profile = getattr(client, "profile", None)
    if quest.quest_id == 409 and getattr(profile, "name", None) == "mobius":
        # Raymond's normal first-class dialog in Mobius Gludio.
        npc_id, x, y, z, name = 30289, -12784, 121709, -2952, "Raymond"
        script, target, page = "ElfHumanWizardChange1", str(path.target_class_id), "30289-12.htm"
    else:
        master = class_change_master(quest, path, (me.x, me.y, me.z))
        if master is None:
            return "Не получилось найти мастера смены класса."
        npc_id, x, y, z, name = master.id, master.x, master.y, master.z, master.name
        script, target, page = path.change_script, path.key, path.dialog_pages.get(npc_id, "")
    ok, note = await _travel_for_quest(controller, x, y, z, aborting, stop_at=max(80, INTERACT_DISTANCE - 20))
    if not ok:
        return note or f"Не дошёл до {name}."

    async def changed() -> bool:
        return client.world.me.class_id == path.target_class_id

    def change_blocked() -> bool:
        return aborting() or client.world.me.class_id != path.source_class_id or not has_marks()

    _, clicked = await talk_npc_quest(
        client, npc_id, x, y, z, want=[target], via=[page],
        script=script, aborting=change_blocked,
        clicks=10, combat=controller.combat, advanced=changed,
    )
    if clicked:
        deadline = controller.combat.clock() + 8
        while not client.world.me.is_dead and not await changed() and controller.combat.clock() < deadline:
            await controller.combat.sleep(0.3)
    if await changed():
        try:
            await client.request_skill_list()
        except Exception:
            LOGGER.debug("quest_class_skill_refresh_failed", exc_info=True)
        return f"Готово: «{quest.display()}», сменил класс у {name}."
    if client.world.me.is_dead:
        return "Квест прерван: смерть."
    return f"Не получилось подтвердить смену класса у {name}."
