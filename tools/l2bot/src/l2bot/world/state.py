"""Состояние мира: я, NPC/мобы, предметы на земле, HP/MP, известные скиллы."""

from __future__ import annotations

import math
from collections import deque
from collections.abc import Callable, Collection
from dataclasses import dataclass, field
from enum import IntEnum
import time

from l2bot.data.combat_stats import npc_combat_info
from l2bot.data.protected_areas import ProtectedArea, protected_area_at, protected_entry
from l2bot.data.quests import scripted_quest_mob_ids
from l2bot.events import EventBus, EventKind

AGGRO_LINK_SLACK = 150  # агрессивный моб ближе (aggro_range + 150) к цели — считаем «прилипалой»


@dataclass
class Actor:
    object_id: int
    name: str = ""
    x: int = 0
    y: int = 0
    z: int = 0
    heading: int = 0
    is_npc: bool = False
    is_attackable: bool = False
    is_dead: bool = False
    run_speed: int = 0
    npc_id: int = 0
    hp: int = 0
    max_hp: int = 0
    mp: int = 0
    max_mp: int = 0
    cp: int = 0
    max_cp: int = 0
    level: int = 0
    class_id: int = 0
    movement_direction: tuple[float, float] | None = None
    pvp_flag: int = 0
    karma: int = 0

    def distance_to(self, other: "Actor | GroundItem | tuple[int, int, int]") -> float:
        if isinstance(other, tuple):
            x, y, z = other
        else:
            x, y, z = other.x, other.y, other.z
        return math.sqrt((self.x - x) ** 2 + (self.y - y) ** 2 + (self.z - z) ** 2)


@dataclass
class GroundItem:
    object_id: int
    item_id: int
    x: int = 0
    y: int = 0
    z: int = 0
    count: int = 1


class PartyLootRule(IntEnum):
    FINDERS_KEEPERS = 0
    RANDOM = 1
    RANDOM_INCLUDING_SPOIL = 2
    ROUND_ROBIN = 3
    ROUND_ROBIN_INCLUDING_SPOIL = 4


@dataclass
class InventoryItem:
    object_id: int
    item_id: int
    count: int = 1


class PetKind(IntEnum):
    SERVITOR = 1
    PET = 2


class RestartPoint(IntEnum):
    TOWN = 0
    CLAN_HALL = 1
    CASTLE = 2


@dataclass
class PetState:
    object_id: int
    kind: PetKind
    npc_id: int = 0
    name: str = ""
    x: int = 0
    y: int = 0
    z: int = 0
    hp: int = 0
    max_hp: int = 0
    mp: int = 0
    max_mp: int = 0
    fed: int = 0
    max_fed: int = 0
    dead: bool = False
    inventory: dict[int, InventoryItem] = field(default_factory=dict)


@dataclass
class BuyOffer:
    item_id: int
    count: int
    price: int


@dataclass
class ShopBuyList:
    list_id: int
    money: int
    items: list[BuyOffer] = field(default_factory=list)


@dataclass(frozen=True)
class SellOffer:
    object_id: int
    item_id: int
    count: int
    price: int


@dataclass(frozen=True)
class ShopSellList:
    list_id: int
    money: int
    items: tuple[SellOffer, ...]


@dataclass(frozen=True)
class WarehouseList:
    deposit: bool
    warehouse_type: int
    items: tuple[InventoryItem, ...]


@dataclass
class SkillKnown:
    skill_id: int
    level: int
    passive: bool = False
    disabled: bool = False


@dataclass(frozen=True)
class OwnCast:
    revision: int
    target_id: int
    skill_id: int
    at: float
    hit_time_ms: int
    reuse_ms: int


@dataclass
class AcquireOffer:
    skill_id: int
    level: int
    sp_cost: int
    skill_type: int = 0


@dataclass
class AcquireInfo:
    skill_id: int
    level: int
    sp_cost: int
    mode: int = 0
    reqs: list[tuple[int, int, int, int]] = field(default_factory=list)


@dataclass
class CharSlot:
    slot: int
    name: str
    char_id: int
    level: int
    class_id: int
    hp: float
    mp: float
    x: int
    y: int
    z: int




@dataclass
class PartyMember:
    object_id: int
    name: str
    hp: int = 0
    max_hp: int = 0
    mp: int = 0
    max_mp: int = 0
    cp: int = 0
    max_cp: int = 0
    level: int = 0
    class_id: int = 0
    x: int = 0
    y: int = 0
    z: int = 0

    def hp_percent(self) -> float:
        if not self.max_hp:
            return 100.0
        return 100.0 * self.hp / self.max_hp

    def as_actor(self) -> Actor:
        return Actor(
            object_id=self.object_id,
            name=self.name,
            x=self.x,
            y=self.y,
            z=self.z,
            hp=self.hp,
            max_hp=self.max_hp,
            mp=self.mp,
            max_mp=self.max_mp,
            level=self.level,
        )


@dataclass
class ChatLine:
    object_id: int
    say_type: int
    name: str
    text: str


@dataclass
class WorldState:
    me: Actor = field(default_factory=lambda: Actor(object_id=0))
    npcs: dict[int, Actor] = field(default_factory=dict)
    players: dict[int, Actor] = field(default_factory=dict)
    items: dict[int, GroundItem] = field(default_factory=dict)
    pet: PetState | None = None
    skills: dict[int, SkillKnown] = field(default_factory=dict)
    exp: int = 0
    experience_revision: int = 0
    death_experience: tuple[int, int] | None = None
    death_sequence: int = 0
    restart_points: frozenset[RestartPoint] = frozenset({RestartPoint.TOWN})
    sp: int = 0
    adena: int = 0
    last_html: str = ""
    last_html_npc: int = 0
    acquire_skills: list[AcquireOffer] = field(default_factory=list)
    acquire_info: AcquireInfo | None = None
    chars: list[CharSlot] = field(default_factory=list)
    entered: bool = False
    sitting: bool = False
    target_id: int = 0
    char_create_ok: bool | None = None
    char_create_fail: int | None = None
    kills: int = 0
    pickups: int = 0
    party: dict[int, PartyMember] = field(default_factory=dict)
    party_leader_id: int = 0
    party_loot: int = 0
    in_party: bool = False
    pending_invite_from: str = ""
    pending_invite_revision: int = 0
    leader_target_id: int = 0
    leader_target_updated_at: float = 0.0
    buff_until: dict[tuple[int, int], float] = field(default_factory=dict)
    self_effects: dict[int, tuple[int, float]] = field(default_factory=dict)
    self_effects_revision: int = 0
    party_effects: dict[int, dict[int, tuple[int, float]]] = field(default_factory=dict)
    chat: list[ChatLine] = field(default_factory=list)
    last_casts: list[tuple[int, int, int]] = field(default_factory=list)
    own_cast_revision: int = 0
    _own_casts: deque[OwnCast] = field(default_factory=lambda: deque(maxlen=32), repr=False)
    last_own_cast: tuple[int, int, int] | None = None
    own_cast_hit_time_ms: int = 0
    own_cast_until: float = 0.0
    own_reuse_until: dict[int, float] = field(default_factory=dict)
    following_oid: int = 0
    inventory: dict[int, InventoryItem] = field(default_factory=dict)
    inv_revision: int = 0
    inventory_weight: int | None = None
    inventory_weight_limit: int | None = None
    inventory_slot_limit: int | None = None
    equipped_oids: frozenset[int] | None = None
    right_hand_item_id: int | None = None
    pending_sale_counts: dict[int, int] = field(default_factory=dict)
    last_teleport: tuple[int, int, int] | None = None
    last_buylist: ShopBuyList | None = None
    last_sell_list: ShopSellList | None = None
    last_action_fail: float = 0.0
    last_move_ack: float = 0.0
    teleport_at: float = 0.0
    attack_stance: dict[int, bool] = field(default_factory=dict)
    last_combat_at: dict[int, float] = field(default_factory=dict)
    last_aggressors: dict[int, float] = field(default_factory=dict)
    # (monotonic, источник "npc:ID"/имя, урон, HP после) — из SystemMessage 36/37
    damage_log: deque = field(default_factory=lambda: deque(maxlen=64))
    player_hits: dict[int, float] = field(default_factory=dict)
    own_npc_hits: set[int] = field(default_factory=set)
    confirmed_spoil: set[int] = field(default_factory=set)
    sweepable_corpses: set[int] = field(default_factory=set)
    dangerous_zone: bool = False
    quests: dict[int, int] = field(default_factory=dict)
    quest_updated: float = 0.0
    plain_quest_conditions: bool = False
    on_base_class: bool = False
    event_bus: EventBus = field(default_factory=EventBus, repr=False, compare=False, init=False)
    _event_in_combat: bool = field(default=False, repr=False, compare=False, init=False)


    def item_count(self, item_id: int) -> int:
        total = 0
        for it in self.inventory.values():
            if it.item_id == int(item_id):
                total += int(it.count)
        return total

    def item_counts(self) -> dict[int, int]:
        out: dict[int, int] = {}
        for it in self.inventory.values():
            out[it.item_id] = out.get(it.item_id, 0) + int(it.count)
        return out

    def inventory_slots_used(self) -> int:
        return sum(item.count > 0 for item in self.inventory.values())

    def item_object_id(self, item_id: int) -> int | None:
        for it in self.inventory.values():
            if it.item_id == int(item_id) and it.count > 0:
                return it.object_id
        return None

    def upsert_inventory(self, item: InventoryItem) -> None:
        pending = self.pending_sale_counts.get(item.object_id)
        if pending is not None and item.count < pending:
            self.pending_sale_counts.pop(item.object_id)
        self._adjust_inventory_weight(self.inventory.get(item.object_id), item)
        if item.count <= 0:
            self.inventory.pop(item.object_id, None)
        else:
            self.inventory[item.object_id] = item
        if item.item_id == 57:
            self.adena = self.item_count(57)
        self.inv_revision += 1

    def remove_inventory(self, object_id: int) -> None:
        self.pending_sale_counts.pop(object_id, None)
        prev = self.inventory.pop(object_id, None)
        self._adjust_inventory_weight(prev, None)
        if prev is not None:
            if prev.item_id == 57:
                self.adena = self.item_count(57)
            self.inv_revision += 1

    def replace_inventory(self, current: dict[int, InventoryItem]) -> None:
        self.pending_sale_counts = {
            oid: count for oid, count in self.pending_sale_counts.items()
            if oid in current and current[oid].count >= count
        }
        weight_delta = 0
        for oid in self.inventory.keys() | current.keys():
            delta = self._inventory_weight_delta(self.inventory.get(oid), current.get(oid))
            if delta is None:
                self.inventory_weight = None
                break
            weight_delta += delta
        if self.inventory_weight is not None:
            self.inventory_weight = max(0, self.inventory_weight + weight_delta)
        self.inventory = current
        self.adena = self.item_count(57)
        self.inv_revision += 1

    def _adjust_inventory_weight(self, before: InventoryItem | None, after: InventoryItem | None) -> None:
        delta = self._inventory_weight_delta(before, after)
        if delta is None:
            self.inventory_weight = None
        elif self.inventory_weight is not None:
            self.inventory_weight = max(0, self.inventory_weight + delta)

    def _inventory_weight_delta(self, before: InventoryItem | None, after: InventoryItem | None) -> int | None:
        if self.inventory_weight is None or not self.inv_revision or before == after:
            return 0
        from l2bot.data.shops import ADENA_ID, item_data

        delta = 0
        for item, direction in ((before, -1), (after, 1)):
            if item is None or item.item_id == ADENA_ID:
                continue
            info = item_data(item.item_id)
            if info is None or info.weight is None:
                return None
            delta += direction * info.weight * max(0, item.count)
        return delta

    def mark_combat(self, object_id: int, *, stance: bool | None = None) -> None:
        if not object_id:
            return
        now = time.time()
        self.last_combat_at[object_id] = now
        if stance is True:
            self.attack_stance[object_id] = True
        elif stance is False:
            self.attack_stance[object_id] = False

    def record_cast(
        self, caster: int, target: int, skill_id: int, *, hit_time_ms: int = 0, reuse_ms: int = 0,
    ) -> None:
        cast = (caster, target, skill_id)
        self.last_casts.append(cast)
        if len(self.last_casts) > 80:
            self.last_casts = self.last_casts[-40:]
        if caster == self.me.object_id:
            self.own_cast_revision += 1
            self.last_own_cast = cast
            now = time.monotonic()
            self.own_cast_hit_time_ms = max(0, hit_time_ms)
            self.own_cast_until = now + self.own_cast_hit_time_ms / 1000 if hit_time_ms > 0 else 0.0
            if reuse_ms > 0:
                self.own_reuse_until[skill_id] = now + reuse_ms / 1000
            self._own_casts.append(OwnCast(self.own_cast_revision, target, skill_id, now, hit_time_ms, reuse_ms))

    def find_own_cast(self, target_id: int, skill_id: int, *, after: int) -> OwnCast | None:
        for cast in reversed(self._own_casts):
            if cast.revision <= after:
                break
            if cast.target_id == target_id and cast.skill_id == skill_id:
                return cast
        return None

    def in_combat(self, object_id: int, window: float = 8.0) -> bool:
        if not object_id:
            return False
        ts = self.last_combat_at.get(object_id, 0.0)
        if ts and (time.time() - ts) <= window:
            return True
        # AttackStance без свежих пакетов не держим вечно (AutoAttackStop может не прийти).
        if self.attack_stance.get(object_id):
            if ts and (time.time() - ts) <= max(window, 12.0):
                return True
            self.attack_stance[object_id] = False
        return False

    def poll_combat_event(self) -> None:
        if not self.event_bus.has_subscribers(EventKind.ENTER_COMBAT, EventKind.LEAVE_COMBAT):
            return
        oid = self.me.object_id
        active = not self.me.is_dead and self.in_combat(oid)
        if active != self._event_in_combat:
            self._event_in_combat = active
            self.event_bus.emit(EventKind.ENTER_COMBAT if active else EventKind.LEAVE_COMBAT, object_id=oid)

    def hp_percent(self) -> float:
        me = self.me
        if not me.max_hp:
            return 100.0
        return 100.0 * me.hp / me.max_hp

    def mp_percent(self) -> float:
        me = self.me
        if not me.max_mp:
            return 100.0
        return 100.0 * me.mp / me.max_mp

    def clear_region(self) -> None:
        self.own_npc_hits.clear()
        self.confirmed_spoil.clear()
        self.sweepable_corpses.clear()
        self.npcs.clear()
        self.players.clear()
        self.player_hits.clear()
        self.items.clear()
        self.target_id = 0

    def upsert_npc(self, actor: Actor) -> None:
        prev = self.npcs.get(actor.object_id)
        if prev is not None and prev.is_dead and not actor.is_dead:
            self.confirmed_spoil.discard(actor.object_id)
            self.sweepable_corpses.discard(actor.object_id)
        if prev and actor.hp == 0 and prev.hp:
            actor.hp, actor.max_hp = prev.hp, prev.max_hp
        self.npcs[actor.object_id] = actor

    def upsert_item(self, item: GroundItem) -> None:
        self.items[item.object_id] = item

    def remove(self, object_id: int) -> None:
        self.own_npc_hits.discard(object_id)
        self.confirmed_spoil.discard(object_id)
        self.sweepable_corpses.discard(object_id)
        self.npcs.pop(object_id, None)
        self.players.pop(object_id, None)
        self.player_hits.pop(object_id, None)
        if object_id in self.items:
            self.items.pop(object_id, None)
            self.pickups += 1

    def mark_dead(self, object_id: int, *, sweepable: bool = False) -> None:
        if object_id == self.me.object_id:
            if not self.me.is_dead:
                self.record_death_experience(self.exp, self.experience_revision)
            self.me.is_dead = True
            self.me.hp = 0
            return
        if self.pet is not None and self.pet.object_id == object_id:
            self.pet.dead = True
            self.pet.hp = 0
        player = self.players.get(object_id)
        if player is not None:
            player.is_dead = True
            player.hp = 0
        member = self.party.get(object_id)
        if member is not None:
            member.hp = 0
        npc = self.npcs.get(object_id)
        if npc is None:
            return
        if sweepable:
            self.sweepable_corpses.add(object_id)
        self.own_npc_hits.discard(object_id)
        if npc.is_dead:
            npc.hp = 0
            return
        npc.is_dead = True
        npc.hp = 0
        if npc.is_attackable:
            self.kills += 1

    def record_death_experience(self, exp: int, revision: int) -> None:
        self.death_experience = (exp, revision)
        self.death_sequence += 1
        self.restart_points = frozenset({RestartPoint.TOWN})

    def mark_revived(self, object_id: int) -> None:
        if self.pet is not None and self.pet.object_id == object_id:
            self.pet.dead = False
        actor = self.me if object_id == self.me.object_id else self.players.get(object_id)
        if actor is None:
            actor = self.npcs.get(object_id)
        if actor is not None:
            actor.is_dead = False

    def apply_status(self, object_id: int, attr: int, value: int) -> None:
        target = self.me if object_id == self.me.object_id else self.npcs.get(object_id)
        if target is None:
            target = self.players.get(object_id)
        if target is None:
            return
        if attr == 1:
            target.level = value
        elif attr == 2:
            if target is self.me:
                self.exp = value
        elif attr == 13:
            if target is self.me:
                self.sp = value
        elif attr == 9:
            target.hp = value
            if target is self.me and value > 0:
                target.is_dead = False
        elif attr == 10:
            target.max_hp = value
        elif attr == 11:
            target.mp = value
        elif attr == 12:
            target.max_mp = value
        elif attr == 33:
            target.cp = value
        elif attr == 34:
            target.max_cp = value
        # aCis шлёт MAX_HP раньше CUR_HP (Player.setTarget). Смерть NPC
        # засчитываем только по самому CUR_HP, иначе живой моб с hp=0 по
        # умолчанию помечается мёртвым при выборе цели.
        if attr == 9 and target is not self.me and target.is_npc and target.hp <= 0 and not target.is_dead:
            self.mark_dead(object_id)

    def hp_percent(self) -> float:
        if not self.me.max_hp:
            return 100.0
        return 100.0 * self.me.hp / self.me.max_hp

    def mp_percent(self) -> float:
        if not self.me.max_mp:
            return 100.0
        return 100.0 * self.me.mp / self.me.max_mp

    def combat_mob(
        self, object_id: int, *, allow_raids: bool = False, quest_mob_ids: Collection[int] = (),
        quest_target_oid: int = 0,
    ) -> Actor | None:
        npc = self.npcs.get(object_id)
        if (
            npc is None or npc.is_dead or not npc.is_attackable or object_id == self.me.object_id
            or object_id in self.players or object_id in self.party
        ):
            return None
        npc_id = npc.npc_id % 1_000_000
        info = npc_combat_info(npc_id)
        if not info.targetable or (info.raid and not allow_raids):
            return None
        if (info.quest_only or npc_id in scripted_quest_mob_ids()) and (
            object_id != quest_target_oid and npc_id not in quest_mob_ids
        ):
            return None
        if protected_entry((self.me.x, self.me.y, self.me.z), (npc.x, npc.y, npc.z)) is not None:
            return None
        return npc

    def protected_area(self) -> ProtectedArea | None:
        return protected_area_at((self.me.x, self.me.y, self.me.z))

    def in_dangerous_zone(self) -> bool:
        return self.dangerous_zone or self.protected_area() is not None

    def foreign_players(self) -> list[Actor]:
        return [player for oid, player in self.players.items()
                if oid != self.me.object_id and oid not in self.party and not player.is_dead]

    def visible_aggro_by_oid(self) -> dict[int, tuple[int, int, int, int]]:
        return {
            oid: (mob.x, mob.y, mob.z, radius)
            for oid, mob in self.npcs.items()
            if mob.is_attackable and not mob.is_dead
            and (radius := npc_combat_info(mob.npc_id % 1_000_000).aggro_range) > 0
        }

    def visible_aggro_areas(self) -> tuple[tuple[int, int, int, int], ...]:
        return tuple(self.visible_aggro_by_oid().values())

    def nearest_mob(
        self,
        radius: int,
        *,
        min_level: int | None = None,
        max_level: int | None = None,
        npc_ids: set[int] | None = None,
        avoid_ids: set[int] | None = None,
        preferred_oid: int = 0,
        priority: str = "nearest",
        excluded_oids: set[int] | None = None,
        area: tuple[tuple[int, int, int], int] | None = None,
        allow_raids: bool = False,
    ) -> Actor | None:
        me = self.me
        best: Actor | None = None
        best_score = (float("inf"), float("inf"), float("inf"))
        want = {int(i) % 1_000_000 for i in npc_ids} if npc_ids else None
        avoid = {int(i) % 1_000_000 for i in avoid_ids} if avoid_ids else set()
        mobs = [npc for oid in self.npcs if (npc := self.combat_mob(oid, allow_raids=allow_raids)) is not None]
        pre_pull = not self.in_combat(me.object_id)
        by_clan: dict[str, list[Actor]] = {}
        # агрессивные рядом с целью сами вступят в бой (круг 4: оракул соло погибал от «второго» моба)
        aggressive: list[tuple[Actor, int]] = []
        if pre_pull:
            for npc in mobs:
                info = npc_combat_info(npc.npc_id % 1_000_000)
                for clan in info.clans:
                    by_clan.setdefault(clan, []).append(npc)
                if info.aggro_range:
                    aggressive.append((npc, info.aggro_range))
        now = time.time()
        for npc in mobs:
            if excluded_oids and npc.object_id in excluded_oids:
                continue
            tid = int(npc.npc_id or 0) % 1_000_000
            if want is not None and tid not in want:
                continue
            if tid and tid in avoid:
                continue
            if min_level is not None and npc.level and npc.level < min_level:
                continue
            if max_level is not None and npc.level and npc.level > max_level:
                continue
            # если уровень неизвестен — берём, фильтр сработает после таргета
            d = me.distance_to(npc)
            if d > radius:
                continue
            if area is not None and npc.distance_to(area[0]) > area[1]:
                continue
            if npc.object_id == preferred_oid:
                return npc
            info = npc_combat_info(tid)
            linked = 0
            if by_clan and info.clan_range:
                linked = len({
                    other.object_id for clan in info.clans for other in by_clan[clan]
                    if other is not npc and npc.distance_to(other) <= info.clan_range
                })
            linked += sum(
                1 for other, aggro in aggressive
                if other is not npc and npc.distance_to(other) <= aggro + AGGRO_LINK_SLACK
            )
            if priority == "aggressor":
                preference = now - self.last_aggressors.get(npc.object_id, 0.0) > 12.0
            elif priority == "weak":
                preference = npc.hp / npc.max_hp if npc.max_hp else 1.0
            else:
                preference = 0
            score = (linked, preference, d)
            if score <= best_score:
                best, best_score = npc, score
        return best

    def decode_quest_cond(self, flags: int) -> int:
        from l2bot.data.quests import cond_from_flags
        return cond_from_flags(flags, plain=self.plain_quest_conditions)

    def quest_cond(self, quest_id: int) -> int:
        return self.decode_quest_cond(int((self.quests or {}).get(int(quest_id), 0) or 0))


    def nearest_item(self, radius: int, rank: Callable[[GroundItem], int | None] | None = None) -> GroundItem | None:
        best: GroundItem | None = None
        best_score = (math.inf, math.inf)
        for item in self.items.values():
            d = self.me.distance_to(item)
            if d > radius:
                continue
            priority = rank(item) if rank is not None else 0
            if priority is not None and (priority, d) < best_score:
                best, best_score = item, (priority, d)
        return best

    def exp_percent(self) -> float:
        from l2bot.data.levels import exp_percent
        return exp_percent(self.me.level, self.exp)

    def has_skill(self, skill_id: int) -> bool:
        skill = self.skills.get(skill_id)
        return bool(skill) and not skill.passive and not skill.disabled

    def upsert_party_member(self, member: PartyMember) -> None:
        prev = self.party.get(member.object_id)
        if prev and member.x == 0 and member.y == 0:
            member.x, member.y, member.z = prev.x, prev.y, prev.z
        self.party[member.object_id] = member
        self.in_party = True
        # зеркало в players, чтобы двигать по MoveToLocation/CharInfo
        pl = self.players.get(member.object_id)
        if pl is None:
            self.players[member.object_id] = Actor(
                object_id=member.object_id, name=member.name,
                x=member.x, y=member.y, z=member.z,
                hp=member.hp, max_hp=member.max_hp, mp=member.mp, max_mp=member.max_mp,
                level=member.level,
                is_dead=member.max_hp > 0 and member.hp <= 0,
            )
        else:
            if member.x or member.y:
                pl.x, pl.y, pl.z = member.x, member.y, member.z
            if member.max_hp > 0:
                pl.hp, pl.max_hp = member.hp, member.max_hp
                pl.is_dead = member.hp <= 0

    def clear_party(self) -> None:
        self.discard_party_effects(tuple(self.party_effects))
        self.party.clear()
        self.party_leader_id = 0
        self.in_party = False
        self.set_leader_target(0)

    def set_leader_target(self, oid: int) -> None:
        self.leader_target_id = oid
        self.leader_target_updated_at = time.monotonic()

    def party_leader(self) -> PartyMember | None:
        if self.party_leader_id == self.me.object_id:
            return None
        return self.party.get(self.party_leader_id)

    def party_leader_position(self) -> tuple[int, int, int] | None:
        if not self.party_leader_id or self.party_leader_id == self.me.object_id:
            return None
        for leader in (self.players.get(self.party_leader_id), self.party_leader()):
            if leader is not None and (leader.x or leader.y or leader.z):
                return leader.x, leader.y, leader.z
        return None

    def leader_in_pvp(self) -> bool:
        leader_id = self.party_leader_id
        if not leader_id or leader_id == self.me.object_id or not self.in_combat(leader_id):
            return False
        leader = self.players.get(leader_id)
        target = self.leader_target_id
        return bool((leader and leader.pvp_flag > 0) or (
            target in self.players and target != self.me.object_id and target not in self.party
        ))

    def party_loot_rule(self) -> PartyLootRule | None:
        try:
            return PartyLootRule(self.party_loot)
        except ValueError:
            return None

    def sync_actor_position(self, object_id: int, x: int, y: int, z: int) -> None:
        if object_id == self.me.object_id:
            self.me.x, self.me.y, self.me.z = x, y, z
            return
        if object_id in self.npcs:
            self.npcs[object_id].x, self.npcs[object_id].y, self.npcs[object_id].z = x, y, z
        if object_id in self.players:
            self.players[object_id].x, self.players[object_id].y, self.players[object_id].z = x, y, z
        if object_id in self.party:
            self.party[object_id].x, self.party[object_id].y, self.party[object_id].z = x, y, z

    def mark_buff(self, target_id: int, skill_id: int, duration_ms: int, now: float | None = None) -> None:
        when = now if now is not None else time.monotonic()
        self.buff_until[(target_id, skill_id)] = when + duration_ms / 1000.0

    def replace_self_effects(self, effects: dict[int, tuple[int, int]], now: float | None = None) -> None:
        self.self_effects = self._replace_effects(self.me.object_id, self.self_effects, effects, now)
        self.self_effects_revision += 1

    def replace_party_effects(self, oid: int, effects: dict[int, tuple[int, int]]) -> None:
        if oid in self.party and oid != self.me.object_id:
            self.party_effects[oid] = self._replace_effects(oid, self.party_effects.get(oid, {}), effects)

    def discard_party_effects(self, oids) -> None:
        for oid in oids:
            for skill_id in self.party_effects.pop(oid, {}):
                self.buff_until.pop((oid, skill_id), None)

    def active_effects(self, target_id: int, now: float | None = None) -> dict[int, int]:
        when = now if now is not None else time.monotonic()
        effects = self.self_effects if target_id == self.me.object_id else self.party_effects.get(target_id, {})
        return {skill_id: level for skill_id, (level, expiry) in effects.items() if expiry > when}

    def _replace_effects(
        self, oid: int, previous: dict[int, tuple[int, float]], effects: dict[int, tuple[int, int]],
        now: float | None = None,
    ) -> dict[int, tuple[int, float]]:
        when = now if now is not None else time.monotonic()
        for skill_id in previous.keys() - effects.keys():
            self.buff_until.pop((oid, skill_id), None)
        current = {
            skill_id: (level, float("inf") if seconds < 0 else when + seconds)
            for skill_id, (level, seconds) in effects.items()
        }
        for skill_id, (_, expiry) in current.items():
            self.buff_until[(oid, skill_id)] = expiry
        return current

    def buff_expired(self, target_id: int, skill_id: int, margin: float = 5.0, now: float | None = None) -> bool:
        when = now if now is not None else time.monotonic()
        expiry = self.buff_until.get((target_id, skill_id))
        if expiry is None:
            return True
        return when + margin >= expiry
