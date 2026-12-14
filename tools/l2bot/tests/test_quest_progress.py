from __future__ import annotations

import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.companion import Companion
from l2bot.ai.quest_progress import progress_path
from l2bot.ai.quester import QuestController, _eligible_step, run_profession_quest
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import load_quests
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class QuestProgressTests(unittest.IsolatedAsyncioTestCase):
    async def test_restores_same_cond_step_only_with_matching_server_and_items(self):
        quest = load_quests()[408]
        step = next(step for step in quest.steps if step.id == "rosella_ruby_request")
        item = step.give_items[0]
        config = PartyConfig(quest_prefer="elven_wizard")
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "quest_progress.json"

            def client_with_quest():
                client = FakeClient(make_world(name="Oracle", class_id=quest.source_class_ids[0], level=20))
                client.set_cond(quest.quest_id, step.cond_from)
                return client

            old_client = client_with_quest()
            old = QuestController(old_client, config, path)
            await old._refresh_quests()
            old_client.put_item(50, item.id, item.count)
            old._observed_steps.add((quest.quest_id, step.id))
            old.persist()
            self.assertTrue(path.is_file())

            fresh_client = client_with_quest()
            fresh_client.put_item(50, item.id, item.count)
            fresh = QuestController(fresh_client, config, path)
            await fresh._refresh_quests()
            self.assertIn((quest.quest_id, step.id), fresh._observed_steps)
            self.assertEqual(_eligible_step(fresh, quest)[0].id, "greenis_charm")

            missing = QuestController(client_with_quest(), config, path)
            await missing._refresh_quests()
            self.assertEqual(missing._observed_steps, set())
            self.assertEqual(_eligible_step(missing, quest)[0], step)

            old_client.put_item(50, item.id, item.count + 1)
            old.persist()
            fresh_client.world.me.name = "DifferentCharacter"
            self.assertNotEqual(progress_path(fresh_client), progress_path(old_client))
            fresh_client.set_cond(quest.quest_id, "completed")
            changed = QuestController(fresh_client, config, path)
            await changed._refresh_quests()
            self.assertEqual(changed._observed_steps, set())
            self.assertEqual(changed.cond(quest), "created")

    async def test_unconfirmed_quest_list_or_inventory_cannot_start_a_mission(self):
        quest = load_quests()[409]
        client = FakeClient(make_world(class_id=quest.source_class_ids[0], level=20))
        controller = QuestController(client, PartyConfig(quest_prefer="oracle"))
        client.wait_inventory = AsyncMock(return_value=False)
        self.assertIn("инвентарь", await run_profession_quest(controller, lambda: False))
        self.assertEqual(client.events, [])

        client.wait_inventory.return_value = True
        client.wait_quests = AsyncMock(return_value={})
        self.assertIn("QuestList", await run_profession_quest(controller, lambda: False))
        self.assertEqual(client.events, [("quests",)])

    async def test_death_waits_for_restart_confirmation_and_keeps_cond(self):
        quest = load_quests()[409]
        client = FakeClient(make_world(class_id=quest.source_class_ids[0], level=20))
        client.set_cond(quest.quest_id, 3)
        client.die(client.world.me.object_id)
        config = PartyConfig(quest_mode="ask", quest_prefer="oracle")
        controller = QuestController(client, config)
        controller.combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller._say = AsyncMock()
        self.assertFalse(await controller.tick())
        controller.accept_yes()
        self.assertTrue(await controller.tick())
        self.assertTrue(client.world.me.is_dead)
        self.assertEqual(client.events, [("restart", 0)])
        self.assertFalse(await controller.tick())

        async def revived(timeout):
            client.world.mark_revived(client.world.me.object_id)
            return (1, 2, 3)

        client.wait_teleport = revived
        await client.sleep(7)
        self.assertTrue(await controller.tick())
        self.assertFalse(client.world.me.is_dead)
        self.assertEqual(client.events[-2:], [("restart", 0), ("appearing",)])
        self.assertEqual(controller.cond(quest), 3)
        self.assertTrue(controller.restock_after_death)

    async def test_recovery_can_restock_using_the_existing_shop_mode(self):
        for allowed in (True, False):
            with self.subTest(shop_allowed=allowed):
                client = FakeClient(make_world())
                companion = Companion(client, PartyConfig())
                companion.quest.restock_after_death = True
                companion.quest.wants_go = lambda: True
                companion.quest.tick = AsyncMock(return_value=True)
                companion.shop.wants_go = lambda: allowed
                companion.learn.tick = AsyncMock(return_value=True)
                with patch.object(companion, "_accept_invite", new_callable=AsyncMock):
                    await companion._tick()
                self.assertFalse(companion.quest.restock_after_death)
                if allowed:
                    companion.learn.tick.assert_awaited_once_with(recovering=True)
                    companion.quest.tick.assert_not_awaited()
                else:
                    companion.learn.tick.assert_not_awaited()
                    companion.quest.tick.assert_awaited_once()
