from __future__ import annotations

import unittest

from l2bot.ai.combat import Combat
from l2bot.ai.hunter import Hunter
from l2bot.config.loader import HuntConfig
from sim.fake_client import FakeClient
from sim.q409 import QUEST, STEP
from sim.world_factory import make_world


class HarnessTests(unittest.IsolatedAsyncioTestCase):
    async def test_client_models_state_and_records_actions(self):
        client = FakeClient(make_world())
        player = client.world.me
        mob = client.spawn(10, STEP.mob_ids[0], 100)
        client.start_combat(mob.object_id)
        self.assertTrue(client.world.in_combat(player.object_id))
        client.on_bypass = lambda command: client.page(mob.object_id, command)
        client.set_cond(QUEST.quest_id, STEP.cond_from)
        client.put_item(20, STEP.drop_items[0].id)
        client.consume_items = True

        await client.action(mob.object_id)
        await client.move_to(mob.x, mob.y, mob.z)
        await client.use_item(20)
        await client.bypass("test dialog")
        await client.say_party("Проверка.")
        await client.request_quest_list()
        client.die(mob.object_id)
        client.end_combat()

        self.assertEqual(client.events, [
            ("action", mob.object_id), ("move", mob.x, mob.y, mob.z),
            ("item", 20), ("bypass", "test dialog"), ("say_party", "Проверка."), ("quests",),
        ])
        self.assertEqual(await client.wait_html(), "test dialog")
        self.assertIn(QUEST.quest_id, await client.wait_quests())
        self.assertEqual(client.world.item_count(STEP.drop_items[0].id), 0)
        self.assertTrue(mob.is_dead)
        self.assertFalse(client.world.in_combat(player.object_id))

    async def test_hunter_runs_against_fake_client(self):
        client = FakeClient(make_world())
        mob = client.spawn(10, 20545, 100)  # Young Keltir, data/xml/npcs/20000-20999.xml

        def hit(oid):
            client.die(oid)
            client.world.kills += 1

        client.on_hit = hit
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        hunter = Hunter(client, HuntConfig(pickup=False), combat=combat)
        await hunter.run(max_kills=1, max_seconds=2)

        self.assertEqual(client.world.kills, 1)
        self.assertIn(("attack", mob.object_id), client.events)
        self.assertEqual(client.first_hit[mob.object_id], client.world.me.object_id)
