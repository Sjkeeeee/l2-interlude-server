import types
import unittest
from unittest.mock import patch

from l2bot.ai.combat import Combat
from l2bot.ai.quester import _equip_for_step, _run_step
from l2bot.data.quests import load_quests
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class EquipForStepTests(unittest.IsolatedAsyncioTestCase):
    async def test_waits_for_quest_sword_that_arrives_late_live_q401(self):
        # Живой Q401: 30010-11 выдал меч 1142, а шаг collect_spider_legs стартовал до InventoryUpdate.
        client = FakeClient(make_world(level=20))
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        ticks = {"n": 0}

        def on_sleep():
            ticks["n"] += 1
            if ticks["n"] == 2:
                client.put_item(500, 1142)

        client.on_sleep = on_sleep
        orig = client.use_item

        async def use_item(oid, ctrl=False):
            await orig(oid, ctrl)
            client.world.right_hand_item_id = client.world.inventory[oid].item_id

        client.use_item = use_item
        controller = types.SimpleNamespace(client=client, combat=combat)
        step = types.SimpleNamespace(prerequisites={"equipped_item_id": 1142})
        self.assertTrue(await _equip_for_step(controller, step))
        self.assertIn(("item", 500), client.events)

    async def test_q212_equips_herods_sword_under_attack(self):
        quest = load_quests()[212]
        step = next(step for step in quest.steps if step.id == "defeat_herod_with_sword")
        sword = step.prerequisites["right_hand_item_id"]
        client = FakeClient(make_world(level=40))
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        herod = client.spawn(20, step.mob_ids[0], 40)
        client.start_combat(herod.object_id)
        self.assertTrue(combat.is_fighting())
        client.put_item(500, sword)

        original_use_item = client.use_item

        async def use_item(oid, ctrl=False):
            await original_use_item(oid, ctrl)
            client.world.right_hand_item_id = client.world.inventory[oid].item_id

        client.use_item = use_item
        controller = types.SimpleNamespace(client=client, combat=combat)
        self.assertTrue(await _equip_for_step(controller, step))
        self.assertEqual(client.world.right_hand_item_id, sword)
        self.assertIn(("item", 500), client.events)


    async def test_q218_restores_weapon_only_when_the_spear_is_consumed(self):
        quest = load_quests()[218]
        step = next(step for step in quest.steps if step.id == "unicorn_of_eva")
        spear = step.prerequisites["equipped_right_hand_item_id"]
        original_weapon = 6313
        original_object, spear_object = 500, 501

        for manual_change in (False, True):
            with self.subTest(manual_change=manual_change):
                client = FakeClient(make_world(class_id=26, level=40))
                world = client.world
                world.right_hand_item_id = original_weapon
                client.put_item(original_object, original_weapon)
                client.put_item(spear_object, spear)
                combat = Combat(client, clock=client.clock, sleep=client.sleep)
                controller = types.SimpleNamespace(client=client, combat=combat)
                original_use_item = client.use_item

                async def use_item(oid, ctrl=False):
                    await original_use_item(oid, ctrl)
                    world.right_hand_item_id = world.inventory[oid].item_id

                def confirm_consumption():
                    world.remove_inventory(spear_object)
                    world.right_hand_item_id = original_weapon if manual_change else 0

                async def finish_fight(*_):
                    self.assertEqual(world.right_hand_item_id, spear)
                    client.set_cond(quest.quest_id, step.cond_to)
                    client.on_sleep = confirm_consumption
                    return True, ""

                client.use_item = use_item
                with patch("l2bot.ai.quester._do_kill", side_effect=finish_fight):
                    self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
                self.assertEqual(world.item_count(spear), 0)
                self.assertEqual(world.right_hand_item_id, original_weapon)
                self.assertEqual(client.events.count(("item", original_object)), int(not manual_change))


if __name__ == "__main__":
    unittest.main()
