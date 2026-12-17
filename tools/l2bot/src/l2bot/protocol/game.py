"""Клиент game-сервера Interlude: протокол, XOR GameCrypt, персонаж, EnterWorld."""

from __future__ import annotations

import asyncio
import math
import logging
import time
from collections import deque
from collections.abc import Callable, Awaitable
from dataclasses import dataclass

from l2bot.data.combat_stats import SPOIL_SKILL_ID, skill_combat_stats
from l2bot.data.protected_areas import protected_entry
from l2bot.data.quests import cond_from_flags
from l2bot.events import EventKind
from l2bot.protocol import opcodes as op
from l2bot.protocol.profiles import get_profile, require_loopback
from l2bot.protocol.buffer import PacketReader, PacketWriter
from l2bot.protocol.game_crypt import GameCrypt, compose_key
from l2bot.protocol.login import LoginSession
from l2bot.protocol.transport import frame, read_packet
from l2bot.world.state import (
    AcquireInfo,
    AcquireOffer,
    Actor,
    BuyOffer,
    CharSlot,
    ChatLine,
    GroundItem,
    InventoryItem,
    PartyMember,
    PetKind,
    PetState,
    RestartPoint,
    SellOffer,
    ShopBuyList,
    ShopSellList,
    SkillKnown,
    WarehouseList,
    WorldState,
)

LOGGER = logging.getLogger("l2bot.game")

# Mobius Player.sitDown/standUp schedule a 2500 ms animation.
# The loopback QA client leaves a small scheduling margin.
_MOBIUS_WAIT_ANIMATION = 2.65

PARTY_SUPPORT_TYPES = frozenset({
    "BALANCE_LIFE", "BUFF", "CANCEL_DEBUFF", "COMBATPOINTHEAL", "HEAL", "HEAL_PERCENT",
    "HEAL_STATIC", "HOT", "MANAHEAL", "MANAHEAL_PERCENT", "MANARECHARGE", "MPHOT",
    "NEGATE", "RESURRECT",
})

OnPacket = Callable[[int, bytes], Awaitable[None] | None]


def _tid(npc_id: int) -> int:
    return int(npc_id or 0) % 1_000_000


class GameClient:
    def __init__(self, session: LoginSession, protocol: int = 746, *, low_hp_percent: int = 30) -> None:
        self._sent_tail: deque[tuple[float, int]] = deque(maxlen=8)
        # геодата для «пола» при интерполяции движения (ставится при запуске бота, в тестах None)
        self.terrain = None
        self.session = session
        self.profile = get_profile(getattr(session, "server", "acis"))
        self.protocol = protocol
        self.crypt = GameCrypt()
        self.world = WorldState(plain_quest_conditions=self.profile.name == "mobius")
        self._low_hp_percent = low_hp_percent
        self._low_hp = False
        self._reader: asyncio.StreamReader | None = None
        self._writer: asyncio.StreamWriter | None = None
        self._running = False
        self._char_list_event = asyncio.Event()
        self._create_event = asyncio.Event()
        self._template_event = asyncio.Event()
        self._char_selected_event = asyncio.Event()
        self._entered_event = asyncio.Event()
        self._party_event = asyncio.Event()
        self._invite_event = asyncio.Event()
        self._html_event = asyncio.Event()
        self._buy_event = asyncio.Event()
        self._sell_event = asyncio.Event()
        self._warehouse_event = asyncio.Event()
        self._warehouse_list: WarehouseList | None = None
        self._recipe_book_events = {True: asyncio.Event(), False: asyncio.Event()}
        self._recipe_books: dict[bool, frozenset[int]] = {}
        self._acquire_event = asyncio.Event()
        self._acquire_info_event = asyncio.Event()
        self._teleport_event = asyncio.Event()
        self._teleport_sequence = 0
        self._appeared_sequence = 0
        self._appearance_lock = asyncio.Lock()
        self._wait_type_lock = asyncio.Lock()
        self._mobius_sitting_at: float | None = None
        self._quest_event = asyncio.Event()
        self._inventory_event = asyncio.Event()
        self._level_seen = 0
        self._userinfo_level_at = 0.0
        self._snap_handle = None
        self._move_from = None
        self._move_to = None
        self._move_t0 = 0.0
        self._listeners: list[OnPacket] = []

    def add_listener(self, fn: OnPacket) -> None:
        self._listeners.append(fn)

    @property
    def connected(self) -> bool:
        return self._running

    @property
    def move_destination(self) -> tuple[int, int, int] | None:
        return self._move_to

    async def connect(self) -> None:
        self._reader, self._writer = await asyncio.open_connection(
            require_loopback(self.session.game_host), self.session.game_port
        )
        LOGGER.info("connected", extra={"host": self.session.game_host, "port": self.session.game_port})
        # ProtocolVersion уходит незашифрованным.
        await self._send_raw(PacketWriter().c(op.C_PROTOCOL_VERSION).d(self.protocol).to_bytes())
        body = await read_packet(self._reader)
        self._handle_version_check(body)
        await self._send(
            PacketWriter()
            .c(op.C_AUTH_LOGIN)
            .s(self.session.account)
            .d(self.session.play_ok2)
            .d(self.session.play_ok1)
            .d(self.session.login_ok1)
            .d(self.session.login_ok2)
            .to_bytes()
        )
        self._running = True
        asyncio.create_task(self._recv_loop(), name="l2bot-game-recv")

    async def wait_char_list(self, timeout: float = 30.0) -> list[CharSlot]:
        await asyncio.wait_for(self._char_list_event.wait(), timeout)
        return list(self.world.chars)

    async def create_character(
        self,
        name: str,
        race: int = 0,
        sex: int = 0,
        class_id: int = 0,
        hair_style: int = 0,
        hair_color: int = 0,
        face: int = 0,
        timeout: float = 20.0,
    ) -> bool:
        self._create_event.clear()
        self.world.char_create_ok = None
        self.world.char_create_fail = None
        self._char_list_event.clear()
        if self.profile.character_template_request:
            self._template_event.clear()
            await self._send(PacketWriter().c(op.C_NEW_CHARACTER).to_bytes())
            await asyncio.wait_for(self._template_event.wait(), timeout)
        w = PacketWriter()
        w.c(op.C_CHAR_CREATE).s(name).d(race).d(sex).d(class_id)
        for _ in range(6):
            w.d(0)  # int/str/con/men/dex/wit — сервер игнорирует
        w.d(hair_style).d(hair_color).d(face)
        await self._send(w.to_bytes())
        await asyncio.wait_for(self._create_event.wait(), timeout)
        return bool(self.world.char_create_ok)

    async def select_and_enter(self, slot: int = 0, timeout: float = 60.0) -> None:
        self._char_selected_event.clear()
        self._entered_event.clear()
        async with asyncio.timeout(timeout):
            await self._send(PacketWriter().c(op.C_GAME_START).d(slot).h(0).d(0).d(0).d(0).to_bytes())
            await self._char_selected_event.wait()
            await self._send(self.profile.enter_world())
            await self._send(PacketWriter().c(op.C_QUEST_LIST).to_bytes())
            await self._send(PacketWriter().c(op.C_EX).h(op.C_EX_MANOR_LIST).to_bytes())
            await self._entered_event.wait()
        LOGGER.info(
            "entered_world",
            extra={
                "char": self.world.me.name,
                "oid": self.world.me.object_id,
                "x": self.world.me.x,
                "y": self.world.me.y,
                "z": self.world.me.z,
                "hp": self.world.me.hp,
                "mp": self.world.me.mp,
            },
        )

    async def action(self, object_id: int, shift: bool = False) -> None:
        me = self.world.me
        await self._send(
            PacketWriter().c(op.C_ACTION).d(object_id).d(me.x).d(me.y).d(me.z).c(1 if shift else 0).to_bytes()
        )
        # цель подтверждает сервер пакетом TargetSelected — не ставим её сами

    async def cancel_target(self) -> None:
        await self._send(PacketWriter().c(op.C_TARGET_CANCEL).h(1).to_bytes())

    async def wait_target(self, object_id: int, timeout: float = 1.0) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.world.target_id == object_id:
                return True
            await asyncio.sleep(0.05)
        return self.world.target_id == object_id

    async def wait_untargeted(self, timeout: float = 0.8) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.world.target_id == 0:
                return True
            await asyncio.sleep(0.05)
        return self.world.target_id == 0

    async def wait_skill_landed(self, skill_id: int, after: int, timeout: float = 1.5) -> tuple[int, int, int] | None:
        """Ждёт MagicSkillUse своего персонажа после указанной ревизии."""
        def confirmed() -> tuple[int, int, int] | None:
            entry = self.world.last_own_cast
            if self.world.own_cast_revision > after and entry and entry[2] == skill_id:
                return entry
            return None

        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if entry := confirmed():
                return entry
            await asyncio.sleep(0.05)
        return confirmed()

    async def attack(self, object_id: int, shift: bool = False) -> None:
        me = self.world.me
        await self._send(
            PacketWriter().c(op.C_ATTACK).d(object_id).d(me.x).d(me.y).d(me.z).c(1 if shift else 0).to_bytes()
        )
        # цель подтверждает сервер (MyTargetSelected). Раньше ставили её сами — и если объекта на сервере уже
        # нет (призрак после телепорта/пропущенного DeleteObject), бот минутами слал атаку в пустоту, получая
        # ActionFailed, пока настоящий моб его бил (живой прогон TestDD у Cruma, раунд 3).

    async def use_skill(self, skill_id: int, ctrl: bool = True, shift: bool = False) -> None:
        await self._send(
            PacketWriter().c(op.C_MAGIC_SKILL_USE).d(skill_id).d(1 if ctrl else 0).c(1 if shift else 0).to_bytes()
        )

    async def sit(self) -> None:
        async with self._wait_type_lock:
            await self._send(PacketWriter().c(op.C_WAIT_TYPE).d(0).to_bytes())
            if self.profile.name == "mobius" and not self.world.sitting:
                self._mobius_sitting_at = time.monotonic()
            self.world.sitting = True

    async def stand(self) -> None:
        async with self._wait_type_lock:
            sitting_at = self._mobius_sitting_at
            if sitting_at is not None:
                # The server ignores a stand sent before the sit animation ends.
                remaining = sitting_at + _MOBIUS_WAIT_ANIMATION - time.monotonic()
                if remaining > 0:
                    await asyncio.sleep(remaining)
            await self._send(PacketWriter().c(op.C_WAIT_TYPE).d(1).to_bytes())
            if sitting_at is not None:
                # Mobius's AI rejects moves until the stand animation is done.
                await asyncio.sleep(_MOBIUS_WAIT_ANIMATION)
                self._mobius_sitting_at = None
            self.world.sitting = False

    async def pet_action(self, action: int) -> None:
        await self._send(PacketWriter().c(op.C_ACTION_USE).d(action).d(0).c(0).to_bytes())

    async def give_pet_item(self, object_id: int, count: int) -> None:
        await self._send(PacketWriter().c(op.C_REQUEST_GIVE_ITEM_TO_PET).d(object_id).d(count).to_bytes())

    async def use_pet_item(self, object_id: int) -> None:
        await self._send(PacketWriter().c(op.C_REQUEST_PET_USE_ITEM).d(object_id).to_bytes())

    async def move_to(self, x: int, y: int, z: int) -> None:
        me = self.world.me
        if area := protected_entry((me.x, me.y, me.z), (x, y, z)):
            LOGGER.debug("protected_move_skipped", extra={"area": area.kind})
            return
        await self._send(
            PacketWriter().c(op.C_MOVE).d(x).d(y).d(z).d(me.x).d(me.y).d(me.z).d(1).to_bytes()
        )

    async def validate_position(self) -> None:
        me = self.world.me
        await self._send(
            PacketWriter().c(op.C_VALIDATE_POSITION).d(me.x).d(me.y).d(me.z).d(me.heading).d(0).to_bytes()
        )

    async def say_party(self, text: str) -> None:
        await self._send(PacketWriter().c(op.C_SAY).s(text).d(op.SAY_PARTY).to_bytes())

    async def say_all(self, text: str) -> None:
        await self._send(PacketWriter().c(op.C_SAY).s(text).d(op.SAY_ALL).to_bytes())

    async def invite_party(self, name: str, loot_rule: int = 0) -> None:
        await self._send(PacketWriter().c(op.C_JOIN_PARTY).s(name).d(loot_rule).to_bytes())
        LOGGER.info("party_invite_sent", extra={"to": name})

    async def answer_party(self, accept: bool = True) -> None:
        await self._send(PacketWriter().c(op.C_ANSWER_PARTY).d(1 if accept else 0).to_bytes())
        LOGGER.info("party_answer", extra={"accept": int(accept), "from": self.world.pending_invite_from})

    async def wait_party(self, timeout: float = 30.0) -> None:
        await asyncio.wait_for(self._party_event.wait(), timeout)

    async def wait_invite(self, timeout: float = 30.0) -> str:
        await asyncio.wait_for(self._invite_event.wait(), timeout)
        return self.world.pending_invite_from


    async def bypass(self, command: str) -> None:
        await self._send(PacketWriter().c(op.C_REQUEST_BYPASS).s(command).to_bytes())


    async def request_quest_list(self) -> None:
        self._quest_event.clear()
        await self._send(PacketWriter().c(op.C_QUEST_LIST).to_bytes())

    async def wait_quests(self, timeout: float = 3.0) -> dict[int, int]:
        try:
            await asyncio.wait_for(self._quest_event.wait(), timeout)
        except asyncio.TimeoutError:
            pass
        return getattr(self.world, "quests", {}) or {}

    async def wait_inventory(self, timeout: float = 3.0) -> bool:
        try:
            await asyncio.wait_for(self._inventory_event.wait(), timeout)
        except asyncio.TimeoutError:
            return False
        return True

    async def refresh_inventory(self) -> bool:
        self._inventory_event.clear()
        await self._send(PacketWriter().c(op.C_REQUEST_ITEM_LIST).to_bytes())
        return await self.wait_inventory()

    async def request_skill_list(self) -> None:
        await self._send(PacketWriter().c(op.C_REQUEST_SKILL_LIST).to_bytes())

    async def request_acquire_skill_info(self, skill_id: int, level: int, skill_type: int = 0) -> None:
        await self._send(
            PacketWriter().c(op.C_REQUEST_ACQUIRE_SKILL_INFO).d(skill_id).d(level).d(skill_type).to_bytes()
        )

    async def auto_shot(self, item_id: int, on: bool = True) -> None:
        """RequestAutoSoulShot (D0:0005): включить/выключить автоиспользование сосок/спиритов по item_id."""
        await self._send(PacketWriter().c(0xD0).h(0x05).d(int(item_id)).d(1 if on else 0).to_bytes())

    async def use_item(self, object_id: int, ctrl: bool = False) -> None:
        await self._send(PacketWriter().c(op.C_USE_ITEM).d(object_id).d(1 if ctrl else 0).to_bytes())

    async def appearing(self) -> None:
        async with self._appearance_lock:
            sequence = self._teleport_sequence
            if sequence and sequence == self._appeared_sequence:
                return
            await self._send(PacketWriter().c(op.C_APPEARING).to_bytes())
            self._appeared_sequence = sequence

    async def request_restart_point(self, point: int = 0) -> None:
        """0 = город / деревня. Только когда персонаж мёртв."""
        await self._send(PacketWriter().c(op.C_REQUEST_RESTART_POINT).d(int(point)).to_bytes())

    def clear_teleport(self) -> None:
        self.world.last_teleport = None
        self._teleport_event.clear()

    async def wait_teleport(self, timeout: float = 25.0) -> tuple[int, int, int] | None:
        try:
            await asyncio.wait_for(self._teleport_event.wait(), timeout=timeout)
        except asyncio.TimeoutError:
            return self.world.last_teleport
        return self.world.last_teleport

    async def request_acquire_skill(self, skill_id: int, level: int, skill_type: int = 0) -> None:
        await self._send(
            PacketWriter().c(op.C_REQUEST_ACQUIRE_SKILL).d(skill_id).d(level).d(skill_type).to_bytes()
        )

    def clear_html(self) -> None:
        self.world.last_html = ""
        self.world.last_html_npc = 0
        self._html_event.clear()

    def clear_acquire(self) -> None:
        self.world.acquire_skills = []
        self.world.acquire_info = None
        self._acquire_event.clear()
        self._acquire_info_event.clear()

    async def wait_html(self, timeout: float = 4.0) -> str:
        try:
            await asyncio.wait_for(self._html_event.wait(), timeout)
        except asyncio.TimeoutError:
            return self.world.last_html
        return self.world.last_html


    def clear_buylist(self) -> None:
        self.world.last_buylist = None
        self._buy_event.clear()

    async def wait_buylist(self, timeout: float = 5.0):
        try:
            await asyncio.wait_for(self._buy_event.wait(), timeout=timeout)
        except asyncio.TimeoutError:
            return self.world.last_buylist
        return self.world.last_buylist

    async def buy_items(self, list_id: int, items: list[tuple[int, int]]) -> None:
        w = PacketWriter().c(op.C_REQUEST_BUY_ITEM).d(int(list_id)).d(len(items))
        for item_id, count in items:
            w.d(int(item_id)).d(int(count))
        await self._send(w.to_bytes())

    def clear_sell_list(self) -> None:
        self.world.last_sell_list = None
        self._sell_event.clear()

    async def wait_sell_list(self, timeout: float = 5.0) -> ShopSellList | None:
        try:
            await asyncio.wait_for(self._sell_event.wait(), timeout=timeout)
        except TimeoutError:
            return None
        return self.world.last_sell_list

    async def sell_items(self, list_id: int, items: list[tuple[int, int, int]]) -> None:
        # aCis RequestSellItem.readImpl: listId, length, (objectId, itemId, count).
        w = PacketWriter().c(op.C_REQUEST_SELL_ITEM).d(list_id).d(len(items))
        for object_id, item_id, count in items:
            w.d(object_id).d(item_id).d(count)
        await self._send(w.to_bytes())

    def clear_warehouse_list(self) -> None:
        self._warehouse_list = None
        self._warehouse_event.clear()

    async def wait_warehouse_list(self, timeout: float = 5.0) -> WarehouseList | None:
        try:
            await asyncio.wait_for(self._warehouse_event.wait(), timeout)
        except asyncio.TimeoutError:
            return None
        return self._warehouse_list

    async def warehouse_transfer(self, deposit: bool, items: list[tuple[int, int]]) -> None:
        if not items or any(not 0 < oid < 1 << 31 or not 0 < count < 1 << 31 for oid, count in items):
            raise ValueError("Invalid warehouse transfer items")
        opcode = op.C_WAREHOUSE_DEPOSIT if deposit else op.C_WAREHOUSE_WITHDRAW
        writer = PacketWriter().c(opcode).d(len(items))
        for object_id, count in items:
            writer.d(object_id).d(count)
        await self._send(writer.to_bytes())

    async def request_recipe_book(self, dwarven: bool, timeout: float = 4.0) -> frozenset[int] | None:
        event = self._recipe_book_events[dwarven]
        event.clear()
        await self._send(PacketWriter().c(op.C_REQUEST_RECIPE_BOOK).d(0 if dwarven else 1).to_bytes())
        try:
            await asyncio.wait_for(event.wait(), timeout)
        except asyncio.TimeoutError:
            return None
        return self._recipe_books[dwarven]

    async def make_recipe(self, recipe_id: int) -> None:
        if not 0 < recipe_id < 1 << 31:
            raise ValueError("Invalid recipe ID")
        await self._send(PacketWriter().c(op.C_REQUEST_RECIPE_MAKE_SELF).d(recipe_id).to_bytes())

    async def wait_acquire(self, timeout: float = 4.0) -> list[AcquireOffer]:
        try:
            await asyncio.wait_for(self._acquire_event.wait(), timeout)
        except asyncio.TimeoutError:
            return list(self.world.acquire_skills)
        return list(self.world.acquire_skills)

    async def wait_acquire_info(self, timeout: float = 2.0) -> AcquireInfo | None:
        try:
            await asyncio.wait_for(self._acquire_info_event.wait(), timeout)
        except asyncio.TimeoutError:
            return self.world.acquire_info
        return self.world.acquire_info

    async def close(self) -> None:
        self._running = False
        if self._writer is not None:
            try:
                await self._send(PacketWriter().c(op.C_LOGOUT).to_bytes())
            except Exception:
                pass
            self._writer.close()
            try:
                await self._writer.wait_closed()
            except Exception:
                pass
            self._writer = None

    def _handle_version_check(self, body: bytes) -> None:
        r = PacketReader(body)
        if r.c() != op.S_VERSION_CHECK:
            raise ConnectionError("expected VersionCheck")
        ok = r.c()
        if ok != 1:
            raise ConnectionError(f"protocol rejected, flag={ok}")
        key8 = r.raw(8)
        use_cipher = r.d() if r.remaining() >= 4 else 1
        key = compose_key(key8)
        self.crypt.set_key(key, enable=bool(use_cipher))
        LOGGER.info("version_ok", extra={"cipher": bool(use_cipher), "protocol": self.protocol})

    async def _recv_loop(self) -> None:
        assert self._reader is not None
        try:
            while self._running:
                cipher = await read_packet(self._reader)
                buf = bytearray(cipher)
                self.crypt.decrypt(buf)
                if not buf:
                    continue
                opcode = buf[0]
                sequence = self._teleport_sequence
                self._dispatch(opcode, bytes(buf))
                if self._teleport_sequence != sequence:
                    await self.appearing()
                for fn in self._listeners:
                    try:
                        result = fn(opcode, bytes(buf))
                        if asyncio.iscoroutine(result):
                            await result
                    except Exception:
                        LOGGER.exception("listener_error", extra={"opcode": opcode})
        except asyncio.IncompleteReadError:
            LOGGER.info("disconnected")
        except Exception:
            LOGGER.exception("recv_loop_failed")
        finally:
            self._running = False

    def _dispatch(self, opcode: int, data: bytes) -> None:
        if self.profile.character_template_request and opcode == op.S_NEW_CHARACTER:
            self._template_event.set()
            return
        r = PacketReader(data, 1)
        handlers = {
            op.S_CHAR_SELECT_INFO: self._on_char_select,
            op.S_CHAR_CREATE_OK: self._on_create_ok,
            op.S_CHAR_CREATE_FAIL: self._on_create_fail,
            op.S_CHAR_SELECTED: self._on_char_selected,
            op.S_USER_INFO: self._on_user_info,
            op.S_NPC_INFO: self._on_npc_info,
            op.S_CHAR_INFO: self._on_char_info,
            op.S_DROP_ITEM: self._on_drop_item,
            op.S_SPAWN_ITEM: self._on_spawn_item,
            op.S_STATUS_UPDATE: self._on_status,
            op.S_DIE: self._on_die,
            op.S_REVIVE: self._on_revive,
            op.S_DELETE_OBJECT: self._on_delete,
            op.S_MOVE_TO_LOCATION: self._on_move,
            op.S_SKILL_LIST: self._on_skill_list,
            op.S_ITEM_LIST: self._on_item_list,
            op.S_INVENTORY_UPDATE: self._on_inventory_update,
            op.S_NPC_HTML: self._on_npc_html,
            op.S_BUY_LIST: self._on_buy_list,
            op.S_SELL_LIST: self._on_sell_list,
            op.S_WAREHOUSE_DEPOSIT_LIST: lambda reader: self._on_warehouse_list(reader, deposit=True),
            op.S_WAREHOUSE_WITHDRAW_LIST: lambda reader: self._on_warehouse_list(reader, deposit=False),
            op.S_RECIPE_BOOK: self._on_recipe_book,
            op.S_PET_INFO: self._on_pet_info,
            op.S_PET_STATUS_UPDATE: self._on_pet_status,
            op.S_PET_DELETE: self._on_pet_delete,
            op.S_PET_ITEM_LIST: lambda reader: self._on_pet_items(reader, update=False),
            op.S_PET_INVENTORY_UPDATE: lambda reader: self._on_pet_items(reader, update=True),
            op.S_ACQUIRE_SKILL_LIST: self._on_acquire_list,
            op.S_ACQUIRE_SKILL_INFO: self._on_acquire_info,
            op.S_TELEPORT: self._on_teleport,
            op.S_ASK_JOIN_PARTY: self._on_ask_join_party,
            op.S_JOIN_PARTY: self._on_join_party,
            op.S_PARTY_WINDOW_ALL: self._on_party_all,
            op.S_PARTY_WINDOW_ADD: self._on_party_add,
            op.S_PARTY_WINDOW_UPDATE: self._on_party_update,
            op.S_PARTY_WINDOW_DELETE: self._on_party_delete,
            op.S_PARTY_WINDOW_DELETE_ALL: self._on_party_delete_all,
            op.S_CREATURE_SAY: self._on_say,
            op.S_TARGET_SELECTED: self._on_target_selected,
            op.S_TARGET_UNSELECTED: self._on_target_unselected,
            op.S_ATTACK: self._on_attack,
            op.S_MAGIC_SKILL_USE: self._on_magic_skill_use,
            op.S_ABNORMAL_STATUS: self._on_abnormal,
            op.S_PARTY_SPELLED: self._on_party_spelled,
            op.S_RELATION_CHANGED: self._on_relation_changed,
            op.S_MOVE_TO_PAWN: self._on_move_to_pawn,
            op.S_MY_TARGET_SELECTED: self._on_my_target_selected,
            op.S_ACTION_FAIL: self._on_action_fail,
            op.S_AUTO_ATTACK_START: self._on_auto_attack_start,
            op.S_AUTO_ATTACK_STOP: self._on_auto_attack_stop,
            op.S_SYSTEM_MESSAGE: self._on_system_message,
            op.S_QUEST_LIST: self._on_quest_list,
        }
        fn = handlers.get(opcode)
        if fn:
            was_dead = self.world.me.is_dead
            try:
                fn(r)
            except Exception:
                LOGGER.exception("parse_failed", extra={"opcode": f"0x{opcode:02x}", "size": len(data)})
                return
            if opcode in {op.S_USER_INFO, op.S_STATUS_UPDATE, op.S_DIE, op.S_REVIVE}:
                if not was_dead and self.world.me.is_dead:
                    self.world.event_bus.emit(EventKind.DEATH, object_id=self.world.me.object_id)
                self._publish_low_hp()
            self.world.poll_combat_event()

    def _publish_low_hp(self) -> None:
        me = self.world.me
        percent = self.world.hp_percent()
        low = not me.is_dead and 0 < percent <= self._low_hp_percent
        if low != self._low_hp:
            self._low_hp = low
            if low:
                self.world.event_bus.emit(EventKind.HP_LOW, hp=me.hp, hp_percent=percent)

    def _on_char_select(self, r: PacketReader) -> None:
        size = r.d()
        slots: list[CharSlot] = []
        for i in range(size):
            name = r.s()
            char_id = r.d()
            r.s()  # login
            r.d()  # session
            r.d()  # clan
            r.d()  # builder
            r.d()  # sex
            r.d()  # race
            class_id = r.d()
            r.d()  # active
            x, y, z = r.d(), r.d(), r.d()
            hp, mp = r.f(), r.f()
            r.d()  # sp
            r.q()  # exp
            level = r.d()
            r.d(); r.d(); r.d()  # karma, pk, pvp
            for _ in range(7):
                r.d()
            for _ in range(17):
                r.d()  # paperdoll object ids
            for _ in range(17):
                r.d()  # paperdoll item ids
            r.d(); r.d(); r.d()  # hair style/color/face
            r.f(); r.f()  # max hp/mp
            r.d()  # delete timer
            r.d()  # class id
            r.d()  # active slot flag
            r.c()  # enchant
            r.d()  # augmentation
            slots.append(CharSlot(i, name, char_id, level, class_id, hp, mp, x, y, z))
        self.world.chars = slots
        self._char_list_event.set()
        LOGGER.info("char_list", extra={"count": len(slots), "names": ",".join(s.name for s in slots)})

    def _on_create_ok(self, r: PacketReader) -> None:
        self.world.char_create_ok = True
        self._create_event.set()
        if not self.profile.selection_before_create_ok:
            self._char_list_event.clear()
        LOGGER.info("char_create_ok")

    def _on_create_fail(self, r: PacketReader) -> None:
        reason = r.d() if r.remaining() >= 4 else -1
        self.world.char_create_ok = False
        self.world.char_create_fail = reason
        self._create_event.set()
        LOGGER.warning("char_create_fail", extra={"reason": reason})

    def _on_char_selected(self, r: PacketReader) -> None:
        name = r.s()
        oid = r.d()
        self.world.me.object_id = oid
        self.world.me.name = name
        self._char_selected_event.set()
        LOGGER.info("char_selected", extra={"char": name, "oid": oid})

    def _on_user_info(self, r: PacketReader) -> None:
        x, y, z = r.d(), r.d(), r.d()
        heading = r.d()
        oid = r.d()
        name = r.s()
        r.d()  # race
        r.d()  # sex
        class_id = r.d()
        level = r.d()
        exp = r.q()
        me = self.world.me
        previous_experience = self.world.exp, self.world.experience_revision
        old_level = int(me.level or 0)
        # уровень и опыт применяем сразу, даже если хвост пакета не дочитается
        me.level = int(level)
        self.world.exp = int(exp)
        self.world.experience_revision += 1
        if me.level != old_level or not self._level_seen:
            if old_level and me.level > old_level:
                LOGGER.info("userinfo_level", extra={"from": old_level, "to": me.level, "exp": int(exp)})
                self._userinfo_level_at = time.monotonic()
            self._level_seen = max(self._level_seen, me.level)
        for _ in range(6):
            r.d()  # stats
        max_hp, hp = r.d(), r.d()
        max_mp, mp = r.d(), r.d()
        tail = _read_userinfo_tail(r, class_id=class_id)
        me.object_id = oid
        me.name = name
        me.x, me.y, me.z, me.heading = x, y, z, heading
        me.class_id = class_id
        # Mobius sends the base class in the header and the current class in the tail.
        self.world.on_base_class = self.profile.name == "mobius" and tail.active_class_id == class_id
        me.max_hp, me.hp, me.max_mp, me.mp = max_hp, hp, max_mp, mp
        if tail.sp:
            self.world.sp = tail.sp
        if tail.max_cp or tail.cp:
            me.max_cp, me.cp = tail.max_cp, tail.cp
        if tail.weight is not None:
            self.world.inventory_weight = tail.weight
            self.world.inventory_weight_limit = tail.weight_limit
        if tail.slot_limit is not None:
            self.world.inventory_slot_limit = tail.slot_limit
        if tail.equipped_oids is not None:
            self.world.equipped_oids = tail.equipped_oids
        if tail.right_hand_item_id is not None:
            self.world.right_hand_item_id = tail.right_hand_item_id
        if tail.pvp_flag is not None:
            me.pvp_flag = tail.pvp_flag
        if tail.karma is not None:
            me.karma = tail.karma
        if tail.run_speed:
            me.run_speed = tail.run_speed
        me.is_npc = False
        # UserInfo после респауна приходит с HP>0 — снимаем флаг смерти
        if self.world.entered and max_hp > 0 and hp <= 0 and not me.is_dead:
            self.world.record_death_experience(*previous_experience)
        me.is_dead = bool(hp <= 0)
        self.world.entered = True
        self._entered_event.set()

    def _on_npc_info(self, r: PacketReader) -> None:
        oid = r.d()
        template = r.d()
        # aCis пишет idTemplate + 1_000_000
        if template >= 1_000_000:
            template -= 1_000_000
        attackable = r.d() == 1
        x, y, z = r.d(), r.d(), r.d()
        heading = r.d()
        # skip speeds until name
        r.d()  # 0
        for _ in range(10):
            r.d()
        r.f(); r.f(); r.f(); r.f()
        r.d(); r.d(); r.d()
        r.c(); r.c(); r.c()
        dead = r.c() != 0
        r.c()
        name = r.s()
        level = 0
        try:
            if self.profile.name == "mobius":
                from l2bot.data.mobius import npc_level
            else:
                from l2bot.data.levels import npc_level
            level = int(npc_level(template) or 0)
        except Exception:
            level = 0
        npc = Actor(
            object_id=oid,
            name=name,
            x=x,
            y=y,
            z=z,
            heading=heading,
            is_npc=True,
            is_attackable=attackable,
            is_dead=bool(dead),
            npc_id=template,
            level=level,
        )
        self.world.upsert_npc(npc)

    def _on_char_info(self, r: PacketReader) -> None:
        x, y, z = r.d(), r.d(), r.d()
        r.d()  # vehicle
        oid = r.d()
        name = r.s()
        actor = self.world.players.get(oid)
        if actor is None or actor.name != name:
            actor = Actor(object_id=oid, name=name)
            self.world.players[oid] = actor
        actor.x, actor.y, actor.z = x, y, z
        if r.remaining() >= 116:
            r.raw(108)  # base class, paperdoll item IDs and augmentation
            actor.pvp_flag, actor.karma = r.d(), r.d()
        self.world.sync_actor_position(oid, x, y, z)
        if oid in self.world.party:
            self.world.party[oid].name = name or self.world.party[oid].name

    def _on_relation_changed(self, r: PacketReader) -> None:
        if r.remaining() < 20:
            return
        oid = r.d()
        r.raw(8)  # relation and auto-attackable flag
        karma, pvp_flag = r.d(), r.d()
        actor = self.world.me if oid == self.world.me.object_id else self.world.players.get(oid)
        if actor is not None:
            actor.karma, actor.pvp_flag = karma, pvp_flag

    def _on_drop_item(self, r: PacketReader) -> None:
        r.d()  # dropper
        oid = r.d()
        item_id = r.d()
        x, y, z = r.d(), r.d(), r.d()
        r.d()  # stackable
        count = r.d()
        self.world.upsert_item(GroundItem(oid, item_id, x, y, z, count))
        LOGGER.info("drop", extra={"oid": oid, "item_id": item_id, "count": count, "x": x, "y": y, "z": z})

    def _on_spawn_item(self, r: PacketReader) -> None:
        oid = r.d()
        item_id = r.d()
        x, y, z = r.d(), r.d(), r.d()
        r.d()
        count = r.d()
        self.world.upsert_item(GroundItem(oid, item_id, x, y, z, count))

    def _on_status(self, r: PacketReader) -> None:
        oid = r.d()
        n = r.d()
        for _ in range(n):
            attr, value = r.d(), r.d()
            old_level = int(self.world.me.level or 0) if oid == self.world.me.object_id else 0
            self.world.apply_status(oid, attr, value)
            if oid == self.world.me.object_id and attr == 1 and int(value) != old_level:
                LOGGER.info("status_level", extra={"from": old_level, "to": int(value)})
                if int(value) > old_level:
                    self._userinfo_level_at = time.monotonic()
                self._level_seen = max(self._level_seen, int(value))
            if oid == self.world.me.object_id and attr == 2:
                from l2bot.data.levels import sync_level_from_exp
                if sync_level_from_exp(self.world) and int(self.world.me.level or 0) > old_level:
                    LOGGER.info("exp_level_sync", extra={"to": self.world.me.level, "exp": int(value)})
                    self._userinfo_level_at = time.monotonic()
                    self._level_seen = max(self._level_seen, int(self.world.me.level or 0))

    def _on_die(self, r: PacketReader) -> None:
        if r.remaining() < 4:
            return
        oid = r.d()
        sweepable = False
        allowed: frozenset[RestartPoint] | None = None
        if r.remaining() >= 20:
            allowed = frozenset(point for point in RestartPoint if r.d() == 1)
            r.d()  # siege flag
            sweepable = r.d() == 1
        self.world.mark_dead(oid, sweepable=sweepable)
        if oid in self.world.confirmed_spoil:
            LOGGER.info("spoiled_npc_died", extra={"oid": oid, "sweepable": sweepable})
        if oid == self.world.me.object_id:
            if allowed:
                self.world.restart_points = allowed
            LOGGER.info("player_died", extra={"oid": oid, "xyz": f"{self.world.me.x},{self.world.me.y},{self.world.me.z}",
                                              **self.death_report()})
        else:
            LOGGER.info("mob_died", extra={"oid": oid, "kills": self.world.kills})

    def _record_damage(self, r: PacketReader) -> None:
        try:
            params = []
            for _ in range(min(r.d(), 8)):
                kind = r.d()
                if kind == 0:
                    params.append(r.s())
                elif kind == 4:
                    params.append((r.d(), r.d()))
                elif kind == 7:
                    params.append((r.d(), r.d(), r.d()))
                else:
                    value = r.d()
                    params.append(("npc", value - 1_000_000) if kind == 2 else value)
        except Exception:
            return
        if len(params) < 2 or not isinstance(params[1], int):
            return
        source = params[0]
        label = f"npc:{source[1]}" if isinstance(source, tuple) else str(source)
        self.world.damage_log.append((time.monotonic(), label, int(params[1]), int(self.world.me.hp or 0)))

    def death_report(self, window: float = 20.0) -> dict:
        """Кто бил бота перед смертью: убийца, урон по источникам, число ударов (для логов и чата)."""
        now = time.monotonic()
        recent = [entry for entry in self.world.damage_log if now - entry[0] <= window]
        by_source: dict[str, int] = {}
        for _, label, dmg, _ in recent:
            by_source[label] = by_source.get(label, 0) + dmg
        aggressors = sorted({_tid(mob.npc_id) for oid in self.world.last_aggressors
                             if (mob := self.world.npcs.get(oid)) is not None})
        return {
            "killer": recent[-1][1] if recent else "",
            "damage": by_source,
            "hits": len(recent),
            "seconds": round(now - recent[0][0], 1) if recent else 0.0,
            "aggressors": aggressors,
        }

    def _on_revive(self, r: PacketReader) -> None:
        self.world.mark_revived(r.d())

    def _on_delete(self, r: PacketReader) -> None:
        oid = r.d()
        # Не считаем pickup, если это труп моба; pickup только если объект был предметом.
        was_item = oid in self.world.items
        self.world.remove(oid)
        if was_item:
            LOGGER.info("picked_up", extra={"oid": oid, "pickups": self.world.pickups})

    def _on_move(self, r: PacketReader) -> None:
        oid = r.d()
        dx, dy, dz = r.d(), r.d(), r.d()
        cx, cy, cz = r.d(), r.d(), r.d()
        if oid == self.world.me.object_id:
            # Текущая точка — начало; дальше интерполируем до цели по скорости.
            self.world.me.x, self.world.me.y, self.world.me.z = cx, cy, cz
            if self._snap_handle is not None:
                self._snap_handle.cancel()
                self._snap_handle = None
            self._move_from = (cx, cy, cz)
            self._move_to = (dx, dy, dz)
            self._move_t0 = time.monotonic()
            self._arm_move_interp()
        else:
            if actor := self.world.players.get(oid):
                length = math.hypot(dx - cx, dy - cy)
                if length:
                    actor.movement_direction = ((dx - cx) / length, (dy - cy) / length)
            self.world.sync_actor_position(oid, dx, dy, dz)

    def _arm_move_interp(self) -> None:
        loop = asyncio.get_event_loop()
        self._snap_handle = loop.call_later(0.15, self._interp_me)

    def _interp_me(self) -> None:
        self._snap_handle = None
        if self.world.last_teleport and (time.time() - float(getattr(self.world, "teleport_at", 0) or 0)) < 3.0:
            self._move_to = None
            return
        src = getattr(self, "_move_from", None)
        dst = getattr(self, "_move_to", None)
        if not src or not dst:
            return
        dist = math.hypot(dst[0] - src[0], dst[1] - src[1])
        speed = float(getattr(self.world.me, "run_speed", 0) or 110)
        if dist < 1:
            prev_z = self.world.me.z
            self.world.me.x, self.world.me.y, self.world.me.z = dst
            if self.terrain is not None:
                self.world.me.z = self._floor_z(dst[0], dst[1], prev_z, dst[2])
            self._move_to = None
            return
        k = min(1.0, (time.monotonic() - float(self._move_t0)) * speed / dist)
        prev_z = self.world.me.z
        self.world.me.x = int(src[0] + (dst[0] - src[0]) * k)
        self.world.me.y = int(src[1] + (dst[1] - src[1]) * k)
        self.world.me.z = int(src[2] + (dst[2] - src[2]) * k)
        if self.terrain is not None:
            self.world.me.z = self._floor_z(self.world.me.x, self.world.me.y, prev_z, self.world.me.z)
        if k < 1.0:
            self._arm_move_interp()
        else:
            self._move_to = None

    def _floor_z(self, x: int, y: int, prev_z: int, guess_z: int) -> int:
        """Высота пола под ботом: слой геодаты, ближайший к прошлой высоте.

        aCis сверяет позицию клиента только по XY (ValidatePosition), а интерполяция к z цели уводила
        высоту: в подземной Деревне Тёмных Эльфов бот «считал» себя на -3409 при полу -4568, и путь
        строился с поверхности (круг 4).
        """
        from l2bot.geo.conv import geo_xy

        try:
            cell = self.terrain.cell(*geo_xy(x, y), prev_z)
        except Exception:  # noqa: BLE001 — геодата необязательна
            return guess_z
        if cell is None or abs(cell.height - prev_z) > 600:
            return guess_z
        return int(cell.height)

    def _snap_me(self, x: int, y: int, z: int) -> None:
        self._snap_handle = None
        if self.world.last_teleport and (time.time() - float(getattr(self.world, "teleport_at", 0) or 0)) < 3.0:
            return
        self.world.me.x, self.world.me.y, self.world.me.z = x, y, z
        self._move_to = None

    def _on_skill_list(self, r: PacketReader) -> None:
        count = r.d()
        self.world.skills.clear()
        for _ in range(count):
            passive = r.d() == 1
            level = r.d()
            skill_id = r.d()
            disabled = r.c() == 1 if r.remaining() else False
            self.world.skills[skill_id] = SkillKnown(skill_id, level, passive, disabled)
        LOGGER.info("skill_list", extra={"count": count, "ids": ",".join(str(s) for s in self.world.skills)})

    def _on_teleport(self, r: PacketReader) -> None:
        oid = r.d()
        x, y, z = r.d(), r.d(), r.d()
        if oid == self.world.me.object_id or self.world.me.object_id == 0:
            self.world.me.x, self.world.me.y, self.world.me.z = x, y, z
            self.world.last_teleport = (x, y, z)
            self.world.teleport_at = time.time()
            self.world.clear_region()
            self.world.attack_stance.pop(oid, None)
            self.world.last_combat_at.pop(oid, None)
            self.world.last_aggressors.clear()
            if self._snap_handle is not None:
                self._snap_handle.cancel()
                self._snap_handle = None
            self._teleport_sequence += 1
            self._teleport_event.set()
            LOGGER.info("teleport", extra={"x": x, "y": y, "z": z})

    async def _send_raw(self, body: bytes) -> None:
        assert self._writer is not None
        self._writer.write(frame(body))
        await self._writer.drain()

    async def _send(self, body: bytes) -> None:
        assert self._writer is not None
        if body:
            self._sent_tail.append((round(time.monotonic(), 2), body[0]))
        buf = bytearray(body)
        self.crypt.encrypt(buf)
        self._writer.write(frame(bytes(buf)))
        await self._writer.drain()

    def _read_party_member(self, r: PacketReader) -> PartyMember:
        oid = r.d()
        name = r.s()
        cp, max_cp = r.d(), r.d()
        hp, max_hp = r.d(), r.d()
        mp, max_mp = r.d(), r.d()
        level, class_id = r.d(), r.d()
        r.d()
        r.d()
        return PartyMember(
            object_id=oid, name=name, cp=cp, max_cp=max_cp,
            hp=hp, max_hp=max_hp, mp=mp, max_mp=max_mp,
            level=level, class_id=class_id,
        )

    def _on_ask_join_party(self, r: PacketReader) -> None:
        name = r.s()
        loot = r.d() if r.remaining() >= 4 else 0
        self.world.pending_invite_from = name
        self.world.pending_invite_revision += 1
        self.world.party_loot = loot
        self._invite_event.set()
        LOGGER.info("party_invite", extra={"from": name, "loot": loot})

    def _on_join_party(self, r: PacketReader) -> None:
        response = r.d() if r.remaining() >= 4 else 0
        LOGGER.info("join_party_result", extra={"response": response})

    def _on_party_all(self, r: PacketReader) -> None:
        leader = r.d()
        loot = r.d()
        count = r.d()
        self.world.party.clear()
        if self.world.party_leader_id != leader:
            self.world.set_leader_target(0)
        self.world.party_leader_id = leader
        self.world.party_loot = loot
        self.world.in_party = True
        for _ in range(max(0, count)):
            if r.remaining() < 8:
                break
            self.world.upsert_party_member(self._read_party_member(r))
        self.world.discard_party_effects(self.world.party_effects.keys() - self.world.party.keys())
        self._party_event.set()
        LOGGER.info(
            "party_window_all",
            extra={"leader": leader, "members": ",".join(m.name for m in self.world.party.values())},
        )

    def _on_party_add(self, r: PacketReader) -> None:
        leader = r.d()
        loot = r.d()
        if self.world.party_leader_id != leader:
            self.world.set_leader_target(0)
        self.world.party_leader_id = leader
        self.world.party_loot = loot
        self.world.in_party = True
        self.world.upsert_party_member(self._read_party_member(r))
        self._party_event.set()
        LOGGER.info("party_add", extra={"leader": leader, "members": list(self.world.party)})

    def _on_party_update(self, r: PacketReader) -> None:
        oid = r.d()
        name = r.s()
        cp, max_cp = r.d(), r.d()
        hp, max_hp = r.d(), r.d()
        mp, max_mp = r.d(), r.d()
        level = r.d() if r.remaining() >= 4 else 0
        class_id = r.d() if r.remaining() >= 4 else 0
        member = self.world.party.get(oid) or PartyMember(object_id=oid, name=name)
        member.name = name or member.name
        member.cp, member.max_cp = cp, max_cp
        member.hp, member.max_hp = hp, max_hp
        member.mp, member.max_mp = mp, max_mp
        if level:
            member.level = level
        if class_id:
            member.class_id = class_id
        self.world.upsert_party_member(member)

    def _on_party_delete(self, r: PacketReader) -> None:
        oid = r.d()
        self.world.party.pop(oid, None)
        self.world.discard_party_effects((oid,))
        if oid == self.world.party_leader_id:
            self.world.clear_party()
        LOGGER.info("party_delete", extra={"oid": oid})

    def _on_party_delete_all(self, r: PacketReader) -> None:
        self.world.clear_party()
        LOGGER.info("party_disbanded")

    def _on_say(self, r: PacketReader) -> None:
        oid = r.d()
        say_type = r.d()
        # Обычный чат: name + text. Системный вариант — два DWORD, его пропускаем мягко.
        if r.remaining() < 4:
            return
        # эвристика: если дальше UTF-16 строка
        name = r.s()
        text = r.s() if r.remaining() >= 2 else ""
        line = ChatLine(oid, say_type, name, text)
        self.world.chat.append(line)
        if say_type == op.SAY_PARTY:
            LOGGER.info("party_chat", extra={"who": name, "text": text})

    def _on_target_selected(self, r: PacketReader) -> None:
        oid = r.d()
        target = r.d()
        if oid == self.world.me.object_id:
            self.world.target_id = target
        if oid == self.world.party_leader_id:
            self.world.set_leader_target(target)
            LOGGER.info("leader_target", extra={"target": target})

    def _on_target_unselected(self, r: PacketReader) -> None:
        oid = r.d()
        if oid == self.world.me.object_id:
            self.world.target_id = 0
        if oid == self.world.party_leader_id:
            self.world.set_leader_target(0)

    def _on_attack(self, r: PacketReader) -> None:
        attacker = r.d()
        target = r.d()
        damage = r.d() if r.remaining() >= 5 else 0
        self.world.mark_combat(attacker, stance=True)
        self.world.mark_combat(target)
        if target in {self.world.me.object_id, self.world.party_leader_id} or target in self.world.party:
            self.world.last_aggressors[attacker] = time.time()
            if damage > 0 and attacker in self.world.players and attacker not in self.world.party:
                self.world.player_hits[attacker] = time.time()
        if attacker == self.world.party_leader_id:
            self.world.set_leader_target(target)
            LOGGER.info("leader_attack", extra={"target": target})
        if attacker == self.world.me.object_id and damage > 0:
            npc = self.world.npcs.get(target)
            if npc and npc.is_attackable and not npc.is_dead:
                self.world.own_npc_hits.add(target)

    def _on_auto_attack_start(self, r: PacketReader) -> None:
        oid = r.d() if r.remaining() >= 4 else 0
        self.world.mark_combat(oid, stance=True)

    def _on_auto_attack_stop(self, r: PacketReader) -> None:
        oid = r.d() if r.remaining() >= 4 else 0
        self.world.mark_combat(oid, stance=False)

    def _on_magic_skill_use(self, r: PacketReader) -> None:
        caster = r.d()
        target = r.d()
        skill_id = r.d()
        level = r.d() if r.remaining() >= 4 else 1
        hit_time_ms = reuse_ms = 0
        if r.remaining() >= 8:
            hit_time_ms, reuse_ms = r.d(), r.d()
        LOGGER.info("skill_cast", extra={
            "caster": caster, "target": target, "skill": skill_id,
            "hit_ms": hit_time_ms, "reuse_ms": reuse_ms,
        })
        self.world.record_cast(caster, target, skill_id, hit_time_ms=hit_time_ms, reuse_ms=reuse_ms)
        if caster == self.world.me.object_id:
            self.world.following_oid = 0
        if not target or target == caster:
            return
        party = {self.world.me.object_id, self.world.party_leader_id, *self.world.party}
        if self.world.in_party and caster in party and target in party:
            stats = skill_combat_stats(skill_id, max(level, 1))
            if stats is not None and stats.skill_type in PARTY_SUPPORT_TYPES and not stats.is_debuff:
                return
        self.world.mark_combat(caster, stance=True)
        self.world.mark_combat(target)
        if target in party:
            self.world.last_aggressors[caster] = time.time()
        if caster == self.world.party_leader_id and target not in party:
            self.world.set_leader_target(target)

    def _on_abnormal(self, r: PacketReader) -> None:
        if r.remaining() < 2:
            return
        count = r.h()
        if r.remaining() >= 10 * count:
            self.world.replace_self_effects({r.d(): (r.h(), r.d()) for _ in range(count)})

    def _on_party_spelled(self, r: PacketReader) -> None:
        if r.remaining() < 12:
            return
        actor_type, oid, count = r.d(), r.d(), r.d()
        if actor_type == 0 and count >= 0 and r.remaining() >= 10 * count:
            self.world.replace_party_effects(oid, {r.d(): (r.h(), r.d()) for _ in range(count)})

    def _on_move_to_pawn(self, r: PacketReader) -> None:
        oid = r.d()
        target = r.d()
        distance = r.d() if r.remaining() >= 4 else 0
        x = r.d() if r.remaining() >= 4 else self.world.me.x
        y = r.d() if r.remaining() >= 4 else self.world.me.y
        z = r.d() if r.remaining() >= 4 else self.world.me.z
        if oid == self.world.me.object_id:
            self.world.following_oid = target
            # Отложенный шаг старого маршрута больше не относится к позиции из MoveToPawn.
            if self._snap_handle is not None:
                self._snap_handle.cancel()
                self._snap_handle = None
            self._move_to = None
            # x,y,z в пакете — текущая позиция существа на сервере, не точка остановки.
            from l2bot.ai.approach import apply_move_to_pawn_coords
            self.world.me.x, self.world.me.y, self.world.me.z = apply_move_to_pawn_coords(x, y, z)
            LOGGER.info("move_to_pawn", extra={"target": target, "dist": distance, "at": f"{x},{y},{z}"})

    def _on_my_target_selected(self, r: PacketReader) -> None:
        # Пакет себе: Action на цель подтверждается так, а не TargetSelected (тот уходит окружающим).
        oid = r.d()
        color = r.h() if r.remaining() >= 2 else 0
        if color >= 32768:
            color -= 65536
        self.world.target_id = oid
        npc = self.world.npcs.get(oid)
        if npc is not None and self.world.me.level:
            npc.level = self.world.me.level - color
        LOGGER.info("my_target", extra={"target": oid, "level": npc.level if npc else 0})

    def _on_action_fail(self, r: PacketReader) -> None:
        now = time.monotonic()
        # для разбора: какие пакеты ушли за последние 1.5 с перед отказом
        recent = [f"{op_:02X}@{now - at:.1f}" for at, op_ in self._sent_tail if now - at <= 1.5]
        last = self._sent_tail[-1] if self._sent_tail else None
        if last is not None and last[1] == op.C_MOVE and now - last[0] <= 1.0:
            # aCis v8 отвечает ActionFailed на каждый MoveBackwardToLocation, хотя персонаж идёт
            # (проверено пробой: одиночный Move без других пакетов → ActionFailed, координаты меняются).
            # Это не отказ действия — не путаем его с неудачным подбором/кастом.
            self.world.last_move_ack = time.time()
            LOGGER.debug("action_failed_move_ack", extra={"after": ",".join(recent)})
            return
        self.world.last_action_fail = time.time()
        LOGGER.info("action_failed", extra={"after": ",".join(recent)})


    def _read_item_body(self, r: PacketReader, *, extended: bool) -> tuple[InventoryItem, bool]:
        r.h()  # type1
        oid = r.d()
        item_id = r.d()
        count_n = r.d()
        r.raw(4)  # type2, custom1
        equipped = r.h() == 1
        r.raw(8)  # body part, enchant, custom2
        if extended:
            r.raw(8)  # augmentation, mana
        return InventoryItem(oid, item_id, count_n), equipped

    def _inventory_has_extra_fields(self, r: PacketReader, count: int, state_bytes: int) -> bool | None:
        if r.remaining() == count * (36 + state_bytes):
            return True
        if r.remaining() == count * (28 + state_bytes):
            return False
        return None

    def _on_item_list(self, r: PacketReader) -> None:
        if r.remaining() < 4:
            return
        r.h()  # show window
        count = r.h()
        extended = self._inventory_has_extra_fields(r, count, 0)
        if extended is None:
            return
        inventory: dict[int, InventoryItem] = {}
        equipped_oids = set()
        for _ in range(count):
            item, equipped = self._read_item_body(r, extended=extended)
            inventory[item.object_id] = item
            if equipped:
                equipped_oids.add(item.object_id)
        self.world.replace_inventory(inventory)
        self.world.equipped_oids = frozenset(equipped_oids)
        self._inventory_event.set()

    def _on_inventory_update(self, r: PacketReader) -> None:
        if r.remaining() < 2:
            return
        count = r.h()
        extended = self._inventory_has_extra_fields(r, count, 2)
        if extended is None:
            return
        bus = self.world.event_bus
        before = self.world.item_counts() if bus.has_subscribers(EventKind.ITEM_OBTAINED) else None
        equipped_oids = set(self.world.equipped_oids or ())
        for _ in range(count):
            state = r.h()  # 0 unchanged, 1 added, 2 modified, 3 removed
            item, equipped = self._read_item_body(r, extended=extended)
            if state == 3 or item.count <= 0:
                self.world.remove_inventory(item.object_id)
                equipped_oids.discard(item.object_id)
            else:
                self.world.upsert_inventory(item)
                if equipped:
                    equipped_oids.add(item.object_id)
                else:
                    equipped_oids.discard(item.object_id)
        if self.world.equipped_oids is not None:
            self.world.equipped_oids = frozenset(equipped_oids)
        if before is not None:
            for item_id, count in self.world.item_counts().items():
                if (gained := count - before.get(item_id, 0)) > 0:
                    bus.emit(EventKind.ITEM_OBTAINED, item_id=item_id, count=gained, total=count)

    def _on_buy_list(self, r: PacketReader) -> None:
        if self.profile.name == "mobius" and r.remaining() < 10:
            return
        money = r.d() if r.remaining() >= 4 else 0
        list_id = r.d() if r.remaining() >= 4 else 0
        count = r.h() if r.remaining() >= 2 else 0
        offers: list[BuyOffer] = []
        if self.profile.name == "mobius":
            # Mobius counts listed products before skipping empty limited stock.
            # Accept fewer complete rows, but never a torn row or a longer payload.
            remaining = r.remaining()
            if remaining % 32 or remaining // 32 > count:
                return
            count = remaining // 32
        for _ in range(max(0, count)):
            if r.remaining() < 30:
                break
            r.h()  # type1
            first_id = r.d()
            second_id = r.d()
            # aCis writes the item ID twice; Mobius uses a zero object ID first.
            item_id = second_id if self.profile.name == "mobius" else first_id
            stock = r.d()
            r.h()  # type2
            r.h()
            r.d()  # body part
            r.h(); r.h(); r.h()
            price = r.d() if r.remaining() >= 4 else 0
            offers.append(BuyOffer(item_id=item_id, count=stock, price=price))
        bl = ShopBuyList(list_id=list_id, money=money, items=offers)
        self.world.last_buylist = bl
        self._buy_event.set()
        LOGGER.info("buy_list", extra={"list": list_id, "count": len(offers), "money": money})

    def _on_sell_list(self, r: PacketReader) -> None:
        # aCis SellList.writeImpl: 10 bytes of header, 32 per offer.
        if r.remaining() < 10:
            return
        money, list_id, count = r.d(), r.d(), r.h()
        if r.remaining() != count * 32:
            return
        offers = []
        for _ in range(count):
            r.h()  # type1
            object_id, item_id, quantity = r.d(), r.d(), r.d()
            r.raw(14)  # type2, custom1, body part, enchant, custom2, reserved
            price = r.d()
            offers.append(SellOffer(object_id, item_id, quantity, price))
        self.world.last_sell_list = ShopSellList(list_id, money, tuple(offers))
        self._sell_event.set()

    def _on_warehouse_list(self, r: PacketReader, *, deposit: bool) -> None:
        if r.remaining() < 8:
            return
        warehouse_type = r.h()
        r.d()  # adena carried by the character
        count = r.h()
        if r.remaining() != count * 40:
            return
        items = []
        for _ in range(count):
            r.h()  # type 1
            object_id, item_id, amount = r.d(), r.d(), r.d()
            r.raw(26)  # type 2, custom types, body part, enchant and augmentation
            if object_id > 0 and item_id > 0 and amount > 0:
                items.append(InventoryItem(object_id, item_id, amount))
        self._warehouse_list = WarehouseList(deposit, warehouse_type, tuple(items))
        self._warehouse_event.set()

    def _on_recipe_book(self, r: PacketReader) -> None:
        if r.remaining() < 12:
            return
        book = r.d()
        r.d()  # max MP
        count = r.d()
        if book not in (0, 1) or count < 0 or r.remaining() != count * 8:
            return
        recipes = set()
        for _ in range(count):
            recipe_id = r.d()
            r.d()  # index in the book
            if recipe_id > 0:
                recipes.add(recipe_id)
        dwarven = book == 0
        self._recipe_books[dwarven] = frozenset(recipes)
        self._recipe_book_events[dwarven].set()

    def _on_pet_info(self, r: PacketReader) -> None:
        if r.remaining() < 125:
            return
        kind, oid, npc_id = r.d(), r.d(), r.d()
        r.d()  # reserved field
        x, y, z = r.d(), r.d(), r.d()
        r.raw(92)  # heading, speeds, dimensions and equipped model
        owner, _, _, dead, _ = r.raw(5)
        name = r.s()
        r.s()  # title
        if r.remaining() < 36 or kind not in (PetKind.SERVITOR, PetKind.PET) or not owner or oid <= 0:
            return
        r.raw(12)  # constant, PvP flag, karma
        fed, max_fed, hp, max_hp, mp, max_mp = (r.d() for _ in range(6))
        previous = self.world.pet
        items = previous.inventory if previous and previous.object_id == oid else {}
        self.world.pet = PetState(
            oid, PetKind(kind), npc_id % 1_000_000, name, x, y, z,
            hp, max_hp, mp, max_mp, fed, max_fed, bool(dead), items,
        )

    def _on_pet_status(self, r: PacketReader) -> None:
        if r.remaining() < 20:
            return
        kind, oid, x, y, z = (r.d() for _ in range(5))
        r.s()  # title
        pet = self.world.pet
        if r.remaining() < 24 or pet is None or pet.object_id != oid or pet.kind != kind:
            return
        pet.x, pet.y, pet.z = x, y, z
        pet.fed, pet.max_fed, pet.hp, pet.max_hp, pet.mp, pet.max_mp = (r.d() for _ in range(6))
        pet.dead = pet.hp <= 0 and pet.max_hp > 0

    def _on_pet_delete(self, r: PacketReader) -> None:
        if r.remaining() < 8:
            return
        kind, oid = r.d(), r.d()
        pet = self.world.pet
        if pet is not None and pet.object_id == oid and pet.kind == kind:
            self.world.pet = None

    def _on_pet_items(self, r: PacketReader, *, update: bool) -> None:
        pet = self.world.pet
        if r.remaining() < 2 or pet is None or pet.kind != PetKind.PET:
            return
        count = r.h()
        if r.remaining() != count * (30 if update else 28):
            return
        if not update:
            pet.inventory.clear()
        for _ in range(count):
            state = r.h() if update else 0
            r.h()  # type 1
            oid, item_id, amount = r.d(), r.d(), r.d()
            r.raw(14)
            if state == 3 or amount <= 0:
                pet.inventory.pop(oid, None)
            elif oid > 0 and item_id > 0:
                pet.inventory[oid] = InventoryItem(oid, item_id, amount)

    def _on_npc_html(self, r: PacketReader) -> None:
        oid = r.d() if r.remaining() >= 4 else 0
        html = r.s() if r.remaining() >= 2 else ""
        self.world.last_html_npc = oid
        self.world.last_html = html
        self._html_event.set()
        LOGGER.info("npc_html", extra={"oid": oid, "size": len(html)})

    def _on_acquire_list(self, r: PacketReader) -> None:
        skill_type = r.d() if r.remaining() >= 4 else 0
        count = r.d() if r.remaining() >= 4 else 0
        offers: list[AcquireOffer] = []
        for _ in range(max(0, count)):
            if r.remaining() < 20:
                break
            skill_id = r.d()
            level = r.d()
            r.d()  # max / required
            sp_cost = r.d()
            r.d()  # unk / mode
            offers.append(AcquireOffer(skill_id, level, sp_cost, skill_type))
        self.world.acquire_skills = offers
        self._acquire_event.set()
        LOGGER.info("acquire_list", extra={"type": skill_type, "count": len(offers)})

    def _on_acquire_info(self, r: PacketReader) -> None:
        if r.remaining() < 16:
            return
        skill_id, level, sp_cost, mode = r.d(), r.d(), r.d(), r.d()
        n = r.d() if r.remaining() >= 4 else 0
        reqs = []
        for _ in range(max(0, n)):
            if r.remaining() < 16:
                break
            reqs.append((r.d(), r.d(), r.d(), r.d()))
        info = AcquireInfo(skill_id, level, sp_cost, mode, reqs)
        self.world.acquire_info = info
        self._acquire_info_event.set()



    def _on_quest_list(self, r: PacketReader) -> None:
        if r.remaining() < 2:
            return
        count = r.h()
        if count < 0 or r.remaining() < 8 * count:
            return
        quests: dict[int, int] = {}
        for _ in range(count):
            qid, flags = r.d(), r.d()
            quests[int(qid)] = int(flags)
        previous = self.world.quests
        self.world.quests = quests
        self.world.quest_updated = time.time()
        self._quest_event.set()
        LOGGER.info("quest_list", extra={"count": len(quests)})
        bus = self.world.event_bus
        if bus.has_subscribers(EventKind.QUEST_COND):
            for qid in sorted(previous.keys() | quests.keys()):
                before = self.world.decode_quest_cond(previous.get(qid, 0))
                after = self.world.quest_cond(qid)
                if before != after:
                    bus.emit(EventKind.QUEST_COND, quest_id=qid, previous=before, cond=after)

    def _on_system_message(self, r: PacketReader) -> None:
        if r.remaining() < 4:
            return
        mid = r.d()
        if mid in (36, 37):  # S1_GAVE_YOU_S2_DMG(2): кто и сколько урона нанёс боту
            self._record_damage(r)
            return
        if mid == op.SM_SPOIL_SUCCESS:
            cast = self.world.last_own_cast
            if cast and cast[0] == self.world.me.object_id and cast[2] == SPOIL_SKILL_ID and cast[1] in self.world.npcs:
                self.world.confirmed_spoil.add(cast[1])
            return
        # 96 = YOU_INCREASED_YOUR_LEVEL («Your level has increased!»)
        if mid != 96:
            return
        # если UserInfo/StatusUpdate уже подняли уровень только что — ничего не дублируем
        last = getattr(self, "_userinfo_level_at", 0.0)
        if last and (time.monotonic() - last) < 1.0:
            LOGGER.info("system_level_up_ack", extra={"level": self.world.me.level})
        else:
            old = int(self.world.me.level or 1)
            self.world.me.level = old + 1
            self._level_seen = max(self._level_seen, self.world.me.level)
            LOGGER.info("system_level_up", extra={"from": old, "to": self.world.me.level})
        self.world.event_bus.emit(EventKind.LEVEL_UP, level=self.world.me.level)


@dataclass
class _UserInfoTail:
    sp: int = 0
    max_cp: int = 0
    cp: int = 0
    weight: int | None = None
    weight_limit: int | None = None
    slot_limit: int | None = None
    equipped_oids: frozenset[int] | None = None
    right_hand_item_id: int | None = None
    pvp_flag: int | None = None
    karma: int | None = None
    run_speed: int | None = None
    active_class_id: int | None = None


def _read_userinfo_tail(r: PacketReader, class_id: int = 0) -> _UserInfoTail:
    """Читает известные поля aCis UserInfo, сохраняя полученные при коротком хвосте."""
    tail = _UserInfoTail()
    if r.remaining() < 4:
        return tail
    tail.sp = r.d()
    if r.remaining() < 8:
        return tail
    weight, weight_limit = r.d(), r.d()
    if weight >= 0 and weight_limit > 0:
        tail.weight, tail.weight_limit = weight, weight_limit
    if r.remaining() < 4 + 17 * 4:
        return tail
    r.d()  # weapon status
    tail.equipped_oids = frozenset(oid for _ in range(17) if (oid := r.d()) > 0)
    try:
        if r.remaining() < 17 * 4:
            return tail
        item_ids = [r.d() for _ in range(17)]
        tail.right_hand_item_id = item_ids[7]  # RHAND in aCis UserInfo
        for _ in range(14):
            r.h()
        r.d()  # augmentation right
        for _ in range(12):
            r.h()
        r.d()  # augmentation left
        for _ in range(4):
            r.h()
        if r.remaining() < 48:
            return tail
        r.raw(40)  # pAtk through mDef, including the repeated pAtkSpd
        tail.pvp_flag, tail.karma = r.d(), r.d()
        if r.remaining() < 80:
            return tail
        speeds = [r.d() for _ in range(8)]  # run/walk/swim speeds (база)
        move_mul = r.f()
        r.f()  # множитель скорости атаки
        if speeds[0] > 0 and 0 < move_mul < 10:
            tail.run_speed = int(speeds[0] * move_mul)
        r.f(); r.f()  # collision
        for _ in range(4):
            r.d()  # hair, color, face, gm
        r.s()  # title
        for _ in range(5):
            r.d()  # clan, crest, ally, ally crest, relation
        r.c(); r.c(); r.c()
        r.d(); r.d()  # pk, pvp
        n = r.h()
        for _ in range(max(0, n)):
            r.h()
        r.c()
        r.d()  # abnormal
        r.c()
        r.d()  # clan privileges
        r.h(); r.h()  # recom
        r.d()  # mount npc
        if r.remaining() < 2:
            return tail
        tail.slot_limit = r.h() or None
        if r.remaining() < 16:
            return tail
        tail.active_class_id = r.d()
        r.d()  # 0
        max_cp, cp = r.d(), r.d()
        # если попали на повторный classId + 0x00 — дочитываем настоящие maxCp/cp
        if class_id and max_cp == class_id and cp == 0 and r.remaining() >= 8:
            max_cp, cp = r.d(), r.d()
        if 0 <= max_cp <= 200000 and cp >= 0:
            tail.max_cp, tail.cp = max_cp, cp
    except (ValueError, IndexError):
        pass
    return tail
