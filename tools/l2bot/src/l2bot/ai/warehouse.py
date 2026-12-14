"""Use private warehouse offers and confirm item transfers in inventory."""

from __future__ import annotations

import asyncio
import re
import time
import xml.etree.ElementTree as ET
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache

from l2bot.ai.approach import can_interact, open_npc_html
from l2bot.data.datapack import datapack_xml_dir
from l2bot.data.quests import quest_item_ids
from l2bot.data.shops import ADENA_ID, ShopMerchant, item_data, item_name
from l2bot.data.trainers import _parse_spawns
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor, WarehouseList, WorldState

PERSONAL_WAREHOUSE = 1


@dataclass(frozen=True)
class WarehousePlan:
    deposits: tuple[tuple[int, int, int], ...] = ()  # object ID, item ID, count
    withdrawals: tuple[tuple[int, int, int], ...] = ()  # item ID, missing count, target count

    def __bool__(self) -> bool:
        return bool(self.deposits or self.withdrawals)

    def approved_part(self, approved: WarehousePlan) -> WarehousePlan:
        deposits = {(oid, item_id): count for oid, item_id, count in approved.deposits}
        withdrawals = {item_id: count for item_id, count, _ in approved.withdrawals}
        return WarehousePlan(
            tuple((oid, item_id, min(count, deposits[oid, item_id]))
                  for oid, item_id, count in self.deposits if (oid, item_id) in deposits),
            tuple((item_id, min(missing, withdrawals[item_id]), target)
                  for item_id, missing, target in self.withdrawals if item_id in withdrawals),
        )


def build_warehouse_plan(world: WorldState, config) -> WarehousePlan:
    targets = getattr(config, "warehouse_withdraw_targets", {})
    deposit_ids = set(getattr(config, "warehouse_deposit_ids", ())) - targets.keys() - {ADENA_ID}
    deposits = []
    for item in world.inventory.values():
        if not deposit_ids or item.item_id not in deposit_ids or item.count <= 0:
            continue
        if item.item_id in quest_item_ids(include_exchanges=False) or item.object_id in (world.equipped_oids or ()):
            continue
        info = item_data(item.item_id)
        if info is None or info.category == "QUEST" or (world.equipped_oids is None and info.category in {"WEAPON", "ARMOR"}):
            continue
        deposits.append((item.object_id, item.item_id, item.count))
    withdrawals = tuple(
        (item_id, missing, target) for item_id, target in targets.items()
        if (missing := target - world.item_count(item_id)) > 0
    )
    return WarehousePlan(tuple(deposits), withdrawals)


@lru_cache(maxsize=1)
def warehouse_keepers() -> tuple[ShopMerchant, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    ids = set()
    for path in (xml / "npcs").glob("*.xml"):
        try:
            for npc in ET.parse(path).iter("npc"):
                npc_id = npc.get("id", "")
                if npc_id.isdigit() and npc.find("set[@name='type'][@val='WarehouseKeeper']") is not None:
                    ids.add(int(npc_id))
        except (OSError, ET.ParseError):
            continue
    return tuple(ShopMerchant(*row) for row in _parse_spawns(xml, ids))


def nearby_warehouses(world: WorldState) -> list[ShopMerchant]:
    me = world.me
    return sorted(warehouse_keepers(), key=lambda npc: me.distance_to((npc.x, npc.y, npc.z)))


def warehouse_summary(plan: WarehousePlan) -> str:
    messages = []
    if plan.deposits:
        messages.append("На склад " + ", ".join(f"{item_name(item_id)} x{count}" for _, item_id, count in plan.deposits) + ".")
    if plan.withdrawals:
        messages.append("Со склада " + ", ".join(f"{item_name(item_id)} x{count}" for item_id, count, _ in plan.withdrawals) + ".")
    return " ".join(messages)


async def open_personal_list(client: GameClient, npc: Actor, deposit: bool, aborting) -> WarehouseList | None:
    world = client.world
    action = "DepositP" if deposit else "WithdrawP"
    owner = re.escape(f"npc_{npc.object_id}_")
    link = re.compile(rf"""bypass(?:\s+-h)?\s+({owner}(?:{action}|Chat\s+[1-9][0-9]*))\s*['"]""", re.I)
    html = await open_npc_html(client, npc.object_id)
    if not await client.wait_target(npc.object_id):
        return None
    visited: set[str] = set()
    for _ in range(3):
        if aborting() or world.last_html_npc != npc.object_id or not can_interact(world.me.distance_to(npc)):
            return None
        commands = link.findall(html or "")
        if command := next((cmd for cmd in commands if cmd.casefold().endswith(action.casefold())), None):
            client.clear_warehouse_list()
            await client.bypass(command)
            listing = await client.wait_warehouse_list()
            return listing if listing and listing.deposit == deposit and listing.warehouse_type == PERSONAL_WAREHOUSE else None
        page = next((cmd for cmd in commands if cmd not in visited), None)
        if page is None:
            return None
        visited.add(page)
        client.clear_html()
        await client.bypass(page)
        html = await client.wait_html(timeout=3.0)
    return None


def _transfer_rows(world: WorldState, listing: WarehouseList, plan: WarehousePlan) -> list[tuple[int, int, int]]:
    rows = []
    if listing.deposit:
        offers = {item.object_id: item for item in listing.items}
        for oid, item_id, approved in plan.deposits:
            item = world.inventory.get(oid)
            offer = offers.get(oid)
            if item is None or offer is None or item.item_id != item_id or offer.item_id != item_id:
                continue
            if oid in (world.equipped_oids or ()):
                continue
            count = min(item.count, offer.count, approved)
            if count > 0:
                rows.append((oid, item_id, count))
    else:
        counts = world.item_counts()
        remaining = {item_id: min(approved, target - counts.get(item_id, 0)) for item_id, approved, target in plan.withdrawals}
        stacks = {item_id for item_id, count in counts.items() if count > 0}
        slots = None if world.inventory_slot_limit is None else max(0, world.inventory_slot_limit - world.inventory_slots_used())
        weight = None
        if world.inventory_weight_limit is not None and world.inventory_weight is not None:
            weight = max(0, world.inventory_weight_limit - world.inventory_weight)
        for item in listing.items:
            count = min(item.count, remaining.get(item.item_id, 0))
            if count <= 0:
                continue
            info = item_data(item.item_id)
            stack = bool(info and info.stackable)
            unit_weight = info.weight if info else None
            if weight is not None and unit_weight is not None and unit_weight > 0:
                count = min(count, weight // unit_weight)
            if slots is not None:
                if not stack:
                    count = min(count, slots)
                elif item.item_id not in stacks and slots < 1:
                    count = 0
            if count <= 0:
                continue
            rows.append((item.object_id, item.item_id, count))
            remaining[item.item_id] -= count
            if slots is not None:
                slots -= int(item.item_id not in stacks) if stack else count
            if weight is not None and unit_weight is not None:
                weight -= count * unit_weight
            stacks.add(item.item_id)
    return rows


async def transfer_items(client: GameClient, listing: WarehouseList, plan: WarehousePlan, aborting) -> tuple[bool, str]:
    world = client.world
    rows = _transfer_rows(world, listing, plan)
    if not rows:
        return True, "Склад не предложил выбранные предметы."
    quantities: Counter[int] = Counter()
    for _, item_id, count in rows:
        quantities[item_id] += count
    before = {item_id: world.item_count(item_id) for item_id in quantities}
    if aborting():
        return False, "Операцию на складе отложил до безопасного окна."
    await client.warehouse_transfer(listing.deposit, [(oid, count) for oid, _, count in rows])
    direction = -1 if listing.deposit else 1
    deadline = time.monotonic() + 5.0
    while not aborting():
        if all(direction * (world.item_count(item_id) - before[item_id]) >= count for item_id, count in quantities.items()):
            moved = ", ".join(f"{item_name(item_id)} x{count}" for item_id, count in quantities.items())
            return True, ("На склад положил " if listing.deposit else "Со склада забрал ") + moved + "."
        if time.monotonic() >= deadline:
            break
        await asyncio.sleep(0.15)
    return False, "Склад не подтвердил все изменения инвентаря."
