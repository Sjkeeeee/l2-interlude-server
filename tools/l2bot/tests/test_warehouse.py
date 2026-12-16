from unittest.mock import AsyncMock
import unittest

from l2bot.ai.shopper import ShopController, buy_needed
from l2bot.ai.warehouse import warehouse_keepers
from l2bot.config.loader import PartyConfig
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import InventoryItem, WarehouseList
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class WarehouseTests(unittest.IsolatedAsyncioTestCase):
    async def test_box_packets_use_verified_header_record_and_request_layout(self):
        game = GameClient(None)
        prefix = PacketWriter().c(0x41).h(1).d(45000).h(1)
        row = PacketWriter().h(1).d(200).d(1864).d(5).b(bytes(26))
        game._dispatch(0x41, prefix.to_bytes() + row.to_bytes())
        listed = await game.wait_warehouse_list()
        self.assertEqual(listed, WarehouseList(True, 1, (InventoryItem(200, 1864, 5),)))
        game.clear_warehouse_list()
        game._dispatch(0x41, prefix.to_bytes() + row.to_bytes()[:-1])
        self.assertIsNone(await game.wait_warehouse_list(timeout=0.01))
        game._send = AsyncMock()
        await game.warehouse_transfer(True, [(200, 4)])
        await game.warehouse_transfer(False, [(900, 2)])
        self.assertEqual([c.args[0] for c in game._send.await_args_list], [
            PacketWriter().c(0x31).d(1).d(200).d(4).to_bytes(),
            PacketWriter().c(0x32).d(1).d(900).d(2).to_bytes(),
        ])

    @requires_acis_datapack
    async def test_approved_town_mission_deposits_and_withdraws_configured_quantities(self):
        keeper = next(row for row in warehouse_keepers() if row.npc_id == 30005)
        world = make_world(x=keeper.x, y=keeper.y, z=keeper.z)
        client = FakeClient(world)
        npc = client.spawn(90, keeper.npc_id, keeper.x, keeper.y, keeper.z, attackable=False)
        client.put_item(201, 1864, 5)
        client.put_item(202, 1234, 1)
        client.put_item(203, 736, 1)
        commands = (f'<a action="bypass -h npc_{npc.object_id}_DepositP">Deposit</a>'
                    f'<a action="bypass -h npc_{npc.object_id}_WithdrawP">Withdraw</a>')
        client.on_action = lambda oid: client.page(oid, commands)

        async def refresh_inventory():
            client.put_item(203, 736, 2)
            return True

        client.refresh_inventory = AsyncMock(side_effect=refresh_inventory)
        client.clear_warehouse_list = lambda: None
        client.wait_warehouse_list = AsyncMock(side_effect=[
            WarehouseList(True, 1, (InventoryItem(201, 1864, 9), InventoryItem(202, 1234, 1))),
            WarehouseList(False, 1, (InventoryItem(301, 736, 4), InventoryItem(302, 1864, 8))),
        ])

        async def transfer(deposit, pairs):
            if deposit:
                client.put_item(201, 1864, 9 - pairs[0][1])
            else:
                client.put_item(203, 736, pairs[0][1] + world.item_count(736))

        client.warehouse_transfer = AsyncMock(side_effect=transfer)
        cfg = PartyConfig(
            shop_mode="ask", shop_buy_gear=False, shop_target_soe=0, shop_target_hp_potion=0,
            shop_target_mp_potion=0, shop_target_shots=0, warehouse_deposit_ids=[1864, 1234],
            warehouse_withdraw_targets={736: 3},
        )
        shop = ShopController(client, cfg)
        self.assertTrue(shop.wants_ask())
        self.assertFalse(shop.wants_go())
        shop.note_ask()
        shop.accept_yes()
        client.put_item(201, 1864, 9)
        report = await buy_needed(client, shop.mission_plan(), lambda: False)
        self.assertIn("На склад положил", report)
        self.assertIn("Со склада забрал", report)
        self.assertEqual([c.args for c in client.warehouse_transfer.await_args_list], [(True, [(201, 5)]), (False, [(301, 1)])])
        self.assertEqual(world.item_count(1864), 4)
        self.assertEqual(world.item_count(1234), 1)
        self.assertEqual(world.item_count(736), 3)
