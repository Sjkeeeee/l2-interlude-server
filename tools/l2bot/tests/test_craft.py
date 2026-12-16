from unittest.mock import AsyncMock
import unittest

from l2bot.ai.companion import Companion
from l2bot.ai.craft import craft_item
from l2bot.commands.intents import Intent
from l2bot.commands.nlu import understand
from l2bot.config.loader import PartyConfig
from l2bot.data.recipes import load_recipes
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class CraftTests(unittest.IsolatedAsyncioTestCase):
    async def test_request_and_recipe_book_layouts(self):
        game = GameClient(None)

        async def send(packet):
            if packet[0] == 0xAC:
                kind = int.from_bytes(packet[1:], "little")
                writer = PacketWriter().c(0xD6).d(kind).d(200).d(1 - kind)
                if kind == 0:
                    writer.d(1).d(0)
                game._dispatch(0xD6, writer.to_bytes())

        game._send = AsyncMock(side_effect=send)
        self.assertEqual(await game.request_recipe_book(True), {1})
        self.assertEqual(await game.request_recipe_book(False), set())
        await game.make_recipe(1)
        self.assertEqual([call.args[0] for call in game._send.await_args_list], [
            PacketWriter().c(0xAC).d(0).to_bytes(), PacketWriter().c(0xAC).d(1).to_bytes(),
            PacketWriter().c(0xAF).d(1).to_bytes(),
        ])

    @requires_acis_datapack
    async def test_craft_refuses_unknown_unlearned_and_missing_materials(self):
        recipe = load_recipes()[1]
        client = FakeClient(make_world())
        client.request_recipe_book = AsyncMock(return_value=frozenset())
        client.refresh_inventory = AsyncMock(return_value=True)
        client.make_recipe = AsyncMock()
        self.assertFalse((await craft_item(client, 2**31 - 1, lambda: False))[0])
        client.request_recipe_book.assert_not_awaited()
        self.assertIn("изучите", (await craft_item(client, recipe.id, lambda: False))[1])
        client.request_recipe_book.return_value = frozenset({recipe.id})
        self.assertIn("материалов", (await craft_item(client, recipe.id, lambda: False))[1])
        client.make_recipe.assert_not_awaited()

    @requires_acis_datapack
    async def test_companion_crafts_once_and_reports_after_inventory_update(self):
        recipe = load_recipes()[1]
        world = make_world()
        client = FakeClient(world)
        world.me.mp = recipe.mp
        client.request_recipe_book = AsyncMock(return_value=frozenset({recipe.id}))
        client.refresh_inventory = AsyncMock(return_value=True)
        for oid, (item_id, count) in enumerate(recipe.ingredients, 100):
            client.put_item(oid, item_id, count)

        async def create(recipe_id):
            self.assertEqual(recipe_id, recipe.id)
            client.put_item(900, recipe.product_id, recipe.product_count)

        client.make_recipe = AsyncMock(side_effect=create)
        bot = Companion(client, PartyConfig())
        command, = understand(f"скрафти {recipe.id}")
        self.assertEqual(command.intent, Intent.CRAFT)
        bot.handle(command)
        await bot._tick()
        client.make_recipe.assert_awaited_once_with(recipe.id)
        self.assertEqual(world.item_count(recipe.product_id), recipe.product_count)
        self.assertTrue(any(event[0] == "say_all" and "Изготовил" in event[1] for event in client.events))


class CraftWaitTests(unittest.IsolatedAsyncioTestCase):
    @requires_acis_datapack
    async def test_craft_command_waits_for_combat_window_live(self):
        # Живой прогон: «крафт 1» сразу после боя получил отказ «Крафт возможен в безопасном окне».
        import time as _time
        recipe = load_recipes()[1]
        world = make_world()
        client = FakeClient(world)
        world.me.mp = recipe.mp
        client.request_recipe_book = AsyncMock(return_value=frozenset({recipe.id}))
        client.refresh_inventory = AsyncMock(return_value=True)
        for oid, (item_id, count) in enumerate(recipe.ingredients, 100):
            client.put_item(oid, item_id, count)
        client.make_recipe = AsyncMock(side_effect=lambda rid: client.put_item(900, recipe.product_id, recipe.product_count))
        bot = Companion(client, PartyConfig())
        world.last_combat_at[world.me.object_id] = _time.time() - 12  # сервер ещё держит стойку (15 с)
        command, = understand(f"крафт {recipe.id}")
        bot.handle(command)
        await bot._tick()
        client.make_recipe.assert_not_awaited()
        self.assertEqual(bot._craft_request, recipe.id)
        self.assertTrue(any(e[0] == "say_all" and "после" in e[1] or "закончится бой" in str(e) for e in client.events))
        world.last_combat_at[world.me.object_id] = _time.time() - 60
        await bot._tick()
        client.make_recipe.assert_awaited_once_with(recipe.id)
        self.assertIsNone(bot._craft_request)
