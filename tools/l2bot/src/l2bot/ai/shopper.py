"""Закупки расходников и простого снаряжения. Ездит теми же правилами, что учёба."""

from __future__ import annotations

import asyncio
import logging
import re
import time
from collections.abc import Iterable
from dataclasses import dataclass, field, replace

from l2bot.ai.learner import (
    Safety,
    _wait_visible,
    _walk_to,
    learn_mode,
)
from l2bot.ai.approach import APPROACH_WANT, can_interact, ensure_interact_range, open_npc_html
from l2bot.ai.planner import LearnPlan, STATUS_NEED_BOOK, plan_from_world
from l2bot.ai.warehouse import (
    WarehousePlan, build_warehouse_plan, nearby_warehouses, open_personal_list, transfer_items, warehouse_summary,
)
from l2bot.data.shops import (
    ADENA_ID,
    BLESSED_SOE,
    MP_POTION,
    SOE_ID,
    ShopMerchant,
    ShopProduct,
    SPS_D,
    SS_D,
    arrows_for_level,
    gear_role,
    GEAR_TABLE,
    hp_potion_for_level,
    is_sale_merchant,
    item_data,
    item_name,
    nearest_product,
    nearest_sale_merchant,
    protected_item_ids,
    shots_for,
    uses_bow,
    uses_spirit,
)
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor, WorldState

LOGGER = logging.getLogger("l2bot.ai")

SHOP_YES_CMD = {
    "закупись", "закупи", "закупись", "buy", "магазин", "докупись", "докупи",
}


def shop_mode(value: str | None) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto", "auto_full", "autofull", "full"}:
        return "auto"
    return "ask"


def is_shop_command(text: str) -> bool:
    return (text or "").strip().lower() in SHOP_YES_CMD


@dataclass
class ShopNeed:
    item_id: int
    name: str
    have: int
    want: int
    min_count: int
    price: int
    kind: str  # consumable | gear


@dataclass(frozen=True)
class ShopSale:
    object_id: int
    item_id: int
    name: str
    count: int


@dataclass
class ShopPlan:
    needs: list[ShopNeed] = field(default_factory=list)
    reserved: int = 0
    adena: int = 0
    skipped_adena: list[ShopNeed] = field(default_factory=list)
    skipped_capacity: list[ShopNeed] = field(default_factory=list)
    unavailable: list[str] = field(default_factory=list)
    sales: list[ShopSale] = field(default_factory=list)
    purchases: list[ShopNeed] | None = None
    capacity_reason: str = ""
    warehouse: WarehousePlan = field(default_factory=WarehousePlan)
    missing_books: tuple[str, ...] = ()
    book_reserve: int = 0

    @property
    def urgent(self) -> list[ShopNeed]:
        return [n for n in self.needs if n.have < n.min_count]


def shop_destination(world: WorldState, plan: ShopPlan) -> ShopMerchant | None:
    if plan.warehouse and (keepers := nearby_warehouses(world)):
        return keepers[0]
    me = world.me
    for need in plan.needs:
        product = nearest_product(need.item_id, me.x, me.y)
        if product is not None and (not plan.sales or is_sale_merchant(product.npc_id)):
            return product.merchant
    if plan.sales:
        return nearest_sale_merchant(me.x, me.y)
    return None


def _cfg_int(config, key: str, default: int) -> int:
    try:
        val = getattr(config, key, default)
        if val is None:
            return default
        return int(val)
    except (TypeError, ValueError):
        return default


def plan_sales(world: WorldState, config) -> list[ShopSale]:
    ids = set(getattr(config, "shop_sell_ids", ()))
    categories = {value.strip().upper() for value in getattr(config, "shop_sell_categories", ())}
    if not ids and not categories:
        return []
    protected = (
        protected_item_ids() | set(getattr(config, "shop_keep_ids", ()))
        | set(getattr(config, "warehouse_deposit_ids", ()))
    )
    equipped = world.equipped_oids
    sales: list[ShopSale] = []
    for item in sorted(world.inventory.values(), key=lambda item: item.object_id):
        if item.item_id in protected or item.count <= 0 or item.object_id in (equipped or ()):
            continue
        if item.object_id in world.pending_sale_counts:
            continue
        info = item_data(item.item_id)
        if not info or not info.sellable or info.consumable:
            continue
        if info.category in {"WEAPON", "ARMOR"} and (equipped is None or item.item_id not in ids):
            continue
        if item.item_id in ids or info.category in categories:
            sales.append(ShopSale(item.object_id, item.item_id, item_name(item.item_id), item.count))
    return sales


def _fit_purchases(
    world: WorldState, ordered: Iterable[ShopNeed], budget: int
) -> tuple[list[ShopNeed], list[ShopNeed], list[ShopNeed]]:
    free_weight = None
    if world.inventory_weight_limit is not None and world.inventory_weight is not None:
        free_weight = max(0, world.inventory_weight_limit - world.inventory_weight)
    free_slots = None
    if world.inventory_slot_limit is not None:
        free_slots = max(0, world.inventory_slot_limit - world.inventory_slots_used())
    existing = {item.item_id for item in world.inventory.values() if item.count > 0}
    buy, money_skips, space_skips = [], [], []
    for need in ordered:
        info = item_data(need.item_id)
        affordable = min(need.want, budget // need.price) if need.price > 0 else need.want
        if affordable < need.want:
            money_skips.append(replace(need, want=need.want - affordable, have=need.have + affordable))
        if not affordable:
            continue
        count = affordable
        if world.inventory_weight_limit is not None and (free_weight is None or not info or info.weight is None):
            count = 0
        elif free_weight is not None and info.weight:
            count = min(count, free_weight // info.weight)
        if free_slots is not None:
            if info and info.stackable:
                if need.item_id not in existing and free_slots == 0:
                    count = 0
            else:
                count = min(count, free_slots)
        if count < affordable:
            space_skips.append(replace(need, want=affordable - count, have=need.have + count))
        if not count:
            continue
        buy.append(replace(need, want=count))
        budget -= need.price * count
        if free_weight is not None:
            free_weight -= count * info.weight
        if free_slots is not None:
            if info and info.stackable:
                free_slots -= int(need.item_id not in existing)
            else:
                free_slots -= count
        existing.add(need.item_id)
    return buy, money_skips, space_skips


def build_shop_plan(
    world: WorldState, config, *, class_id: int | None = None, role: str = "", learn_plan: LearnPlan | None = None,
) -> ShopPlan:
    cid = int(class_id if class_id is not None else (world.me.class_id or 0))
    role = role or str(getattr(config, "role", "") or "")
    level = int(world.me.level or 1)
    x, y = int(world.me.x or 0), int(world.me.y or 0)
    adena = int(world.adena or 0)
    reserve = max(0, _cfg_int(config, "shop_adena_reserve", 10000))
    capacity = []
    for label, used, limit, threshold in (
        ("по весу", world.inventory_weight, world.inventory_weight_limit, _cfg_int(config, "shop_return_weight_percent", 0)),
        ("по ячейкам", world.inventory_slots_used(), world.inventory_slot_limit, _cfg_int(config, "shop_return_slots_percent", 0)),
    ):
        if threshold > 0 and used is not None and limit and 100 * used >= threshold * limit:
            capacity.append(f"{label} на {100 * used // limit}%")
    capacity_reason = "Инвентарь заполнен " + " и ".join(capacity) + "." if capacity else ""
    needs: list[ShopNeed] = []
    unavailable: list[str] = []

    def add(item_id: int, name: str, minimum: int, target: int, kind: str = "consumable") -> None:
        have = world.item_count(item_id)
        if target <= have or have >= minimum:
            return
        prod = nearest_product(item_id, x, y)
        if prod is None:
            unavailable.append(name)
            return
        needs.append(ShopNeed(item_id, name, have, target - have, minimum, prod.price, kind))

    hp_id, hp_name = hp_potion_for_level(level)
    add(hp_id, hp_name, _cfg_int(config, "shop_min_hp_potion", 5), _cfg_int(config, "shop_target_hp_potion", 20))
    spirit = uses_spirit(cid, role)
    if spirit:
        add(MP_POTION, "Мана-зелье (Mana Potion)", _cfg_int(config, "shop_min_mp_potion", 5),
            _cfg_int(config, "shop_target_mp_potion", 20))

    ss_id, ss_name = shots_for(cid, role)
    min_shots = _cfg_int(config, "shop_min_shots", 200)
    target_shots = _cfg_int(config, "shop_target_shots", 1000)
    equipped = world.equipped_oids or ()
    has_d_weapon = any(
        (info := item_data(item.item_id)) is not None and info.category == "WEAPON" and info.grade == "D"
        for oid, item in world.inventory.items() if oid in equipped
    )
    if has_d_weapon:
        ss_id = SPS_D if spirit else SS_D
        ss_name = "D-соски (" + item_name(ss_id) + ")"
    add(ss_id, ss_name, min_shots, target_shots)
    if uses_bow(cid, role):
        ar_id, ar_name = arrows_for_level(level)
        add(ar_id, ar_name, _cfg_int(config, "shop_min_arrows", 200), _cfg_int(config, "shop_target_arrows", 1000))
    add(BLESSED_SOE, "Благословенный свиток возврата (Blessed SoE)", _cfg_int(config, "shop_min_blessed_soe", 0),
        _cfg_int(config, "shop_target_blessed_soe", 0))
    add(SOE_ID, "Scroll of Escape", _cfg_int(config, "shop_min_soe", 1), _cfg_int(config, "shop_target_soe", 3))

    # снаряжение
    if bool(getattr(config, "shop_buy_gear", True)):
        table = GEAR_TABLE.get(gear_role(cid, role), ())
        owned = {it.item_id for it in world.inventory.values()}
        best = None
        for tier in table:
            if level >= tier.min_level:
                best = tier
        if best is not None:
            better_owned = any(t.item_id in owned for t in table if t.min_level >= best.min_level)
            if not better_owned:
                add(best.item_id, best.name, 1, 1, "gear")

    ordered = sorted(needs, key=lambda need: (need.kind != "consumable", need.price))
    book_counts: dict[int, int] = {}
    book_names: dict[int, str] = {}
    if learn_plan is not None:
        for skill in learn_plan.by_status(STATUS_NEED_BOOK):
            missing = max(1, skill.book_count) - world.item_count(skill.book_id)
            if missing > 0:
                book_counts[skill.book_id] = max(missing, book_counts.get(skill.book_id, 0))
                book_names[skill.book_id] = skill.book_name or item_name(skill.book_id)
    book_cost = sum(
        product.price * count for item_id, count in book_counts.items()
        if (product := nearest_product(item_id, x, y)) is not None
    )
    available = max(0, adena - reserve)
    book_reserve = min(book_cost, available)
    if book_cost and sum(need.want * need.price for need in ordered) > available - book_reserve:
        ordered = [replace(need, want=min(need.want, need.min_count - need.have))
                   for need in ordered if need.kind == "consumable"]
        minimum_cost = sum(need.want * need.price for need in ordered)
        book_reserve = min(book_cost, max(0, available - minimum_cost))
    reserve += book_reserve
    buy, money_skips, space_skips = _fit_purchases(world, ordered, max(0, adena - reserve))
    return ShopPlan(
        needs=buy, reserved=reserve, adena=adena, skipped_adena=money_skips,
        skipped_capacity=space_skips, unavailable=unavailable, sales=plan_sales(world, config),
        purchases=ordered, capacity_reason=capacity_reason, warehouse=build_warehouse_plan(world, config),
        missing_books=tuple(book_names.values()), book_reserve=book_reserve,
    )


def format_shop_ask(plan: ShopPlan) -> str:
    reasons = [plan.capacity_reason] if plan.capacity_reason else []
    if plan.needs:
        names = ", ".join(n.name for n in plan.needs[:6])
        reasons.append(f"Нужно докупить {names}.")
    if plan.sales:
        names = ", ".join(f"{sale.name} x{sale.count}" for sale in plan.sales)
        reasons.append(f"К продаже отобраны {names} (всего {sum(sale.count for sale in plan.sales)} шт.).")
    if plan.warehouse:
        reasons.append(warehouse_summary(plan.warehouse))
    reasons.append("Сходить в магазин?")
    if plan.skipped_adena:
        reasons.append(f"Адены хватит не на всё (запас {plan.reserved}).")
    return " ".join(reasons)


def format_shop_limits(plan: ShopPlan) -> str:
    parts: list[str] = []
    if plan.missing_books and plan.purchases:
        listed = ", ".join(plan.missing_books[:4])
        if len(plan.missing_books) > 4:
            listed += f" и ещё {len(plan.missing_books) - 4}"
        parts.append(f"Нужны книги {listed}.")
        if plan.book_reserve:
            parts.append(f"На книги отложено {plan.book_reserve} аден.")
    if plan.capacity_reason and not (plan.sales or plan.warehouse.deposits):
        parts.append(plan.capacity_reason + " Нужна разгрузка инвентаря.")
    if plan.skipped_adena:
        parts.append("Не хватило адены на " + ", ".join(n.name for n in plan.skipped_adena) + ".")
    if plan.skipped_capacity:
        parts.append("Не помещается в инвентарь " + ", ".join(
            dict.fromkeys(n.name for n in plan.skipped_capacity)
        ) + ".")
    if plan.unavailable:
        parts.append("Нет в доступных витринах " + ", ".join(plan.unavailable) + ".")
    return " ".join(parts)


def format_shop_report(
    bought: list[str], skipped: list[str], equipped: list[str], *, failed: Iterable[str] = ()
) -> str:
    parts: list[str] = []
    if bought:
        parts.append("Купил: " + ", ".join(bought) + ".")
    if equipped:
        parts.append("Надел: " + ", ".join(equipped) + ".")
    if skipped:
        parts.append("Не хватило адены на: " + ", ".join(skipped) + ".")
    if failed:
        parts.append("Не получилось купить " + ", ".join(dict.fromkeys(failed)) + ".")
    if not parts:
        return "В магазине ничего не покупал."
    return " ".join(parts)


class ShopController:
    def __init__(self, client: GameClient, config) -> None:
        self.client = client
        self.config = config
        self.plan: ShopPlan | None = None
        self.approved = False
        self.force = False
        self._approved_sales: tuple[ShopSale, ...] = ()
        self._offered_sales: tuple[ShopSale, ...] = ()
        self._approved_warehouse = WarehousePlan()
        self._offered_warehouse = WarehousePlan()
        self._warehouse_retry_at = 0.0
        self._last_sig = ""
        self._last_ask_at = 0.0
        self._last_notice = ""
        self._first_sellable_at: float | None = None
        self.messages: list[str] = []

    def mode(self) -> str:
        return shop_mode(getattr(self.config, "shop_mode", "ask"))

    def remind_sec(self) -> float:
        minutes = getattr(self.config, "shop_remind_minutes", None)
        if minutes is None:
            minutes = getattr(self.config, "learn_remind_minutes", 5)
        if minutes is None:
            minutes = 5
        if float(minutes) <= 0:
            return 5.0
        return max(30.0, float(minutes) * 60.0)

    def recompute(self) -> ShopPlan:
        world = self.client.world
        learn_plan = None
        if learn_mode(getattr(self.config, "learn_skills", None)) != "off":
            learn_plan = plan_from_world(world, level=(world.me.level or 1) + 1)
        plan = build_shop_plan(
            world,
            self.config,
            class_id=world.me.class_id,
            role=str(getattr(self.config, "role", "") or ""),
            learn_plan=learn_plan,
        )
        if not plan.sales:
            self._first_sellable_at = None
        elif self._first_sellable_at is None:
            self._first_sellable_at = time.monotonic()
        if plan.warehouse and not self._warehouse_available():
            plan = replace(plan, warehouse=WarehousePlan())
        self.plan = plan if plan.capacity_reason or self._sale_window_open() else replace(plan, sales=[])
        return self.plan

    def _warehouse_available(self) -> bool:
        return self.force or time.monotonic() >= self._warehouse_retry_at

    def defer_warehouse(self) -> None:
        self._warehouse_retry_at = time.monotonic() + self.remind_sec()
        self.plan = None

    def _sale_window_open(self) -> bool:
        wait = float(getattr(self.config, "shop_sell_after_minutes", 0) or 0) * 60.0
        return self.force or wait <= 0 or (
            self._first_sellable_at is not None and time.monotonic() - self._first_sellable_at >= wait
        )

    def _changed(self) -> bool:
        w = self.client.world
        sig = repr((
            w.me.level, w.adena, w.inv_revision, w.me.class_id, w.inventory_weight,
            w.inventory_weight_limit, w.inventory_slot_limit, w.equipped_oids,
            tuple(sorted(w.pending_sale_counts.items())), self._sale_window_open(), self._warehouse_available(),
            tuple(sorted((skill_id, skill.level) for skill_id, skill in w.skills.items())),
        ))
        if sig != self._last_sig:
            self._last_sig = sig
            return True
        return False

    def has_needs(self) -> bool:
        if self.mode() == "off" and not self.force:
            return False
        if self._changed() or self.plan is None:
            self.recompute()
        if self.plan is None:
            return False
        can_sell = self.mode() in {"ask", "auto"} and bool(self.plan.sales)
        return bool(self.plan.needs or can_sell or self.plan.warehouse)

    def notice(self) -> str:
        message = format_shop_limits(self.plan) if self.plan else ""
        if message == self._last_notice:
            return ""
        self._last_notice = message
        return message

    def wants_go(self) -> bool:
        if self.mode() == "off" and not self.force:
            return False
        allowed = self.force or self.approved or self.mode() == "auto"
        return allowed and self._has_approved_work()

    def wants_ask(self) -> bool:
        if self.mode() != "ask" or self.force or self.approved:
            return False
        return self.has_needs()

    def note_ask(self) -> None:
        self._offered_sales = tuple(self.plan.sales) if self.plan else ()
        self._offered_warehouse = self.plan.warehouse if self.plan else WarehousePlan()

    def accept_yes(self) -> None:
        if self.mode() == "ask" and self.has_needs():
            self.approved = True
            self._approved_sales = self._offered_sales
            self._approved_warehouse = self._offered_warehouse

    def request_now(self) -> None:
        self.force = True
        self.approved = True

    def finish(self) -> None:
        self.approved = False
        self.force = False
        self._approved_sales = ()
        self._offered_sales = ()
        self._approved_warehouse = WarehousePlan()
        self._offered_warehouse = WarehousePlan()

    def mission_plan(self) -> ShopPlan:
        plan = self.recompute()
        if self.mode() == "auto":
            return plan
        approved = {(sale.object_id, sale.item_id): sale.count for sale in self._approved_sales}
        sales = [
            replace(sale, count=min(sale.count, approved[key]))
            for sale in plan.sales
            if (key := (sale.object_id, sale.item_id)) in approved
        ]
        return replace(plan, sales=sales, warehouse=plan.warehouse.approved_part(self._approved_warehouse))

    def _has_approved_work(self) -> bool:
        if not self.has_needs():
            return False
        if self.mode() == "auto" or self.plan.needs:
            return True
        approved = {(sale.object_id, sale.item_id) for sale in self._approved_sales}
        return bool(self.plan.warehouse.approved_part(self._approved_warehouse)) or any(
            (sale.object_id, sale.item_id) in approved for sale in self.plan.sales
        )


async def buy_needed(client: GameClient, plan: ShopPlan, aborting) -> str:
    world = client.world
    safety = Safety(min_hp=0, min_mp=0)

    def blocked() -> bool:
        return bool((aborting and aborting()) or safety.reason(client))

    if blocked():
        return "Поездку в магазин отложил до безопасного окна."
    storage_report = ""
    used_warehouse = bool(plan.warehouse)
    if used_warehouse:
        ok, storage_report = await _use_warehouse(client, plan.warehouse, blocked)
        if not ok:
            return storage_report
        plan = replace(plan, warehouse=WarehousePlan(), capacity_reason="")
    sold_report = ""
    if plan.sales:
        destination = shop_destination(world, plan)
        if destination is None:
            sold_report = "Не получилось найти торговца для продажи."
        else:
            sold_report = await _sell_at_merchant(client, destination, plan.sales, blocked)
        if blocked():
            return " ".join(part for part in (storage_report, sold_report, "Закупку отложил до безопасного окна.") if part)
    if used_warehouse or plan.sales:
        # Полная корзина пересчитывается по подтверждённым остаткам и адене.
        if plan.purchases is not None:
            current_needs = [
                replace(need, have=have, want=need.have + need.want - have)
                for need in plan.purchases
                if (have := world.item_count(need.item_id)) < need.min_count
                and have < need.have + need.want
            ]
            needs, skipped_adena, skipped_capacity = _fit_purchases(
                world, current_needs, max(0, world.adena - plan.reserved),
            )
            plan = replace(plan, needs=needs, skipped_adena=skipped_adena, skipped_capacity=skipped_capacity)

    bought: list[str] = []
    equipped: list[str] = []
    failed: list[str] = []
    money_skips = plan.skipped_adena.copy()
    space_skips = plan.skipped_capacity.copy()
    merchants: dict[tuple[int, int], ShopProduct] = {}
    groups: dict[tuple[int, int], list[ShopNeed]] = {}
    for need in plan.needs:
        prod = nearest_product(need.item_id, world.me.x, world.me.y)
        if prod is None:
            failed.append(need.name)
            continue
        key = prod.npc_id, prod.list_id
        merchants.setdefault(key, prod)
        groups.setdefault(key, []).append(need)
    for key, items in groups.items():
        if blocked():
            break
        got, problems, low_adena, no_space = await _buy_at_merchant(
            client, merchants[key], items, plan.reserved, blocked,
        )
        failed.extend(problems)
        money_skips.extend(low_adena)
        space_skips.extend(no_space)
        for need in got:
            bought.append(f"{need.name} x{need.want}")
            if need.kind == "gear" and not blocked() and await _equip_item(client, need.item_id):
                equipped.append(need.name)
    summary = format_shop_report(bought, [], equipped, failed=failed) if bought or failed else ""
    limits = format_shop_limits(replace(plan, skipped_adena=money_skips, skipped_capacity=space_skips))
    if blocked() and plan.needs:
        summary = " ".join(part for part in (summary, "Закупку отложил до безопасного окна.") if part)
    return " ".join(part for part in (storage_report, sold_report, summary, limits) if part) or "В магазине ничего не покупал."


async def _approach_merchant(client: GameClient, merchant: ShopMerchant, aborting) -> Actor | None:
    if aborting() or not await _walk_to(
        client, merchant.x, merchant.y, merchant.z, 200, aborting, timeout=150,
    ):
        return None
    if aborting():
        return None
    npc = await _wait_visible(client, merchant.npc_id, merchant.x, merchant.y, timeout=10.0)
    if npc is None or npc.is_attackable or npc.is_dead:
        return None
    ok, distance = await ensure_interact_range(client, npc, aborting=aborting)
    if not ok or not can_interact(distance):
        # Торговец может быть близко по прямой, но стоять за стеной магазина.
        if aborting() or not await _walk_to(client, npc.x, npc.y, npc.z, APPROACH_WANT, aborting, timeout=45):
            return None
        distance = client.world.me.distance_to(npc)
    return npc if can_interact(distance) and not aborting() else None


async def _use_warehouse(client: GameClient, plan: WarehousePlan, aborting) -> tuple[bool, str]:
    if aborting() or not await client.refresh_inventory():
        return False, "Для склада нужен свежий инвентарь."
    world = client.world
    keepers = nearby_warehouses(world)[:3]
    reports = []
    for deposit, work in ((True, plan.deposits), (False, plan.withdrawals)):
        if not work:
            continue
        for keeper in keepers:
            if aborting():
                break
            npc = await _approach_merchant(client, keeper, aborting)
            if npc is None:
                continue
            listing = await open_personal_list(client, npc, deposit, aborting)
            current = world.npcs.get(npc.object_id)
            if (listing is None or current is None or current.is_dead or current.npc_id != npc.npc_id
                    or world.target_id != npc.object_id or not can_interact(world.me.distance_to(current))):
                continue
            ok, report = await transfer_items(client, listing, plan, aborting)
            reports.append(report)
            if not ok:
                await client.refresh_inventory()
                return False, " ".join(reports)
            keepers.remove(keeper)
            keepers.insert(0, keeper)
            break
        else:
            reports.append("Склад не прислал нужный список предметов.")
        if aborting():
            return False, " ".join((*reports, "Поездку на склад отложил до безопасного окна."))
    return True, " ".join(reports)


async def _sell_at_merchant(
    client: GameClient, merchant: ShopMerchant, sales: list[ShopSale], aborting
) -> str:
    world = client.world
    npc = await _approach_merchant(client, merchant, aborting)
    if npc is None:
        if aborting():
            return "Продажу отложил до безопасного окна."
        return "Не дошёл до торговца для продажи."

    def ready() -> bool:
        return (
            not aborting() and world.target_id == npc.object_id
            and (current := world.npcs.get(npc.object_id)) is not None
            and current.npc_id == npc.npc_id and not current.is_dead
            and can_interact(world.me.distance_to(current))
        )

    html = await open_npc_html(client, npc.object_id)
    if aborting() or not await client.wait_target(npc.object_id) or not ready():
        return "Продажу отложил до безопасного окна." if aborting() else "Не получилось выбрать торговца."
    command = re.search(rf"""bypass(?:\s+-h)?\s+(npc_{npc.object_id}_Sell)\s*['"]""", html or "", re.I)
    if not command or world.last_html_npc != npc.object_id:
        return "В диалоге торговца нет ссылки на продажу."
    client.clear_sell_list()
    await client.bypass(command[1])
    sell_list = await client.wait_sell_list()
    if sell_list is None:
        return "Торговец не прислал список для продажи."
    if not ready():
        return "Продажу отложил до безопасного окна."

    offered = {offer.object_id: offer for offer in sell_list.items}
    rows: list[tuple[ShopSale, int, int, int]] = []
    skipped: list[str] = []
    # Adena and sale amounts are signed 32-bit integers in this aCis build.
    available_adena = max(0, (1 << 31) - 1 - max(world.adena, sell_list.money))
    for sale in sales:
        oid = sale.object_id
        item, offer = world.inventory.get(oid), offered.get(oid)
        if (
            item is None or offer is None or item.item_id != sale.item_id or offer.item_id != sale.item_id
            or oid in (world.equipped_oids or ()) or oid in world.pending_sale_counts or offer.price <= 0
        ):
            skipped.append(sale.name)
            continue
        quantity = min(sale.count, item.count, offer.count, available_adena // offer.price)
        if quantity <= 0:
            skipped.append(sale.name)
            continue
        rows.append((sale, quantity, item.count, offer.price))
        available_adena -= quantity * offer.price
        if quantity < sale.count:
            skipped.append(f"{sale.name} x{sale.count - quantity}")
    if not rows:
        return "Торговец не принимает выбранные предметы."

    money_before = world.adena
    if world.inventory_slot_limit is not None and not world.item_count(ADENA_ID):
        full = sum(item.count > 0 for item in world.inventory.values()) >= world.inventory_slot_limit
        opens_slot = any(quantity == before for _, quantity, before, _ in rows)
        if full and not opens_slot:
            return "Для выручки нужен свободный слот инвентаря."
    expected = sum(quantity * price for _, quantity, _, price in rows)
    # Если ответ задержался, этот же остаток повторно не отправляем.
    world.pending_sale_counts.update({sale.object_id: before for sale, _, before, _ in rows})
    await client.sell_items(
        sell_list.list_id, [(sale.object_id, sale.item_id, quantity) for sale, quantity, _, _ in rows],
    )

    def observed() -> tuple[list[str], int]:
        names, proceeds = [], 0
        for sale, quantity, before, price in rows:
            item = world.inventory.get(sale.object_id)
            remaining = item.count if item and item.item_id == sale.item_id else 0
            sold = min(quantity, before - remaining)
            if sold > 0:
                names.append(f"{sale.name} x{sold}")
                proceeds += sold * price
        return names, proceeds

    deadline = time.monotonic() + 6.0
    while not aborting() and time.monotonic() < deadline:
        if observed()[1] == expected and world.adena - money_before >= expected:
            break
        await asyncio.sleep(0.2)
    names, proceeds = observed()
    if not proceeds or world.adena - money_before < proceeds:
        return "Не удалось подтвердить продажу по инвентарю и адене. Ожидаю обновления остатков."
    report = f"Продал {', '.join(names)}. Получил {proceeds} адены."
    if proceeds < expected:
        report += " Часть продажи осталась неподтверждённой."
    if skipped:
        report += " Остались в инвентаре " + ", ".join(dict.fromkeys(skipped)) + "."
    return report


async def _buy_at_merchant(
    client: GameClient, prod: ShopProduct, items: list[ShopNeed], reserve: int, aborting
) -> tuple[list[ShopNeed], list[str], list[ShopNeed], list[ShopNeed]]:
    world = client.world
    npc = await _approach_merchant(client, prod.merchant, aborting)
    if npc is None:
        return [], ["не дошёл до торговца"], [], []
    html = await open_npc_html(client, npc.object_id)
    if aborting() or world.last_html_npc not in (0, npc.object_id):
        return [], [], [], []
    match = re.search(
        rf"bypass(?:\s+-h)?\s+(npc_{npc.object_id}_Buy\s+{prod.list_id})\b", html or "", re.I
    )
    command = match.group(1) if match else f"npc_{npc.object_id}_Buy {prod.list_id}"
    if not can_interact(world.me.distance_to(npc)):
        return [], ["не дошёл до торговца"], [], []
    client.clear_buylist()
    await client.bypass(command)
    buylist = await client.wait_buylist(timeout=5.0)
    if buylist is None or buylist.list_id != prod.list_id:
        return [], ["торговец не открыл витрину"], [], []
    offers = {offer.item_id: offer for offer in buylist.items}
    candidates = []
    failed = []
    for need in items:
        offer = offers.get(need.item_id)
        if offer is None or offer.price <= 0:
            failed.append(need.name)
            continue
        current = world.item_count(need.item_id)
        count = max(0, need.have + need.want - current)
        if count:
            candidates.append(replace(need, have=current, want=count, price=offer.price))
    cart, money_skips, space_skips = _fit_purchases(
        world, candidates, max(0, min(world.adena, buylist.money) - reserve),
    )
    if not cart or aborting() or not can_interact(world.me.distance_to(npc)):
        return [], failed, money_skips, space_skips
    await client.buy_items(buylist.list_id, [(need.item_id, need.want) for need in cart])
    deadline = time.monotonic() + 6
    while not aborting() and time.monotonic() < deadline:
        if all(world.item_count(need.item_id) >= need.have + need.want for need in cart):
            break
        await asyncio.sleep(0.2)
    bought = []
    for need in cart:
        count = world.item_count(need.item_id) - need.have
        if count > 0:
            bought.append(replace(need, want=min(count, need.want)))
        if count < need.want:
            failed.append(need.name)
    return bought, failed, money_skips, space_skips


async def _equip_item(client: GameClient, item_id: int) -> bool:
    oid = client.world.item_object_id(item_id)
    if not oid:
        await asyncio.sleep(0.4)
        oid = client.world.item_object_id(item_id)
    if not oid:
        return False
    try:
        await client.use_item(oid)
        await asyncio.sleep(0.4)
        LOGGER.info("shop_equipped", extra={"item": item_id, "oid": oid})
        return True
    except Exception:
        LOGGER.debug("shop_equip_failed", exc_info=True)
        return False
