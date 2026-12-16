"""Автотесты кодеков пакетов (длина, типы, строки, разбор UserInfo/Init полей)."""

from __future__ import annotations

import asyncio
import os
import struct
import sys
import unittest
from unittest.mock import AsyncMock, patch

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "src"))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from l2bot.protocol import opcodes as op
from l2bot.protocol.buffer import PacketReader, PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.protocol.transport import frame
from sim.acis_fixture import requires_acis_datapack


class TeleportArrivalTests(unittest.IsolatedAsyncioTestCase):
    async def test_server_teleport_is_acknowledged_without_a_waiting_route(self):
        client = GameClient(None)
        client.world.me.object_id = 42
        client._reader = asyncio.StreamReader()
        client._running = True
        client._send = AsyncMock()
        point = (-80054, 154366, -3168)  # Arrival captured in the Q226 run.

        def packet(oid):
            return frame(PacketWriter().c(op.S_TELEPORT).d(oid).d(point[0]).d(point[1]).d(point[2]).to_bytes())

        client._reader.feed_data(packet(99) + packet(42) + packet(42))
        client._reader.feed_eof()
        await client._recv_loop()
        self.assertEqual(client.world.last_teleport, point)
        self.assertEqual(client._send.await_count, 2)
        self.assertTrue(all(args.args == (bytes([op.C_APPEARING]),) for args in client._send.await_args_list))
        await client.appearing()  # A route may also observe the same teleport.
        self.assertEqual(client._send.await_count, 2)


class PartySkillCombatTests(unittest.TestCase):
    @requires_acis_datapack
    def test_heal_and_buff_do_not_block_safe_quest_dialogue_live_q226(self):
        from l2bot.ai.learner import Safety
        from l2bot.world.state import PartyMember

        game = GameClient(None)
        world = game.world
        world.me.object_id = 42
        world.upsert_party_member(PartyMember(43, "Leader"))
        world.party_leader_id = 43

        def cast(caster, target, skill, level):
            packet = (
                PacketWriter().c(op.S_MAGIC_SKILL_USE).d(caster).d(target)
                .d(skill).d(level).d(5741).d(7320).to_bytes()
            )
            game._dispatch(op.S_MAGIC_SKILL_USE, packet)

        cast(42, 43, 1011, 18)  # Heal
        cast(43, 42, 1040, 2)  # Shield
        self.assertIsNone(Safety().reason(game))
        self.assertFalse(world.last_aggressors)
        self.assertIsNotNone(world.find_own_cast(43, 1011, after=0))

        cast(100, 42, 4002, 3)  # Turek Orc Elder attack from the local XML.
        self.assertIn(100, world.last_aggressors)
        self.assertIsNotNone(Safety().reason(game))


class BufferTests(unittest.TestCase):
    def test_roundtrip_types(self) -> None:
        w = PacketWriter()
        w.c(0x04).d(-1).d(123456).q(9999999999).s("ТестБот").s("")
        data = w.to_bytes()
        r = PacketReader(data)
        self.assertEqual(r.c(), 0x04)
        self.assertEqual(r.d(), -1)
        self.assertEqual(r.d(), 123456)
        self.assertEqual(r.q(), 9999999999)
        self.assertEqual(r.s(), "ТестБот")
        self.assertEqual(r.s(), "")

    def test_string_utf16le(self) -> None:
        w = PacketWriter().s("Ab")
        self.assertEqual(w.to_bytes(), b"A\x00b\x00\x00\x00")


class FrameTests(unittest.TestCase):
    def test_frame_includes_header(self) -> None:
        body = b"\x00\x01\x02"
        pkt = frame(body)
        self.assertEqual(int.from_bytes(pkt[:2], "little"), 5)
        self.assertEqual(pkt[2:], body)


class EnterWorldTests(unittest.IsolatedAsyncioTestCase):
    async def test_enter_waits_for_character_selection(self) -> None:
        client = GameClient(None)
        select_sent = asyncio.Event()
        opcodes = []

        async def send(packet: bytes) -> None:
            opcodes.append(packet[0])
            if packet[0] == op.C_GAME_START:
                select_sent.set()
            elif packet[0] == op.C_ENTER_WORLD:
                client._entered_event.set()

        client._send = AsyncMock(side_effect=send)
        with patch("l2bot.protocol.game.asyncio.sleep", new_callable=AsyncMock):
            task = asyncio.create_task(client.select_and_enter(timeout=1))
            try:
                await select_sent.wait()
                self.assertEqual(opcodes, [op.C_GAME_START])
                client._on_char_selected(PacketReader(PacketWriter().s("Hero").d(42).to_bytes()))
                await task
            finally:
                if not task.done():
                    task.cancel()
                    await asyncio.gather(task, return_exceptions=True)
        self.assertEqual(opcodes, [op.C_GAME_START, op.C_ENTER_WORLD, op.C_QUEST_LIST, op.C_EX])
        self.assertEqual(client.world.me.object_id, 42)


class UserInfoParseTests(unittest.TestCase):
    def test_userinfo_publishes_weight_slots_and_equipment(self) -> None:
        from l2bot.protocol.game import GameClient

        header = PacketWriter().d(1).d(2).d(3).d(0).d(4242).s("Hero")
        header.d(0).d(0).d(0).d(5).q(1000)
        header.b(bytes(6 * 4)).d(200).d(150).d(80).d(70)
        prefix = header.to_bytes()
        tail = PacketWriter().d(12).d(300).d(1000).d(0)
        tail.d(55).b(bytes(16 * 4 + 17 * 4))  # paperdoll objects and templates
        tail.b(bytes(14 * 2 + 4 + 12 * 2 + 4 + 4 * 2))
        tail.b(bytes(12 * 4 + 8 * 4 + 4 * 8 + 4 * 4)).s("Oracle")
        tail.b(bytes(5 * 4 + 3 + 2 * 4)).h(0)
        tail.b(bytes(1 + 4 + 1 + 4 + 2 * 2 + 4))
        tail.h(80).d(0).d(0).d(25).d(20)
        client = GameClient(None)
        client._on_user_info(PacketReader(prefix + tail.to_bytes()))
        self.assertEqual(client.world.inventory_weight, 300)
        self.assertEqual(client.world.inventory_weight_limit, 1000)
        self.assertEqual(client.world.inventory_slot_limit, 80)
        self.assertEqual(client.world.equipped_oids, frozenset({55}))
        self.assertEqual((client.world.me.max_cp, client.world.me.cp), (25, 20))
        client._on_user_info(PacketReader(prefix))
        self.assertEqual(client.world.inventory_weight_limit, 1000)

    @requires_acis_datapack
    def test_inventory_delta_updates_weight_after_userinfo(self) -> None:
        from l2bot.data.shops import SOE_ID, item_data
        from l2bot.world.state import InventoryItem, WorldState

        world = WorldState(inventory_weight=300, inventory_weight_limit=1000)
        unit = item_data(SOE_ID).weight
        world.upsert_inventory(InventoryItem(55, SOE_ID, 1))
        self.assertEqual(world.inventory_weight, 300)
        world.upsert_inventory(InventoryItem(55, SOE_ID, 3))
        self.assertEqual(world.inventory_weight, 300 + 2 * unit)
        world.remove_inventory(55)
        self.assertEqual(world.inventory_weight, 300 - unit)

    def test_userinfo_prefix(self) -> None:
        w = PacketWriter()
        w.c(0x04)
        w.d(1).d(2).d(3)  # xyz
        w.d(0)  # heading
        w.d(4242)  # oid
        w.s("Hero")
        w.d(0).d(0).d(0)  # race sex class
        w.d(5)  # level
        w.q(1000)
        for v in (40, 30, 43, 21, 11, 25):
            w.d(v)
        w.d(200).d(150).d(80).d(70)  # maxhp hp maxmp mp
        r = PacketReader(w.to_bytes())
        self.assertEqual(r.c(), 0x04)
        self.assertEqual((r.d(), r.d(), r.d()), (1, 2, 3))
        r.d()
        self.assertEqual(r.d(), 4242)
        self.assertEqual(r.s(), "Hero")
        r.d(); r.d(); r.d()
        self.assertEqual(r.d(), 5)
        r.q()
        for _ in range(6):
            r.d()
        self.assertEqual((r.d(), r.d(), r.d(), r.d()), (200, 150, 80, 70))


class StatusUpdateParseTests(unittest.TestCase):
    def test_only_positive_own_attack_counts_for_quest_assist(self) -> None:
        from l2bot.world.state import Actor

        client = GameClient(None)
        client.world.me.object_id = 1
        client.world.upsert_npc(Actor(10, is_npc=True, is_attackable=True))
        client._dispatch(0x05, struct.pack("<BiiiBiiih", 0x05, 2, 10, 120, 0, 0, 0, 0, 0))
        client._dispatch(0x05, struct.pack("<BiiiBiiih", 0x05, 1, 10, 0, 0, 0, 0, 0, 0))
        self.assertEqual(client.world.own_npc_hits, set())
        client._dispatch(0x05, struct.pack("<BiiiBiiih", 0x05, 1, 10, 120, 0, 0, 0, 0, 0))
        self.assertEqual(client.world.own_npc_hits, {10})
        client._dispatch(0x12, struct.pack("<Bi", 0x12, 10))
        self.assertEqual(client.world.own_npc_hits, set())

    def test_revive_clears_the_flag_only_for_the_named_actor(self) -> None:
        client = GameClient(None)
        world = client.world
        world.me.object_id = 4242
        world.mark_dead(4242)
        world.quests[409] = -2147483645
        client._dispatch(0x07, struct.pack("<Bi", 0x07, 4040))
        self.assertTrue(world.me.is_dead)
        client._dispatch(0x07, struct.pack("<Bi", 0x07, 4242))
        self.assertFalse(world.me.is_dead)
        self.assertIn(409, world.quests)

    def test_attributes(self) -> None:
        w = PacketWriter().c(0x0E).d(10).d(2).d(9).d(50).d(10).d(100)
        r = PacketReader(w.to_bytes())
        self.assertEqual(r.c(), 0x0E)
        self.assertEqual(r.d(), 10)
        n = r.d()
        attrs = {r.d(): r.d() for _ in range(n)}
        self.assertEqual(attrs, {9: 50, 10: 100})


class SalePacketTests(unittest.IsolatedAsyncioTestCase):
    async def test_request_sell_item_uses_the_acis_field_order(self) -> None:
        client = GameClient(None)
        client._send = AsyncMock()

        await client.sell_items(0, [(81, 1864, 7), (82, 1866, 2)])

        client._send.assert_awaited_once_with(struct.pack(
            "<Biiiiiiii", 0x1E, 0, 2, 81, 1864, 7, 82, 1866, 2,
        ))

    async def test_sell_list_decodes_multiple_entries_and_rejects_truncation(self) -> None:
        client = GameClient(None)
        packet = struct.pack("<BiiH", 0x10, 10000, 0, 2)
        packet += struct.pack("<HiiiHHiHHHi", 1, 81, 1864, 7, 1, 0, 0, 0, 0, 0, 50)
        packet += struct.pack("<HiiiHHiHHHi", 1, 82, 1866, 2, 1, 0, 0, 0, 0, 0, 150)

        client._dispatch(packet[0], packet)

        sell_list = await client.wait_sell_list()
        self.assertEqual((sell_list.list_id, sell_list.money), (0, 10000))
        self.assertEqual(
            [(offer.object_id, offer.item_id, offer.count, offer.price) for offer in sell_list.items],
            [(81, 1864, 7, 50), (82, 1866, 2, 150)],
        )
        client.clear_sell_list()
        client._dispatch(packet[0], packet[:-1])
        self.assertIsNone(await client.wait_sell_list(timeout=0))

    async def test_inventory_update_confirms_sale_and_preserves_equipment(self) -> None:
        client = GameClient(None)

        def item(oid, item_id, count, equipped=0):
            return struct.pack("<HiiiHHHiHHii", 0, oid, item_id, count, 0, 0, equipped, 0, 0, 0, 0, 0)

        snapshot = struct.pack("<BHH", 0x1B, 0, 3)
        snapshot += item(80, 57, 10000) + item(81, 1864, 7) + item(82, 58, 1, equipped=1)
        client._dispatch(snapshot[0], snapshot)
        client.world.pending_sale_counts[81] = 7
        update = struct.pack("<BH", 0x27, 2)
        update += struct.pack("<H", 3) + item(81, 1864, 0)
        update += struct.pack("<H", 2) + item(80, 57, 10350)

        client._dispatch(update[0], update)

        self.assertNotIn(81, client.world.inventory)
        self.assertNotIn(81, client.world.pending_sale_counts)
        self.assertEqual(client.world.adena, 10350)
        self.assertEqual(client.world.equipped_oids, frozenset({82}))
        client._dispatch(snapshot[0], snapshot[:-1])
        self.assertEqual(client.world.adena, 10350)


if __name__ == "__main__":
    unittest.main()
