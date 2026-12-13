"""Обучение скиллов: только в безопасном окне, с согласия лидера, SoE/врата, возврат."""

from __future__ import annotations

import asyncio
import math
import logging
import re
import time
from collections.abc import Callable, Collection
from dataclasses import dataclass
from itertools import pairwise
from threading import Event

from l2bot.ai.approach import open_npc_html
from l2bot.ai.planner import (
    LearnPlan,
    PlannedSkill,
    STATUS_NEED_BOOK,
    format_ask,
    format_need_reports,
    plan_from_world,
)
from l2bot.data.protected_areas import protected_area_at, protected_entry
from l2bot.data.trainers import INTERACT_DISTANCE, nearest_trainer, trainer_in_town
from l2bot.data.combat_stats import npc_combat_info
from l2bot.data.levels import sync_level_from_exp
from l2bot.data.travel import (
    ADENA_ID,
    GatekeeperRoute,
    SOE_ITEMS,
    gatekeeper_routes,
    mithril_mines_landing,
    nearest_gatekeeper,
    nearest_town,
    town_at,
)
from l2bot.geo.conv import CELL_SIZE, STEP_CEILING, configured_geomap, geo_xy
from l2bot.geo.pathfind import AggroArea, Edge, Point, edge_towards, find_path, find_route

LONG_ROUTE_DISTANCE = 3000
MITHRIL_DESCENT_RADIUS = 300
MITHRIL_MAX_STEP_DROP = 600  # Предел, при котором текущая модель высоты ещё привязывается к геослою.
from l2bot.protocol.game import GameClient

LOGGER = logging.getLogger("l2bot.ai")

NEED_TOWN = "Мне нужно в город, чтобы выучить скиллы."
YES_WORDS = {"да", "иди", "yes", "go", "давай", "ага", "ок", "ok", "хорошо"}

AskFn = Callable[[str], asyncio.Future | None]


def learn_mode(value: str | None) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto_full", "autofull", "full", "auto"}:
        return "auto_full"
    return "ask"


def is_learn_yes(text: str) -> bool:
    norm = re.sub(r"[^\w\sа-яё]+", "", (text or "").strip().lower(), flags=re.I)
    return norm in YES_WORDS


class Safety:
    def __init__(
        self,
        *,
        min_hp: int = 50,
        min_mp: int = 20,
        combat_window: float = 8.0,
        aggro_radius: int = 1500,
    ) -> None:
        self.min_hp = min_hp
        self.min_mp = min_mp
        self.combat_window = combat_window
        self.aggro_radius = aggro_radius

    def reason(self, client: GameClient, *, check_mp: bool = True) -> str | None:
        world = client.world
        me = world.me
        if me.is_dead:
            return "мертв"
        if world.in_dangerous_zone():
            return "опасная зона"
        if world.hp_percent() < self.min_hp:
            return "мало HP"
        if check_mp and world.mp_percent() < self.min_mp:
            return "мало MP"
        if world.in_combat(me.object_id, self.combat_window):
            return "я в бою"
        if world.party_leader_id and world.in_combat(world.party_leader_id, self.combat_window):
            return "лидер в бою"
        for oid in list(world.party):
            if world.in_combat(oid, self.combat_window):
                return "член пати в бою"
        now = time.time()
        for oid, ts in list(world.last_aggressors.items()):
            if now - ts > self.combat_window:
                continue
            npc = world.npcs.get(oid)
            if npc is None or npc.is_dead:
                continue
            if npc.distance_to(me) <= self.aggro_radius:
                return "моб в агрессии рядом"
            leader = world.players.get(world.party_leader_id) or world.party.get(world.party_leader_id)
            if leader is not None:
                lx, ly, lz = getattr(leader, "x", me.x), getattr(leader, "y", me.y), getattr(leader, "z", me.z)
                if npc.distance_to((lx, ly, lz)) <= self.aggro_radius:
                    return "моб бьёт лидера"
        return None

    def ok(self, client: GameClient) -> bool:
        return self.reason(client) is None


class LearnController:
    """Состояние планировщика + отложенное выполнение у компаньона."""

    def __init__(self, client: GameClient, config) -> None:
        self.client = client
        self.config = config
        self.plan: LearnPlan | None = None
        self.approved = False
        self.force = False
        self.busy = False
        self.interrupted = False
        self._last_sig = ""
        self._last_ask_at = 0.0
        self._last_need_at = 0.0
        self._last_sp = -1
        self._last_level = 0
        self._last_inv = -1
        self._said_wait_combat = False
        self._next_try = 0.0
        self.last_report: str = ""
        self.messages: list[str] = []
        self.return_point: tuple[int, int, int] | None = None
        self.shop = None

    def mode(self) -> str:
        return learn_mode(getattr(self.config, "learn_skills", "ask"))

    def remind_sec(self) -> float:
        minutes = getattr(self.config, "learn_remind_minutes", 5)
        if minutes is None:
            minutes = 5
        # 0 или меньше — короткое напоминание (живые тесты).
        if float(minutes) <= 0:
            return 5.0
        return max(30.0, float(minutes) * 60.0)

    def safety(self) -> Safety:
        return Safety(
            min_hp=int(getattr(self.config, "learn_min_hp_percent", 50) or 50),
            min_mp=int(getattr(self.config, "learn_min_mp_percent", 20) or 20),
            combat_window=float(getattr(self.config, "learn_combat_timeout", 8) or 8),
        )

    def recompute(self) -> LearnPlan:
        self.plan = plan_from_world(self.client.world, self.client.world.me.class_id)
        return self.plan

    def _changed(self) -> bool:
        world = self.client.world
        sig = (
            int(world.me.level or 0),
            int(world.sp or 0),
            int(world.inv_revision or 0),
            int(world.me.class_id or 0),
            tuple(sorted((s.skill_id, s.level) for s in world.skills.values())),
        )
        key = repr(sig)
        if key != self._last_sig:
            self._last_sig = key
            return True
        return False

    def accept_yes(self) -> None:
        self.approved = True
        self.force = True

    def request_now(self) -> None:
        self.force = True
        self.approved = True

    async def tick(self, *, recovering: bool = False) -> bool:
        """Вернуть True, если этот тик занят обучением (компаньон не должен ходить в ассист)."""
        try:
            return await self._tick_body(recovering=recovering)
        except Exception:
            LOGGER.exception("learn_tick_failed")
            return False

    async def _tick_body(self, *, recovering: bool = False) -> bool:
        world = self.client.world
        if not world.entered or self.busy:
            return self.busy
        # опыт мог перейти порог раньше, чем пришёл UserInfo
        if sync_level_from_exp(world):
            LOGGER.info("learn_level_from_exp", extra={"level": world.me.level, "exp": int(world.exp or 0)})
        if self.plan is not None and self.plan.class_id != world.me.class_id:
            self._last_ask_at = self._last_need_at = self._next_try = 0.0
            if not self.force:
                self.approved = False
        shop = getattr(self, "shop", None)
        shop_on = shop is not None and (shop.mode() != "off" or shop.force)
        shop_needs = bool(shop_on and shop.has_needs())
        if time.monotonic() < self._next_try and not self.force and not (shop and shop.force):
            return False
        learn_on = not (self.mode() == "off" and not self.force)
        if shop_on:
            notice = shop.notice()
            if notice:
                await self._say(notice)
        if not learn_on and not shop_needs:
            if self._changed():
                self.recompute()
            return False
        if self._changed() or self.plan is None:
            self.recompute()
        plan = self.plan
        if plan is None and not shop_needs:
            return False

        now = time.monotonic()
        if learn_on and plan is not None and plan.blockers and (now - self._last_need_at) >= self.remind_sec():
            for msg in format_need_reports(plan):
                await self._say(msg)
            self._last_need_at = now

        learn_ready = bool(learn_on and plan is not None and plan.ready)
        if not learn_ready and not shop_needs:
            return False

        mode = self.mode()
        learn_go = bool(learn_ready and (self.force or self.approved or mode == "auto_full"))
        shop_go = bool(shop_needs and shop.wants_go())
        if shop_needs and shop.approved and not shop_go:
            shop.finish()
            self._last_ask_at = 0.0
        go = learn_go or shop_go
        if not go:
            if (now - self._last_ask_at) >= self.remind_sec() or self._last_ask_at == 0.0:
                if shop_needs:
                    shop.note_ask()
                await self._say(_format_town_ask(plan if learn_ready else None, shop.plan if shop_needs else None))
                self._last_ask_at = now
            return False

        safety = Safety(min_hp=0, min_mp=0) if recovering and shop_go and not learn_go else self.safety()
        reason = safety.reason(self.client)
        if reason:
            if not self._said_wait_combat:
                await self._say(f"Сейчас не безопасно идти в город ({reason}). Пойду, когда бой закончится.")
                self._said_wait_combat = True
            return False
        self._said_wait_combat = False
        self._next_try = 0.0
        await self._run_mission(do_learn=learn_go, do_shop=shop_go)
        return True

    async def _run_mission(self, *, do_learn: bool, do_shop: bool) -> None:
        self.busy = True
        self.interrupted = False
        world = self.client.world
        self.return_point = world.party_leader_position() or (world.me.x, world.me.y, world.me.z)
        if do_learn:
            self.force = False
        shop = getattr(self, "shop", None)
        text = ""
        shop_plan = None
        try:
            shop_plan = shop.mission_plan() if do_shop and shop else None
            if shop_plan is not None and not (shop_plan.needs or shop_plan.sales or shop_plan.warehouse):
                self._last_ask_at = 0.0
                shop.finish()
                shop_plan = None
            do_shop = shop_plan is not None
            if not do_learn and not do_shop:
                return
            text = await run_learn_mission(
                self.client,
                return_to=self.return_point,
                should_abort=lambda: self.interrupted,
                do_learn=do_learn,
                shop_plan=shop_plan,
            )
            self.last_report = text
            LOGGER.info("learn_done", extra={"text": text})
            await self._say(text)
        except Exception:
            LOGGER.exception("learn_failed")
            text = "Не получилось сходить в город."
            await self._say(text)
        finally:
            self.busy = False
            failed = not text or any(
                s in text.casefold()
                for s in ("не дошёл", "не получилось", "не открыл витрину", "отложил до", "отложена до")
            )
            shop = getattr(self, "shop", None)
            if do_shop and shop is not None and shop_plan and shop_plan.warehouse:
                shop.defer_warehouse()
            if failed:
                # согласие лидера сохраняем — повторим путь
                if do_learn:
                    self.approved = True
                if do_shop and shop is not None:
                    shop.approved = True
                self._next_try = time.monotonic() + 4.0
            else:
                if do_learn:
                    self.approved = False
                if do_shop and shop is not None:
                    shop.finish()
                    self._last_ask_at = 0.0
                self._next_try = time.monotonic() + 8.0
            self.recompute()

    def on_attacked(self) -> None:
        if self.busy:
            self.interrupted = True

    async def _say(self, text: str) -> None:
        if not text:
            return
        self.last_report = text
        self.messages.append(text)
        LOGGER.info("learn_say", extra={"text": text})
        try:
            await self.client.say_party(text)
        except Exception:
            LOGGER.debug("learn_say_failed", exc_info=True)


async def learn_available_skills(client: GameClient, *, class_id: int | None = None) -> str:
    """Совместимость: выучить у тренера, если он уже в этом городе; иначе полная миссия."""
    world = client.world
    cid = int(class_id or world.me.class_id or 0)
    if trainer_in_town(cid, world.me.x, world.me.y) is not None:
        return await _learn_at_trainer(client, cid)
    return await run_learn_mission(client)


def _format_town_ask(learn_plan, shop_plan) -> str:
    learn_ask = format_ask(learn_plan) if learn_plan and learn_plan.ready else ""
    if shop_plan is None:
        return learn_ask or "Сходить в город?"
    from l2bot.ai.shopper import format_shop_ask

    return " ".join(part for part in (learn_ask, format_shop_ask(shop_plan)) if part)


async def run_learn_mission(
    client: GameClient,
    *,
    return_to: tuple[int, int, int] | None = None,
    should_abort: Callable[[], bool] | None = None,
    do_learn: bool = True,
    shop_plan=None,
) -> str:
    world = client.world
    cid = int(world.me.class_id or 0)
    start = (world.me.x, world.me.y, world.me.z)
    home = return_to or start
    learned: list[str] = []

    def aborting() -> bool:
        return bool((should_abort and should_abort()) or safety.reason(client))

    safety = Safety(min_hp=0, min_mp=0)

    if aborting():
        return "Поездка в город отложена до безопасного окна."
    if do_learn:
        arrived, travel_note = await _travel_to_trainer(client, cid, aborting)
    else:
        arrived, travel_note = await _travel_to_shop(client, shop_plan, aborting)
    if aborting():
        await _try_return(client, home, aborting)
        return "Меня атаковали, поездка в город отложена."
    if not arrived:
        return travel_note or NEED_TOWN

    result = ""
    if do_learn:
        result = await _learn_at_trainer(client, cid)
        if result.startswith("Выучил:"):
            learned = [p.strip(" .") for p in result[len("Выучил:") :].split(",") if p.strip()]
    shop_text = ""
    if shop_plan is not None and (shop_plan.needs or shop_plan.sales or shop_plan.warehouse):
        from l2bot.ai.shopper import buy_needed
        # после тренера магазин часто ещё далеко (спуск в деревню) — идём отдельно и пробуем дважды
        arrived_shop, shop_note = True, ""
        if do_learn:
            arrived_shop, shop_note = await _travel_to_shop(client, shop_plan, aborting)
            if not arrived_shop and not aborting():
                arrived_shop, shop_note = await _travel_to_shop(client, shop_plan, aborting)
        if arrived_shop and not aborting():
            shop_text = await buy_needed(client, shop_plan, aborting)
        elif aborting():
            shop_text = "Поездку в магазин отложил до безопасного окна."
        else:
            shop_text = shop_note or "Не дошёл до магазина."
    summary = " ".join(p for p in (result, shop_text) if p).strip()
    back = await _try_return(client, home, aborting)
    if back:
        return summary or "Готово."
    town = nearest_town(world.me.x, world.me.y)
    town_name = town.name_ru if town else "неизвестном городе"
    if summary:
        return f"{summary.rstrip('.')}, жду в городе {town_name}"
    names = ", ".join(learned) if learned else "скиллы"
    return f"Выучил {names}, жду в городе {town_name}"


async def _travel_to_shop(client: GameClient, shop_plan, aborting: Callable[[], bool]) -> tuple[bool, str]:
    """Доехать до ближайшего нужного торговца: пешком, SoE или врата."""
    world = client.world
    from l2bot.ai.shopper import shop_destination
    target = shop_destination(world, shop_plan) if shop_plan is not None else None
    if target is None:
        return False, "Не знаю магазина для нужных предметов."
    if target.distance_xy(world.me.x, world.me.y) <= 8000:
        ok = await _walk_to(client, target.x, target.y, target.z, 200, aborting, timeout=150)
        return ok, "" if ok else "Не дошёл до магазина."
    soe_oid = None
    for item_id in SOE_ITEMS:
        soe_oid = world.item_object_id(item_id)
        if soe_oid:
            break
    if soe_oid:
        ok = await _use_soe(client, soe_oid, aborting)
        if ok:
            target = shop_destination(world, shop_plan) or target
            walked = await _walk_to(client, target.x, target.y, target.z, max(80, INTERACT_DISTANCE - 20), aborting)
            return walked, "" if walked else "После телепорта не дошёл до магазина."
    ok, note = await _gatekeeper_towards(client, target.x, target.y, aborting, town=True)
    if ok:
        target = shop_destination(world, shop_plan) or target
        walked = await _walk_to(client, target.x, target.y, target.z, max(80, INTERACT_DISTANCE - 20), aborting)
        return walked, "" if walked else (note or "После телепорта не дошёл до магазина.")
    return False, note or "Нет свитка SoE и не могу добраться до магазина."


async def _travel_to_trainer(client: GameClient, class_id: int, aborting: Callable[[], bool]) -> tuple[bool, str]:
    world = client.world
    # «уже в городе» только если тренер реально рядом, иначе SoE/врата
    trainer = trainer_in_town(class_id, world.me.x, world.me.y, radius=6000)
    if trainer is not None:
        ok = await _walk_to(client, trainer.x, trainer.y, trainer.z, max(60, INTERACT_DISTANCE - 70), aborting)
        return ok, "" if ok else "Не могу дойти до тренера."

    # SoE, если есть.
    soe_oid = None
    for item_id in SOE_ITEMS:
        soe_oid = world.item_object_id(item_id)
        if soe_oid:
            LOGGER.info("learn_use_soe", extra={"item": item_id, "oid": soe_oid})
            break
    if soe_oid:
        ok = await _use_soe(client, soe_oid, aborting)
        if aborting() and not ok:
            return False, "Меня атаковали, учение отложено."
        if ok:
            trainer = trainer_in_town(class_id, client.world.me.x, client.world.me.y)
            if trainer is None:
                trainer = nearest_trainer(class_id, client.world.me.x, client.world.me.y)
            if trainer is None:
                return False, "После телепорта не нашёл тренера."
            walked = await _walk_to(client, trainer.x, trainer.y, trainer.z, max(60, INTERACT_DISTANCE - 70), aborting)
            return walked, "" if walked else "Не могу дойти до тренера."
        # SoE не сработал — пробуем врата.

    return await _gatekeeper_to_trainer(client, class_id, aborting)


async def _use_soe(client: GameClient, object_id: int, aborting: Callable[[], bool]) -> bool:
    client.clear_teleport()
    await client.use_item(object_id)
    deadline = time.monotonic() + 25.0
    while time.monotonic() < deadline:
        if client.world.last_teleport:
            await client.appearing()
            await asyncio.sleep(0.6)
            await client.validate_position()
            LOGGER.info("learn_soe_done", extra={"pos": client.world.last_teleport})
            return True
        if aborting():
            # попытка сбить каст шагом в сторону
            me = client.world.me
            try:
                await client.move_to(me.x + 40, me.y, me.z)
            except Exception:
                LOGGER.debug("soe_cancel_move_failed", exc_info=True)
            LOGGER.info("learn_soe_aborted")
            return False
        await asyncio.sleep(0.2)
    return False


async def _gatekeeper_to_trainer(
    client: GameClient, class_id: int, aborting: Callable[[], bool]
) -> tuple[bool, str]:
    target = nearest_trainer(class_id, client.world.me.x, client.world.me.y)
    if target is None:
        return False, "Не знаю тренера для моего класса."
    dest_xy = (target.x, target.y)
    ok, note = await _gatekeeper_towards(client, dest_xy[0], dest_xy[1], aborting, town=True)
    if not ok:
        # пешком до ближайших городских врат, если недалеко
        gk = nearest_gatekeeper(client.world.me.x, client.world.me.y, town=True)
        if gk is not None and gk.distance_xy(client.world.me.x, client.world.me.y) < 80000:
            walked = await _walk_to(client, gk.x, gk.y, gk.z, max(80, INTERACT_DISTANCE - 20), aborting)
            if walked and not aborting():
                ok, note = await _gatekeeper_towards(
                    client, dest_xy[0], dest_xy[1], aborting, already_there=True, town=True
                )
        if not ok:
            # последний шанс: идти пешком, если тренер не слишком далеко
            if target.distance_xy(client.world.me.x, client.world.me.y) <= 80000:
                walked = await _walk_to(client, target.x, target.y, target.z, max(60, INTERACT_DISTANCE - 70), aborting)
                return walked, "" if walked else (note or "Не дошёл до тренера пешком.")
            return False, note or "Нет свитка SoE и не могу добраться до врат."
    trainer = trainer_in_town(class_id, client.world.me.x, client.world.me.y) or target
    walked = await _walk_to(client, trainer.x, trainer.y, trainer.z, max(60, INTERACT_DISTANCE - 70), aborting)
    return walked, "" if walked else "После телепорта не дошёл до тренера."


async def _gatekeeper_towards(
    client: GameClient,
    x: int,
    y: int,
    aborting: Callable[[], bool],
    *,
    already_there: bool = False,
    town: bool = False,
    better_than_walk: bool = False,
    approach_limit: int = 40_000,
) -> tuple[bool, str]:
    if aborting():
        return False, "Меня атаковали, переход отложен."
    world = client.world
    budget = world.item_counts()
    budget[ADENA_ID] = int(world.adena or 0)
    planner = gatekeeper_routes
    options = {}
    if getattr(getattr(client, "profile", None), "name", None) == "mobius":
        from l2bot.data.mobius import gatekeeper_routes as mobius_routes

        planner = mobius_routes
        options["level"] = world.me.level
        options["on_base_class"] = world.on_base_class
    routes = await asyncio.to_thread(
        planner, world.me.x, world.me.y, x, y, budget, town_only=town,
        approach_limit=250 if already_there else approach_limit, better_than_walk=better_than_walk,
        **options,
    )
    if aborting():
        return False, "Меня атаковали, переход отложен."
    note = "Нет подходящего доступного телепорта."
    LOGGER.info("gk_routes", extra={"to": f"{x},{y}", "adena": budget.get(ADENA_ID, 0), "better": better_than_walk,
                                    "routes": [(r.gatekeeper.npc_id, r.dest.desc, r.dest.price_count) for r in routes[:3]]})
    for route in routes[:2]:
        if aborting():
            return False, "Меня атаковали, переход отложен."
        ok, note = await _take_gatekeeper(client, route, aborting)
        if ok:
            return True, ""
    return False, note


GK_WALK_FALLBACK = 600


async def _take_gatekeeper(
    client: GameClient, route: GatekeeperRoute, aborting: Callable[[], bool],
) -> tuple[bool, str]:
    gk, dest = route.gatekeeper, route.dest
    if client.world.me.distance_to((gk.x, gk.y, gk.z)) > 250:
        if not await _walk_to(client, gk.x, gk.y, gk.z, max(80, INTERACT_DISTANCE - 20), aborting):
            # Геодата может не пустить в точку спауна (постамент, модель NPC).
            # Если gatekeeper уже виден рядом, к нему подведёт MoveToPawn.
            if aborting() or client.world.me.distance_to((gk.x, gk.y, gk.z)) > GK_WALK_FALLBACK:
                return False, "Не дошёл до gatekeeper."
            LOGGER.info("gk_walk_fallback", extra={"dist": int(client.world.me.distance_to((gk.x, gk.y, gk.z)))})
    if aborting():
        return False, "Меня атаковали, переход отложен."

    LOGGER.info(
        "gk_search",
        extra={"want": gk.npc_id, "near": _nearby_npc_brief(client, gk.x, gk.y, 1500), "npc_total": len(client.world.npcs)},
    )
    npc = await _wait_visible(client, gk.npc_id, gk.x, gk.y, timeout=12.0)
    if npc is None:
        near = _nearby_npc_brief(client, gk.x, gk.y, 1500)
        LOGGER.info("gk_not_visible", extra={"want": gk.npc_id, "near": near})
        return False, "Не вижу gatekeeper."

    world = client.world
    balance = (world.adena or 0) if dest.price_id == ADENA_ID else world.item_count(dest.price_id)
    if dest.price_count > balance:
        return False, "Не хватает средств на телепорт."

    html = await _open_gk_dialog(client, npc, aborting)
    if not html:
        near = _nearby_npc_brief(client, npc.x, npc.y, 400)
        LOGGER.info("gk_no_html", extra={"oid": npc.object_id, "tid": gk.npc_id, "near": near})
        return False, "Gatekeeper не открыл диалог."
    index = dest.index
    if dest.typ == "MOBIUS_NORMAL":
        from l2bot.data.mobius import server_bypass_interval

        prefix = f"npc_{npc.object_id}_"
        menu = re.search(rf'bypass(?:\s+-h)?\s+({prefix}showTeleports)(?=["\'])', html, re.I)
        if menu is None:
            return False, "Gatekeeper Mobius не открыл обычные маршруты."
        await _hold_for_interact(client, npc)
        client.clear_html()
        await client.bypass(menu.group(1))
        html = await client.wait_html(timeout=5.0) or ""
        suffix = f"teleport NORMAL {index}"
        link = re.search(rf'bypass(?:\s+-h)?\s+({prefix}{suffix})(?=["\'])', html, re.I)
        if link is None:
            return False, "Gatekeeper Mobius не предложил нужный маршрут."
        # Both menu and destination pass through the same Mobius flood protector.
        await asyncio.sleep(server_bypass_interval())
        commands = (link.group(1),)
    elif dest.typ == "INSTANT":
        suffix = f"instant_teleport {index}"
        link = re.search(rf'bypass(?:\s+-h)?\s+(npc_{npc.object_id}_{re.escape(suffix)})\b', html, re.I)
        if link is None:
            return False, "Gatekeeper не предложил переход."
        commands = (link.group(1),)
    else:
        # Сервер проверяет расстояние до NPC при открытии списка и выборе билета.
        await _hold_for_interact(client, npc)
        client.clear_html()
        await _gk_bypass(client, npc.object_id, "teleport_request", html)
        html = await client.wait_html(timeout=5.0) or html
        m = _pick_teleport_index(html, dest.desc, dest.index)
        if m is not None:
            index = m
        suffix = f"teleport {index}"
        commands = (f"npc_{npc.object_id}_{suffix}", f"bypass -h npc_{npc.object_id}_{suffix}")
    await _hold_for_interact(client, npc)
    loc = None
    for cmd in commands:
        if aborting():
            return False, "Меня атаковали, переход отложен."
        client.clear_teleport()
        # событие взводим до отправки, чтобы не пропустить быстрый пакет
        await _gk_bypass(client, npc.object_id, suffix, html, raw=cmd)
        loc = await client.wait_teleport(timeout=8.0)
        if loc:
            break
        LOGGER.info(
            "gk_teleport_retry",
            extra={"tid": gk.npc_id, "index": index, "desc": dest.desc, "cmd": cmd, "html": (html or "")[:300]},
        )
        await _hold_for_interact(client, npc)
    if not loc:
        LOGGER.info("gk_teleport_failed", extra={"tid": gk.npc_id, "index": index, "desc": dest.desc, "html": (html or "")[:300]})
        return False, "Телепорт через врата не сработал."
    await client.appearing()
    await asyncio.sleep(0.6)
    await client.validate_position()
    LOGGER.info("learn_gk_teleport", extra={"desc": dest.desc, "pos": loc, "price": dest.price_count})
    return True, ""


async def _hold_for_interact(client: GameClient, npc) -> None:
    """Подойти ближе 220; дальше сервер доведёт MoveToPawn после Action."""
    me = client.world.me
    if me.distance_to(npc) > 220:
        await _walk_to(client, npc.x, npc.y, npc.z, 200, lambda: False, timeout=15)
    try:
        await client.validate_position()
    except Exception:
        pass
    await asyncio.sleep(0.1)


async def _gk_bypass(client: GameClient, oid: int, suffix: str, html: str, *, raw: str | None = None) -> None:
    """Отправить bypass в том виде, в каком ссылка стоит в HTML."""
    command = raw or f"npc_{oid}_{suffix}"
    if html:
        exact = re.search(rf'bypass(?:\s+-h)?\s+(npc_{oid}_{re.escape(suffix)})', html, re.I)
        if exact:
            command = exact.group(1)
    await client.bypass(command)


async def _open_gk_dialog(client: GameClient, npc, aborting: Callable[[], bool]) -> str:
    me = client.world.me
    if me.distance_to(npc) > 80:
        await _walk_to(client, npc.x, npc.y, npc.z, 50, aborting, timeout=20)
        if aborting():
            return ""
    html = await open_npc_html(client, npc.object_id, first_timeout=3.0, retry_timeout=5.0, attempts=3, pause=0.5)
    return html or client.world.last_html or ""


def _pick_teleport_index(html: str, desc: str, fallback: int) -> int | None:
    # bypass -h npc_OID_teleport INDEX
    if desc:
        pat = re.compile(
            rf'bypass(?:\s+-h)?\s+npc_\d+_teleport\s+(\d+)[^>]*>\s*{re.escape(desc)}',
            re.I,
        )
        m = pat.search(html)
        if m:
            return int(m.group(1))
    m = re.search(rf"npc_\d+_teleport\s+({fallback})\b", html)
    if m:
        return int(m.group(1))
    return fallback


async def _try_return(
    client: GameClient, home: tuple[int, int, int], aborting: Callable[[], bool]
) -> bool:
    world = client.world
    home = world.party_leader_position() or home
    me = client.world.me
    if me.distance_to(home) <= 800:
        return True
    here = town_at(me.x, me.y)
    dest_town = town_at(home[0], home[1])
    if here is not None and dest_town is not None and here.key == dest_town.key:
        return await _walk_to(client, home[0], home[1], home[2], 400, aborting, timeout=90)
    remaining = me.distance_to(home)
    # если уже относительно близко — сразу пешком (без врат)
    if remaining <= 2500:
        return await _walk_to(client, home[0], home[1], home[2], 400, aborting, timeout=90)
    ok, _ = await _gatekeeper_towards(client, home[0], home[1], aborting, town=False)
    if not ok and remaining <= 25000:
        # врата не вышло — пробуем пешком, если ещё не слишком далеко
        return await _walk_to(client, home[0], home[1], home[2], 400, aborting, timeout=180)
    if not ok:
        return False
    home = world.party_leader_position() or home
    left = client.world.me.distance_to(home)
    timeout = 180 if left > 4000 else 90
    if await _walk_to(client, home[0], home[1], home[2], 400, aborting, timeout=timeout):
        return True
    return client.world.me.distance_to(home) <= 800


async def _learn_at_trainer(client: GameClient, class_id: int) -> str:
    world = client.world
    trainer = trainer_in_town(class_id, world.me.x, world.me.y) or nearest_trainer(class_id, world.me.x, world.me.y)
    if trainer is None:
        return NEED_TOWN
    npc = await _wait_visible(client, trainer.npc_id, trainer.x, trainer.y, timeout=8.0)
    if npc is None:
        nearby = [
            (n.npc_id, n.name, int(n.distance_to((trainer.x, trainer.y, trainer.z))))
            for n in client.world.npcs.values()
            if not n.is_attackable
        ][:8]
        LOGGER.warning("learn_trainer_not_visible", extra={"npc": trainer.npc_id, "nearby": nearby})
        return "Не вижу тренера."

    if not await _walk_to(client, npc.x, npc.y, npc.z, 80, lambda: False, timeout=30):
        return "Не могу дойти до тренера."
    # сервер проверяет 3D-радиус 150 на момент bypass — не двигаемся после диалога
    await client.validate_position()
    await asyncio.sleep(0.8)

    client.clear_html()
    client.clear_acquire()
    html = await open_npc_html(client, npc.object_id, first_timeout=3.0, retry_timeout=5.0, pause=0.5) or client.world.last_html
    LOGGER.info("learn_trainer_html", extra={"oid": npc.object_id, "html": (html or "")[:240]})
    bypass = _skill_bypass(html or "", npc.object_id)
    if not bypass:
        if not html:
            LOGGER.warning("learn_no_html", extra={"oid": npc.object_id})
            return "Тренер не открыл диалог."
        LOGGER.warning("learn_no_skill_link", extra={"html": html[:200]})
        return "У этого тренера нет обучения скиллов."

    client.clear_acquire()
    await asyncio.sleep(0.2)
    await client.bypass(bypass)
    offers = await client.wait_acquire(timeout=5.0)
    if not offers:
        LOGGER.info("learn_acquire_empty_retry", extra={"bypass": bypass})
        client.clear_html()
        client.clear_acquire()
        html2 = await open_npc_html(client, npc.object_id) or client.world.last_html
        bypass2 = _skill_bypass(html2 or "", npc.object_id) or bypass
        await asyncio.sleep(0.2)
        client.clear_acquire()
        await client.bypass(bypass2)
        offers = await client.wait_acquire(timeout=5.0)
    LOGGER.info("learn_offers", extra={"count": len(offers), "ids": [(o.skill_id, o.level, o.sp_cost) for o in offers[:12]]})
    plan = plan_from_world(world, class_id)
    ready_ids = {(s.skill_id, s.level) for s in plan.ready}
    learned: list[str] = []
    skipped_sp = 0
    skipped_book = 0
    offers = sorted(offers, key=lambda o: (o.skill_id, o.level))
    for offer in offers:
        if offer.skill_type != 0:
            continue
        if ready_ids and (offer.skill_id, offer.level) not in ready_ids:
            # всё равно можно выучить, если планировщик сказал ready позже / сервер дал оффер
            # но без книги/SP не лезем.
            pass
        if offer.sp_cost > (world.sp or 0):
            skipped_sp += 1
            continue
        client.clear_acquire()
        await client.request_acquire_skill_info(offer.skill_id, offer.level, offer.skill_type)
        info = await client.wait_acquire_info(timeout=2.0)
        if info is not None:
            book_ok = True
            for typ, item_id, count, _unk in info.reqs:
                if typ == 99:
                    have = world.item_count(item_id)
                    if have < max(1, count):
                        book_ok = False
                        skipped_book += 1
                        LOGGER.info(
                            "learn_skip_book",
                            extra={"skill": offer.skill_id, "item": item_id, "have": have},
                        )
                        break
                elif typ == 0 and item_id == 57 and count > (world.adena or 0):
                    book_ok = False
                    break
            if not book_ok:
                continue
        before = world.skills.get(offer.skill_id)
        await client.request_acquire_skill(offer.skill_id, offer.level, offer.skill_type)
        ok = await _wait_learned(world, offer.skill_id, offer.level, timeout=3.0)
        if ok:
            from l2bot.data.skilltree import skill_name

            learned.append(skill_name(offer.skill_id))
            LOGGER.info("skill_learned", extra={"skill": offer.skill_id, "level": offer.level, "sp": offer.sp_cost})
        await asyncio.sleep(0.25)

    await client.request_skill_list()
    if not learned:
        if skipped_book and skipped_sp:
            return "Сейчас не могу выучить новые скиллы (мало SP или нет книги)."
        if skipped_book:
            return "Не могу выучить скиллы: нет нужной книги."
        if skipped_sp:
            return "Не могу выучить скиллы: не хватает SP."
        return "Новых скиллов для моего уровня нет."
    return "Выучил: " + ", ".join(learned) + "."


def _tid(npc_id: int) -> int:
    nid = int(npc_id or 0)
    return nid - 1_000_000 if nid >= 1_000_000 else nid


def _nearby_npc_brief(client: GameClient, x: int, y: int, radius: int) -> list[tuple[int, int]]:
    rows: list[tuple[int, int]] = []
    for npc in client.world.npcs.values():
        if npc.is_dead and npc.is_attackable:
            continue
        d = int(((npc.x - x) ** 2 + (npc.y - y) ** 2) ** 0.5)
        if d <= radius:
            rows.append((_tid(npc.npc_id), d))
    rows.sort(key=lambda r: r[1])
    return rows[:12]


def _visible_npc(client: GameClient, npc_id: int, x: int, y: int):
    want = _tid(npc_id)
    best = None
    best_d = 1e12
    for npc in client.world.npcs.values():
        if (npc.is_dead and npc.is_attackable) or _tid(npc.npc_id) != want:
            continue
        d = (npc.x - x) ** 2 + (npc.y - y) ** 2
        if d < best_d:
            best, best_d = npc, d
    if best is not None:
        return best
    return None


async def _wait_visible(client: GameClient, npc_id: int, x: int, y: int, timeout: float = 8.0):
    end = time.monotonic() + timeout
    npc = _visible_npc(client, npc_id, x, y)
    while npc is None and time.monotonic() < end:
        await asyncio.sleep(0.3)
        npc = _visible_npc(client, npc_id, x, y)
    return npc


def _skill_bypass(html: str, object_id: int) -> str | None:
    if not html:
        return None
    m = re.search(r"bypass(?:\s+-h)?\s+(npc_\d+_SkillList)\b", html, re.I)
    if m:
        return m.group(1)
    if "SkillList" in html:
        return f"npc_{object_id}_SkillList"
    return None


def _offset_xy(sx: int, sy: int, tx: int, ty: int, standoff: int) -> tuple[int, int]:
    dx, dy = sx - tx, sy - ty
    n = math.hypot(dx, dy)
    if n < 1:
        return tx + standoff, ty
    return int(tx + dx / n * standoff), int(ty + dy / n * standoff)


def _line_hops(sx: int, sy: int, sz: int, tx: int, ty: int, tz: int, step: int = 600) -> list[tuple[int, int, int]]:
    dist = math.hypot(tx - sx, ty - sy)
    if dist <= step:
        return [(tx, ty, tz)]
    n = max(1, int(math.ceil(dist / step)))
    hops = []
    for i in range(1, n + 1):
        k = i / n
        hops.append((int(sx + (tx - sx) * k), int(sy + (ty - sy) * k), int(sz + (tz - sz) * k)))
    return hops


AGGRO_REPLANS = 4      # сколько раз перестроить путь из-за нового агрессивного моба на пути
AGGRO_REPLAN_TIMEOUT = 45.0
AGGRO_CHECK_EVERY = 6  # проверять каждые N точек пути
AGGRO_LOOKAHEAD = 40   # смотреть столько точек вперёд


def _is_route_threat_level(mob_level: int, player_level: int) -> bool:
    return not (mob_level and player_level and mob_level < player_level - 3)


def _new_threat_on_path(world, ahead, planned_oids: Collection[int]) -> bool:
    """Появился агрессивный моб (не слабее нас − 3), которого при планировании не было, и путь идёт через его агро.

    Живой круг 4 (Q211, Bee Hive): путь строился у GK, где Hatu ещё не видно; потом шли прямо сквозь них.
    """
    me = world.me
    for oid, mob in world.npcs.items():
        if oid in planned_oids or not mob.is_attackable or mob.is_dead:
            continue
        info = npc_combat_info(mob.npc_id % 1_000_000)
        if info.aggro_range <= 0 or not _is_route_threat_level(mob.level, me.level):
            continue
        reach = (info.aggro_range + 100) ** 2
        for px, py, pz in ahead:
            if (px - mob.x) ** 2 + (py - mob.y) ** 2 < reach and abs(pz - mob.z) < 500:
                return True
    return False


def _near_mithril_landing(
    origin: tuple[int, int, int], goal: tuple[int, int, int],
) -> tuple[int, int, int] | None:
    if origin[2] - goal[2] <= LONG_ROUTE_DISTANCE:
        return None
    landing = mithril_mines_landing()
    if (landing is not None and abs(origin[2] - landing[2]) < STEP_CEILING
            and math.dist(origin, landing) <= LONG_ROUTE_DISTANCE):
        return landing
    return None


@dataclass(frozen=True)
class _MithrilRoute:
    goal: Point
    stop_at: int
    waypoints: tuple[Point, ...]


def _saved_mithril_route(client: GameClient, goal: Point, stop_at: int) -> _MithrilRoute | None:
    saved = getattr(client, "_mithril_route", None)
    if saved is not None and saved.goal == goal and saved.stop_at == stop_at:
        return saved
    return None


async def _walk_to(
    client: GameClient,
    x: int,
    y: int,
    z: int,
    stop_at: int,
    aborting: Callable[[], bool] | None = None,
    timeout: float = 90.0,
    *,
    avoid_aggro: bool = True,
    seen_aggro: dict[int, AggroArea] | None = None,
) -> bool:
    """Идём пешком. Длинный прямой MoveTo часто рвётся об геометрию магазина — шаги и обход."""
    me = client.world.me
    if protected_area_at((x, y, z)) is not None:
        return False
    # stop_at — реальный порог. 150 нельзя считать «достаточно»: canDoInteract требует строго < 150.
    if me.distance_to((x, y, z)) <= stop_at:
        return True
    if client.world.sitting:
        await client.stand()
        await asyncio.sleep(0.2)
    # дальний переход (живой прогон TestDD: Крума → врата Глудио/Диона, 15–22 тыс.) не укладывался
    # в 90 с при скорости ~120 и обрывался на полпути; время растёт с расстоянием
    estimated_walk_speed = 80.0
    position_poll_interval = 0.25
    timeout = max(timeout, me.distance_to((x, y, z)) / estimated_walk_speed)
    deadline = time.monotonic() + timeout

    def close_enough() -> bool:
        return client.world.me.distance_to((x, y, z)) <= stop_at

    async def step_to(tx: int, ty: int, tz: int, slice_t: float, *, geo_leg: bool = False) -> bool:
        def reached() -> bool:
            me = client.world.me
            if geo_leg:
                # Позиция от сервера редко попадает ровно в клетку 16×16, а z отличается на десятки
                # (живой прогон Глудио: z -3089 против -3112 у узла пути) — точная проверка не срабатывала.
                return (math.hypot(me.x - tx, me.y - ty) < CELL_SIZE * 0.75 and abs(me.z - tz) < 96) or (
                    geo_xy(me.x, me.y) == geo_xy(tx, ty) and abs(me.z - tz) < CELL_SIZE)
            return me.distance_to((tx, ty, tz)) <= max(40, min(80, stop_at))

        if aborting and aborting():
            return False
        last = time.monotonic()
        start = (client.world.me.x, client.world.me.y, client.world.me.z)
        if protected_entry(start, (tx, ty, tz)) is not None:
            return False
        fail0 = float(getattr(client.world, "last_action_fail", 0) or 0)
        await client.move_to(tx, ty, tz)
        end = min(deadline, time.monotonic() + slice_t)
        while time.monotonic() < end:
            if aborting and aborting():
                LOGGER.info("learn_walk_aborted")
                return False
            me = client.world.me
            if close_enough() or reached():
                await client.validate_position()
                return True
            if time.monotonic() - last >= 2.5:
                # короткие ноги пути (16–48 ед.) не дают сдвинуться на 60 — это не застревание
                leg = math.hypot(tx - start[0], ty - start[1])
                moved = me.distance_to(start) > min(60.0, max(8.0, leg * 0.5))
                failed = float(getattr(client.world, "last_action_fail", 0) or 0) > fail0
                if not moved:
                    return False
                # уже идём к точке — не переотправляем MoveTo, чтобы не сбивать путь
                last = time.monotonic()
                start = (me.x, me.y, me.z)
                if failed:
                    fail0 = float(getattr(client.world, "last_action_fail", 0) or 0)
            await asyncio.sleep(position_poll_interval)
        if geo_leg:
            return close_enough() or reached()
        return close_enough() or client.world.me.distance_to((tx, ty, tz)) <= stop_at + 40

    terrain = configured_geomap()
    if terrain is not None:
        blocked_edges: set[Edge] = set()
        known_aggro = {} if seen_aggro is None else seen_aggro
        saved_mithril = _saved_mithril_route(client, (x, y, z), stop_at)
        mithril_descent = saved_mithril is not None
        failures = replans = 0
        while failures < 2 and replans <= AGGRO_REPLANS:
            if aborting and aborting():
                return False
            planned_at = time.monotonic()
            me = client.world.me
            world = client.world
            calm = avoid_aggro and not world.in_combat(me.object_id)
            aggro_areas = ()
            visible_aggro: dict[int, AggroArea] = {}
            if calm:
                for oid, mob in world.npcs.items():
                    if mob.is_dead:
                        known_aggro.pop(oid, None)
                visible_aggro = world.visible_aggro_by_oid()
                known_aggro.update(visible_aggro)
                aggro_areas = tuple(known_aggro.values())
            origin, goal, level = (me.x, me.y, me.z), (x, y, z), me.level or 1
            long_route = me.distance_to(goal) > LONG_ROUTE_DISTANCE
            needs_climb = goal[2] - origin[2] >= STEP_CEILING
            blocked = frozenset(blocked_edges)
            stopped = Event()
            landing = _near_mithril_landing(origin, goal) if long_route else None
            mithril_descent = mithril_descent or landing is not None
            descent_aggro = ()
            if calm and landing is not None:
                descent_aggro = tuple(
                    area for oid, area in visible_aggro.items()
                    if _is_route_threat_level(world.npcs[oid].level, me.level)
                )

            def plan():
                spawn_aggro = ()
                if calm and long_route:
                    from l2bot.data.spawns import aggro_spawn_areas
                    spawn_aggro = aggro_spawn_areas(origin, goal, level)
                exposure = aggro_areas + spawn_aggro
                # На близкий уступ иногда ведёт только длинный обход с дальнего склона.
                planner = find_route if long_route or needs_climb else find_path
                options = dict(
                    blocked_edges=blocked, aggro_areas=exposure,
                    blocked_position=lambda point: protected_area_at(point) is not None,
                    cancelled=stopped.is_set,
                )
                if mithril_descent:
                    options["max_drop"] = MITHRIL_MAX_STEP_DROP
                if saved_mithril is not None:
                    waypoints = saved_mithril.waypoints
                    index = min(range(len(waypoints)), key=lambda i: math.dist(origin, waypoints[i]))
                    join = waypoints[index]
                    if math.dist(origin, join) <= LONG_ROUTE_DISTANCE:
                        connector = [] if origin == join else find_path(terrain, origin, join, 0, **options)
                        if connector is not None and (not connector or connector[-1] == join):
                            LOGGER.info("learn_geo_mithril_resumed", extra={"join": join, "remaining": len(waypoints) - index - 1})
                            return connector + list(waypoints[index + 1:]), True
                if landing is not None:
                    connector = [] if origin == landing else find_path(terrain, origin, landing, 0, **options)
                    if connector is not None and (not connector or connector[-1] == landing):
                        # The monster search radius is wider than the verified cave approach.
                        descent_radius = min(stop_at, MITHRIL_DESCENT_RADIUS)
                        descent_options = {**options, "aggro_areas": descent_aggro + spawn_aggro}
                        LOGGER.info("learn_geo_mithril_landing", extra={
                            "landing": landing, "hops": len(connector), "radius": descent_radius,
                            "aggro": len(descent_options["aggro_areas"]),
                        })
                        descent = find_route(terrain, landing, goal, descent_radius, **descent_options)
                        if descent is not None:
                            return connector + descent, True
                return planner(terrain, origin, goal, stop_at, **options), False

            loop = asyncio.get_running_loop()
            plan_started = loop.time()
            # Первичный путь в больших подземельях может быть долгим. После появления
            # агро не ждём новый путь на месте дольше лимита, чтобы вернуть управление переходу.
            plan_deadline = plan_started + AGGRO_REPLAN_TIMEOUT if replans else math.inf
            plan_log = {"from": ",".join(map(str, origin)), "to": ",".join(map(str, goal)), "replans": replans}
            longest_wait = 0.0
            planning = asyncio.create_task(asyncio.to_thread(plan))
            try:
                while True:
                    if aborting and aborting():
                        LOGGER.info("learn_geo_aborted")
                        return False
                    now = loop.time()
                    if now >= plan_deadline:
                        LOGGER.warning("learn_geo_replan_timeout", extra={
                            **plan_log, "elapsed_s": round(now - plan_started, 2),
                            "longest_wait_s": round(longest_wait, 2),
                        })
                        return False
                    if planning.done():
                        path, mithril_path = planning.result()
                        break
                    await asyncio.wait((planning,), timeout=min(0.25, plan_deadline - now))
                    longest_wait = max(longest_wait, loop.time() - now)
            finally:
                stopped.set()
                if not planning.done():
                    planning.cancel()
            duration = loop.time() - plan_started
            if duration >= 1.0:
                LOGGER.info("learn_geo_plan_done", extra={
                    **plan_log, "elapsed_s": round(duration, 2), "longest_wait_s": round(longest_wait, 2),
                })
            # Индекс спаунов и поиск по геодате могут загрузиться впервые уже в этом переходе.
            deadline += time.monotonic() - planned_at
            if path:
                if mithril_path:
                    saved_mithril = _MithrilRoute(goal, stop_at, tuple(path))
                    client._mithril_route = saved_mithril
                path_distance = sum(math.dist(a, b) for a, b in pairwise((origin, *path)))
                walking_time = path_distance / estimated_walk_speed + len(path) * position_poll_interval
                route_deadline = time.monotonic() + walking_time
                if route_deadline > deadline:
                    deadline = route_deadline
                    LOGGER.info("learn_geo_walk_budget", extra={
                        "distance": round(path_distance), "hops": len(path), "seconds": round(walking_time),
                    })
            else:
                LOGGER.info("learn_geo_no_path", extra={"from": f"{me.x},{me.y},{me.z}", "to": f"{x},{y},{z}"})
            failed_edge = None
            failed_leg = False
            new_threat = False
            for index, (hx, hy, hz) in enumerate(path or ()):
                if time.monotonic() >= deadline or (aborting and aborting()):
                    return False
                if calm and index and index % AGGRO_CHECK_EVERY == 0 and _new_threat_on_path(
                        world, path[index:index + AGGRO_LOOKAHEAD], known_aggro.keys()):
                    new_threat = True
                    break
                if await step_to(hx, hy, hz, 20.0, geo_leg=True):
                    if close_enough():
                        if mithril_path:
                            client._mithril_route = None
                        return True
                    continue
                if mithril_path and aborting and aborting():
                    return False
                me = client.world.me
                failed_leg = True
                failed_edge = edge_towards(me.x, me.y, hx, hy)
                break
            if mithril_path and (new_threat or failed_leg):
                saved_mithril = None
                client._mithril_route = None
            if new_threat:
                replans += 1
                LOGGER.info("learn_geo_replan_aggro", extra={"at": f"{client.world.me.x},{client.world.me.y}",
                                                              "n": replans})
                continue
            if not failed_leg or failed_edge in blocked_edges:
                break
            if failed_edge is not None:
                blocked_edges.add(failed_edge)
            elif (me.x, me.y, me.z) == origin:
                break
            else:
                LOGGER.info("learn_geo_replan_position", extra={"at": f"{me.x},{me.y},{me.z}"})
            failures += 1

    me = client.world.me
    via: list[tuple[int, int, int]] = []
    try:
        from l2bot.data.travel import overland_waypoints
        via.extend(overland_waypoints(me.x, me.y, me.z, x, y, z))
    except Exception:
        pass
    try:
        from l2bot.data.shops import walk_waypoints
        via.extend(walk_waypoints(me.x, me.y, me.z, x, y, z))
    except Exception:
        pass
    route: list[tuple[int, int, int]] = []
    for vx, vy, vz in via:
        route.extend(_line_hops(me.x if not route else route[-1][0], me.y if not route else route[-1][1], me.z if not route else route[-1][2], vx, vy, vz, step=550))
    aim_x, aim_y = _offset_xy(me.x, me.y, x, y, max(stop_at, 100))
    last = route[-1] if route else (me.x, me.y, me.z)
    route.extend(_line_hops(last[0], last[1], last[2], aim_x, aim_y, z, step=550))
    hops = route
    LOGGER.info("learn_walk_start", extra={"from": f"{me.x},{me.y},{me.z}", "to": f"{x},{y},{z}", "via": len(via), "hops": len(hops)})
    for hx, hy, hz in hops:
        if close_enough() or time.monotonic() >= deadline:
            break
        if await step_to(hx, hy, hz, 20.0):
            continue
        # перпендикулярный обход шага
        dx, dy = hx - client.world.me.x, hy - client.world.me.y
        sidestep = False
        for sign in (1, -1):
            sx = int(client.world.me.x - sign * dy * 0.5)
            sy = int(client.world.me.y + sign * dx * 0.5)
            if await step_to(sx, sy, hz, 12.0):
                if await step_to(hx, hy, hz, 16.0) or close_enough():
                    sidestep = True
                    break
        if not sidestep and not close_enough():
            break
    if close_enough():
        await client.validate_position()
        return True
    # маленькие шаги с обходом стен — торговцы часто стоят в домиках
    while not close_enough() and time.monotonic() < deadline:
        if aborting and aborting():
            return False
        me = client.world.me
        dist = me.distance_to((x, y, z))
        step = 90 if dist > 220 else 55
        dx, dy = x - me.x, y - me.y
        heading = math.atan2(dy, dx)
        candidates = []
        for ang in (0, 30, -30, 60, -60, 90, -90, 120, -120, 150, -150, 180):
            rad = heading + math.radians(ang)
            candidates.append((int(me.x + math.cos(rad) * step), int(me.y + math.sin(rad) * step), z))
        improved = False
        before = dist
        for tx, ty, tz in candidates:
            if close_enough() or time.monotonic() >= deadline:
                break
            if await step_to(tx, ty, tz, 5.0):
                nowd = client.world.me.distance_to((x, y, z))
                if nowd <= before - 15 or close_enough():
                    improved = True
                    break
        if close_enough():
            await client.validate_position()
            return True
        if not improved:
            break
    ok = close_enough() or client.world.me.distance_to((x, y, z)) <= max(stop_at, 150) + 20
    LOGGER.info("learn_walk_end", extra={"ok": ok, "at": f"{client.world.me.x},{client.world.me.y},{client.world.me.z}", "want": f"{x},{y},{z}", "dist": int(client.world.me.distance_to((x, y, z)))})
    return ok


async def _wait_learned(world, skill_id: int, level: int, timeout: float) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        known = world.skills.get(skill_id)
        if known is not None and known.level >= level:
            return True
        await asyncio.sleep(0.15)
    known = world.skills.get(skill_id)
    return known is not None and known.level >= level
