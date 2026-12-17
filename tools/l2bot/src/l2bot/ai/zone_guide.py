"""Советы по зонам и соло-охота только по списку целей зоны (без увода лидера)."""

from __future__ import annotations

import asyncio
import logging
import time

from l2bot.ai.combat import Combat
from l2bot.ai.learner import (
    SOE_ITEMS,
    _gatekeeper_towards,
    _near_mithril_landing,
    _saved_mithril_route,
    _take_gatekeeper,
    _use_soe,
    _walk_to,
)
from l2bot.ai.loot import LootPickup
from l2bot.config.loader import HuntConfig
from l2bot.data.protected_areas import protected_area_at
from l2bot.data.races import race_of
from l2bot.data.travel import elven_ruins_transition, in_elven_ruins, landmass, town_at, travel_plan
from l2bot.data.zones import HuntPoint, HuntZone, format_zone_advice, load_zones, recommend_zones
from l2bot.protocol.game import GameClient

LOGGER = logging.getLogger("l2bot.ai")
POINT_WAIT_SECONDS = 12.0
DETOUR_MOVED = 300
ROUTE_WALK_SPEED = 25.0
WALK_FIRST_DISTANCE = 20_000

async def _walk_far(
    client: GameClient, x: int, y: int, z: int, aborting, stop_at: int,
    timeout: float = 240.0, *, avoid_aggro: bool = True,
) -> bool:
    """Продолжаем длинный переход, пока сохраняется прогресс к цели."""
    goal = (x, y, z)
    me = client.world.me
    if me.distance_to(goal) <= stop_at:
        return True
    seen_aggro: dict[int, tuple[int, int, int, int]] = {}
    landing = None if _saved_mithril_route(client, goal, stop_at) else _near_mithril_landing((me.x, me.y, me.z), goal)
    if landing is not None:
        from l2bot.geo.conv import CELL_SIZE, configured_geomap

        if me.distance_to(landing) > CELL_SIZE and configured_geomap() is not None:
            # Move away from the exposed approach before waiting for the long search.
            reached = await _walk_to(
                client, *landing, CELL_SIZE, aborting, timeout=min(timeout, 90.0),
                avoid_aggro=avoid_aggro, seen_aggro=seen_aggro,
            )
            if reached:
                LOGGER.info("learn_geo_mithril_departure", extra={"landing": landing})
            elif aborting and aborting():
                return False
    deadline = time.monotonic() + timeout
    last = best = client.world.me.distance_to(goal)
    while time.monotonic() < deadline:
        if aborting and aborting():
            return False
        left = deadline - time.monotonic()
        before = (client.world.me.x, client.world.me.y, client.world.me.z)
        ok = await _walk_to(
            client, x, y, z, stop_at, aborting, timeout=min(90.0, max(20.0, left)),
            avoid_aggro=avoid_aggro, seen_aggro=seen_aggro,
        )
        now = client.world.me.distance_to((x, y, z))
        if ok or now <= stop_at:
            return True
        if now <= best - DETOUR_MOVED:
            best = now
            # Реальное приближение после длинного обхода сохраняет время на оставшийся путь.
            next_budget = min(timeout, max(20.0, (now - stop_at) / ROUTE_WALK_SPEED))
            deadline = max(deadline, time.monotonic() + next_budget)
        # путь по геодате может уводить в обход (живой круг 4: с гребня у Shyslassys спуск идёт на запад,
        # прямая дистанция растёт) — это не застревание, если бот реально прошёл заметный путь
        if client.world.me.distance_to(before) >= DETOUR_MOVED:
            last = min(last, now)
            continue
        if now > last - 150:
            # почти не продвинулись — большой шаг вдоль оси к цели (обход стены), не 20-30 единиц
            me = client.world.me
            dy = 700 if y >= me.y else -700
            dx = 200 if x >= me.x else -200
            # только в сторону цели, не назад в город
            await _walk_to(
                client, me.x + dx, me.y + dy, me.z, 80, aborting, timeout=20,
                avoid_aggro=avoid_aggro, seen_aggro=seen_aggro,
            )
            now = client.world.me.distance_to((x, y, z))
            if now > last - 50:
                break
        last = now
    return client.world.me.distance_to((x, y, z)) <= stop_at


async def _escape_pocket(client: GameClient, aborting) -> bool:
    """Стоим в «кармане» геодаты (уступ, откуда сервер не пускает шагнуть) — уходим свитком."""
    from l2bot.geo.conv import configured_geomap
    from l2bot.geo.pathfind import trapped

    terrain = configured_geomap()
    me = client.world.me
    if terrain is None or aborting() or not await asyncio.to_thread(trapped, terrain, (me.x, me.y, me.z)):
        return False
    soe_oid = next((oid for item_id in SOE_ITEMS if (oid := client.world.item_object_id(item_id))), None)
    LOGGER.info("geo_pocket", extra={"at": f"{me.x},{me.y},{me.z}", "soe": bool(soe_oid)})
    return bool(soe_oid) and await _use_soe(client, soe_oid, aborting)


async def travel_to_point(
    client: GameClient, x: int, y: int, z: int, aborting, stop_at: int = 400, *, avoid_aggro: bool = True,
) -> tuple[bool, str]:
    goal = (x, y, z)
    if area := protected_area_at(goal):
        return False, f"Точка находится в закрытой для маршрута области ({area.label})."
    me = client.world.me
    origin = (me.x, me.y, me.z)
    entering = in_elven_ruins(goal)
    prefer_walk = False
    if in_elven_ruins(origin) != entering:
        route = elven_ruins_transition(origin, goal)
        if route is None:
            return False, "В датапаке не найден переход в Эльфийские руины или обратно."
        gate = route.gatekeeper
        reached, note = await _travel_to_point(
            client, (gate.x, gate.y, gate.z), aborting, 220, avoid_aggro=avoid_aggro,
        )
        if not reached:
            return False, note
        used, note = await _take_gatekeeper(client, route, aborting)
        if not used:
            return False, note
        me = client.world.me
        if in_elven_ruins((me.x, me.y, me.z)) != entering:
            return False, "Привратник не перенёс в нужную область Эльфийских руин."
        prefer_walk = not entering and landmass(me.x, me.y) == landmass(x, y)
    return await _travel_to_point(
        client, goal, aborting, stop_at, avoid_aggro=avoid_aggro, prefer_walk=prefer_walk,
    )


async def _travel_to_point(
    client: GameClient, goal: tuple[int, int, int], aborting, stop_at: int, *, avoid_aggro: bool,
    prefer_walk: bool = False,
) -> tuple[bool, str]:
    x, y, z = goal
    if area := protected_area_at(goal):
        return False, f"Точка находится в закрытой для маршрута области ({area.label})."
    arrive = max(int(stop_at or 0), 220)

    def distance() -> float:
        return client.world.me.distance_to(goal)

    def escape_scroll_oid() -> int | None:
        world = client.world
        if town_at(world.me.x, world.me.y) is not None:
            return None
        return next((oid for item_id in SOE_ITEMS if (oid := world.item_object_id(item_id))), None)

    async def walk() -> bool:
        timeout = min(600.0, max(90.0, distance() / ROUTE_WALK_SPEED))
        return await _walk_far(client, *goal, aborting, arrive, timeout=timeout, avoid_aggro=avoid_aggro)

    # Цель в городе: телепорт в поле по пути (живой Q409: Gludin -> Abandoned Camp) оставляет
    # бота среди агрессивных мобов без геодаты до города.
    goal_in_town = town_at(x, y) is not None

    async def finish() -> tuple[bool, str]:
        # после телепорта цель может быть всё ещё далеко: следующий прыжок через врата, а не 30 тыс. пешком
        # (живой Q211: SoE → Деревня Тёмных Эльфов → Глудио, потом 8 мин пешком к Kash в Дион)
        for _ in range(2):
            if distance() <= 8000 or aborting():
                break
            hopped, _note = await _gatekeeper_towards(client, x, y, aborting, better_than_walk=True, town=goal_in_town)
            if not hopped:
                break
        return (True, "") if await walk() else (False, "После телепорта не дошёл до точки.")

    if distance() <= arrive:
        return True, ""
    if await _escape_pocket(client, aborting):
        if distance() <= arrive:
            return True, ""
    walked_near = distance() <= 8000
    if walked_near:
        me = client.world.me
        before = (me.x, me.y, me.z)
        if await walk():
            return True, ""
        # A detour can leave us farther from the same goal but on a better approach.
        if (
            not aborting() and distance() <= 8000
            and client.world.me.distance_to(before) >= DETOUR_MOVED
            and await walk()
        ):
            return True, ""

    # Доступный свиток заменяет длинный подход к вратам из поля или подземелья.
    can_recall_first = distance() > WALK_FIRST_DISTANCE and escape_scroll_oid() is not None
    approach_limit = WALK_FIRST_DISTANCE if can_recall_first else 40_000
    teleported, note = await _gatekeeper_towards(
        client, x, y, aborting, better_than_walk=True, approach_limit=approach_limit, town=goal_in_town,
    )
    if teleported:
        return await finish()
    if aborting():
        return False, note or "Переход отложен."
    walked_first = walked_near or prefer_walk or distance() <= WALK_FIRST_DISTANCE
    if walked_first and not walked_near and await walk():
        return True, ""

    soe_oid = escape_scroll_oid() if not aborting() else None
    if soe_oid and await _use_soe(client, soe_oid, aborting):
        if distance() <= arrive:
            return True, ""
        if distance() <= 8000:
            return await finish()
        teleported, note = await _gatekeeper_towards(client, x, y, aborting, better_than_walk=True, town=goal_in_town)
        if teleported or distance() <= 25000:
            return await finish()

    if not aborting() and not walked_first and distance() <= 25000 and await walk():
        return True, ""
    if not aborting() and not walked_first:
        # Далеко, SoE нет, а «выгоднее пешком» телепорта не нашлось (живой прогон Q211: TestDD у Cruma,
        # до цели 58 000 — бот трижды писал «нет подходящего телепорта»). Берём любой маршрут через врата.
        # Из Orc Barracks без свитка путь к Richlin начинается за обычным радиусом поиска.
        teleported, note2 = await _gatekeeper_towards(
            client, x, y, aborting, better_than_walk=False, approach_limit=80_000, town=goal_in_town,
        )
        if teleported:
            return await finish()
        note = note or note2
        # тот же остров/материк, денег на врата нет — идём пешком сколько угодно далеко
        # (живой круг 4: TestHeal с 209 аденой на TI, до зоны 43 тыс., бот стоял и писал «нет телепорта»)
        me = client.world.me
        if not aborting() and landmass(me.x, me.y) == landmass(x, y):
            LOGGER.info("zone_walk_far", extra={"dist": int(distance())})
            if await _walk_far(client, *goal, aborting, arrive, timeout=min(1200.0, distance() / 40.0 + 60),
                               avoid_aggro=avoid_aggro):
                return True, ""
    return False, note or "Не дошёл до точки."


class ZoneGuide:
    def __init__(
        self, client: GameClient, config, *, hunt: HuntConfig | None = None,
        combat: Combat | None = None, loot: LootPickup | None = None,
    ) -> None:
        self.client = client
        self.config = config
        self.zone: HuntZone | None = None
        self._fail_until = 0.0
        self._profile: tuple[str, int] | None = None
        self._point_index = 0
        self._empty_points = 0
        self._idle_since: float | None = None
        self._deferred_zones: dict[str, float] = {}
        self._death_deferred: dict[str, float] = {}
        self._death_noted = False
        self.hunt = hunt or HuntConfig(radius=2500)
        self.combat = combat or Combat(client, role=getattr(config, "role", ""), hunt=self.hunt)
        self.loot = loot or LootPickup(self.hunt)
        self.traveling = False

    def advice_text(self, limit: int = 3) -> str:
        me = self.client.world.me
        return format_zone_advice(me.class_id, me.level or 1, limit=limit, role=getattr(self.config, "role", ""))

    def _level_bounds(self) -> tuple[int, int]:
        level = self.client.world.me.level or 1
        configured_diff = getattr(self.config, "solo_level_diff", None)
        diff = 6 if configured_diff is None else max(0, int(configured_diff))
        # Живой круг 5: оракул 19 убил Boogle 16 за 3 каста, а Ratman Sub Chieftain 19 убил его за 16 с.
        # Маг/лекарь соло берёт только мобов хотя бы на 2 уровня ниже себя; боец — до +2.
        caster = getattr(getattr(self.combat, "profile", None), "distance", "melee") != "melee"
        top = level - self.CASTER_LEVEL_GAP if caster else level + 2
        return max(1, min(level - diff, top)), max(1, top)

    CASTER_LEVEL_GAP = 2

    RANK_PENALTY = 5000.0
    EXTRA_ZONE_PENALTY = 40000.0

    def pick_zone(self, *, exclude: str = "") -> HuntZone | None:
        """Зона по рекомендации, но только достижимая: пешком или вратами по карману (адена, остров/материк).

        Живой прогон круга 3: TestHeal (20 ур., 209 адены) на Talking Island выбирал зоны на материке
        (врата 18 000) и бесконечно писал zone_travel_failed. Теперь недоступные зоны пропускаются,
        а при их отсутствии берётся подходящая по мобам зона, куда можно дойти.
        """
        me = self.client.world.me
        profile = (race_of(me.class_id), me.level or 1)
        if self._profile != profile:
            self._deferred_zones.clear()
        self._profile = profile
        minimum, maximum = self._level_bounds()
        recommended = recommend_zones(*profile, limit=len(load_zones()), solo=True)
        known = {zone.id for zone in recommended}
        extra = sorted(
            (zone for zone in load_zones().values() if zone.id not in known and zone.recommended != "party"),
            key=lambda zone: (abs((zone.level_min + zone.level_max) / 2 - profile[1]), zone.id),
        )
        now = time.monotonic()
        adena = int(getattr(self.client.world, "adena", 0) or 0)
        scored: list[tuple[float, int, HuntZone]] = []
        for rank, zone in enumerate([*recommended, *extra]):
            if (zone.id == exclude or not zone.hunting_points or self._deferred_zones.get(zone.id, 0) > now
                    or self._death_deferred.get(zone.id, 0) > now
                    or not zone.target_ids(min_level=minimum, max_level=maximum) - zone.danger_ids):
                continue
            point = min(zone.hunting_points, key=self._point_distance)
            plan = travel_plan(me.x, me.y, point.x, point.y, adena)
            if not plan.reachable:
                LOGGER.debug("zone_unreachable", extra={"zone": zone.id, "adena": adena})
                continue
            penalty = rank * self.RANK_PENALTY if rank < len(recommended) else self.EXTRA_ZONE_PENALTY + rank
            scored.append((plan.cost + penalty, rank, zone))
        zone = min(scored, key=lambda item: (item[0], item[1]))[2] if scored else None
        if zone is not None:
            LOGGER.info("zone_picked", extra={"zone": zone.id, "adena": adena, "candidates": len(scored)})
        if zone is None and exclude:
            return self.zone
        self._start_route(zone)
        return zone

    def _start_route(self, zone: HuntZone | None) -> None:
        self.zone = zone
        self._empty_points = 0
        self._idle_since = None
        self._fail_until = 0
        if zone is not None and zone.hunting_points:
            self._point_index = min(
                range(len(zone.hunting_points)),
                key=lambda index: self._point_distance(zone.hunting_points[index]),
            )

    def _advance_point(self, zone: HuntZone, now: float) -> None:
        self._idle_since = None
        self._empty_points += 1
        self._point_index = (self._point_index + 1) % len(zone.hunting_points)
        if self._empty_points >= len(zone.hunting_points):
            self._empty_points = 0
            self._deferred_zones[zone.id] = now + 60
            self.pick_zone(exclude=zone.id)

    def _point_distance(self, point: HuntPoint) -> float:
        return self.client.world.me.distance_to((point.x, point.y, point.z))

    @property
    def current_point(self) -> HuntPoint | None:
        if self.zone is None or not self.zone.hunting_points:
            return None
        return self.zone.hunting_points[self._point_index]

    async def _log_progress(self, point: HuntPoint, every: float = 30.0) -> None:
        """Позиция каждые 30 с во время перехода (круг 4: 9 мин пути без единой строки в логе)."""
        started = time.monotonic()
        while True:
            await asyncio.sleep(every)
            me = self.client.world.me
            LOGGER.info("zone_travel_progress", extra={"point": point.id, "at": f"{me.x},{me.y},{me.z}",
                                                       "dist": int(self._point_distance(point)),
                                                       "t": int(time.monotonic() - started), "hp": me.hp})

    def _travel_blocked(self) -> bool:
        world = self.client.world
        # входящее приглашение в пати прерывает дальний переход (живой прогон: гном
        # 90 с шёл к зоне и не отвечал лидеру)
        return (not world.entered or world.in_party or world.me.is_dead or world.in_dangerous_zone()
                or self.combat.is_fighting() or bool(getattr(world, "pending_invite_from", "")))

    DEATH_ZONE_DEFER_SECONDS = 1800.0

    def note_death(self) -> None:
        """Погибли в соло-зоне или по пути к ней — не возвращаемся туда ближайшие 30 минут.

        Живой прогон раунда 3: оракул 19 ур. трижды подряд шёл через Vuku Orc Fighter к gludin_langk_fields
        и трижды погиб.
        """
        if getattr(self, "_death_noted", False) or self.zone is None:
            return
        self._death_noted = True
        zone = self.zone
        # отдельный словарь: _deferred_zones чистится при смене уровня, а смерть может снять уровень
        self._death_deferred[zone.id] = time.monotonic() + self.DEATH_ZONE_DEFER_SECONDS
        LOGGER.info("zone_deferred_after_death", extra={"zone": zone.id, "seconds": int(self.DEATH_ZONE_DEFER_SECONDS)})
        self.zone = None

    async def _defend(self) -> bool:
        """Самозащита вне точки охоты: переход прерван нападением — отвечаем (или отступаем в engage).

        Живой прогон раунда 3: оракул после телепорта к Windmill Hill был атакован Vuku Orc Fighter,
        переход оборвался (zone_travel_failed), а 30 с «паузы после неудачи» бот только лечился и погиб.
        """
        threats = self.combat.aggressors(radius=900)
        if not threats:
            return False
        me = self.client.world.me
        mob = min(threats, key=me.distance_to)
        LOGGER.debug("zone_defend", extra={"mob": mob.object_id, "npc": mob.npc_id % 1_000_000, "n": len(threats)})
        await self.combat.engage(
            mob, self.hunt.skills or None, threats=threats,
            attack_interval=self.hunt.attack_interval_ms / 1000, single_target=True,
        )
        return True

    async def solo_tick(self) -> None:
        """Follow the selected solo route and only hunt within the current point."""
        world = self.client.world
        if world.entered and not world.in_party and world.me.is_dead:
            self.note_death()
            return
        self._death_noted = False
        if not world.entered or world.in_party or world.me.is_dead:
            return
        if self.traveling or self.combat.casting:
            return
        if await self.combat.escape_tick():
            return
        if await self._defend():
            return
        profile = (race_of(world.me.class_id), world.me.level or 1)
        zone = self.zone
        if zone is not None and self._profile is None:
            self._profile = profile
            self._start_route(zone)
        elif zone is None or self._profile != profile:
            zone = self.pick_zone()
        if zone is None or not zone.hunting_points:
            await self.combat.regenerate(self.hunt)
            return
        point = zone.hunting_points[self._point_index]
        coords = (point.x, point.y, point.z)
        radius = point.radius
        if self._point_distance(point) > radius:
            self._idle_since = None
            if (await self.combat.regenerate(self.hunt, before_travel=True) or time.monotonic() < self._fail_until
                    or self._travel_blocked()):
                return
            self.traveling = True
            me = self.client.world.me
            LOGGER.info("zone_travel_start", extra={"zone": zone.id, "point": point.id, "at": f"{me.x},{me.y},{me.z}",
                                                    "dist": int(self._point_distance(point))})
            progress = asyncio.create_task(self._log_progress(point))
            try:
                ok, note = await travel_to_point(
                    self.client, *coords, self._travel_blocked, stop_at=min(radius, 600),
                )
                if not ok:
                    me = self.client.world.me
                    LOGGER.info("zone_travel_failed", extra={
                        "note": note, "zone": zone.id, "blocked": self._travel_blocked(),
                        "fighting": self.combat.is_fighting(), "at": f"{me.x},{me.y},{me.z}",
                        "dist": int(me.distance_to(coords)), "adena": int(self.client.world.adena or 0)})
                    now = time.monotonic()
                    if not self._travel_blocked():
                        self._advance_point(zone, now)
                    self._fail_until = now + 30
                    return
                LOGGER.info("zone_arrived", extra={"zone": zone.id, "point": point.id})
            finally:
                progress.cancel()
                self.traveling = False
            if not world.entered or world.in_party or world.me.is_dead or self._point_distance(point) > radius:
                return

        if (await self.combat.sweep_corpse() or await self.loot.tick(self.combat, area=(coords, radius))
                or await self.combat.regenerate(self.hunt, before_pull=True)):
            return

        minimum, maximum = self._level_bounds()
        targets = zone.target_ids(min_level=minimum, max_level=maximum) - zone.danger_ids - self.combat.dangerous_templates()
        if not targets:
            return
        mob = self.combat.find(
            self.hunt.radius, min_level=minimum, max_level=maximum,
            npc_ids=targets, area=(coords, radius),
        )
        if mob is not None:
            self._empty_points = 0
            self._idle_since = None
            await self.combat.engage(
                mob, self.hunt.skills or None, threats=[mob, *self.combat.aggressors()],
                attack_interval=self.hunt.attack_interval_ms / 1000, spoil=True, use_pet=True,
            )
            return

        now = time.monotonic()
        if self._idle_since is None:
            self._idle_since = now
            if self._point_distance(point) > 500 and not self._travel_blocked():
                await _walk_to(self.client, *coords, 400, self._travel_blocked, timeout=20)
            return
        if now - self._idle_since < POINT_WAIT_SECONDS or self._travel_blocked():
            return
        self._advance_point(zone, now)
