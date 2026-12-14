from __future__ import annotations

import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.quester import QuestController, _do_class_change, _run_step
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import class_change_master, load_class_paths, load_quests, pick_profession_quest
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class FirstProfessionTests(unittest.IsolatedAsyncioTestCase):
    async def test_all_first_quest_steps_can_be_dispatched(self):
        quests = {qid: quest for qid, quest in load_quests().items() if quest.profession_level == 1}
        self.assertEqual(set(quests), set(range(401, 419)))
        for quest in quests.values():
            client = FakeClient(make_world(class_id=quest.source_class_ids[0], level=quest.min_level))
            controller = QuestController(client, PartyConfig())
            for step in quest.steps:
                with self.subTest(quest=quest.quest_id, step=step.id):
                    self.assertIsNotNone(step.cond_from)
                    if step.is_class_change:
                        continue
                    if step.type in {"talk", "event", "deliver"}:
                        self.assertIsNotNone(quest.npc(step.npc_id))
                        self.assertTrue(step.dialog or step.dialog_start or step.dialog_bypass)
                        method = "_do_talk"
                    else:
                        self.assertEqual(step.type, "kill")
                        self.assertTrue(step.mob_ids)
                        method = "_do_kill"
                    for item in step.give_items + step.take_items + step.drop_items:
                        self.assertGreater(item.id, 0)
                    with (
                        patch("l2bot.ai.quester.equipment_matches", return_value=True),
                        patch(f"l2bot.ai.quester.{method}", new_callable=AsyncMock) as handle,
                    ):
                        handle.return_value = (True, "")
                        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
                        handle.assert_awaited_once()

    async def test_confirmed_masters_and_published_tokens_for_every_first_profession(self):
        paths = [path for path in load_class_paths() if path.profession_level == 1]
        self.assertEqual({path.path_quest_id for path in paths}, set(range(401, 419)))
        for path in paths:
            with self.subTest(path=path.target_slug):
                quest = pick_profession_quest(path.source_class_id, prefer=path.target_slug)
                self.assertEqual(quest.quest_id, path.path_quest_id)
                master = class_change_master(quest, path, (0, 0, 0))
                self.assertIsNotNone(master)
                page = path.dialog_pages[master.id]
                world = make_world(
                    class_id=path.source_class_id, level=20, x=master.x + 90, y=master.y, z=master.z,
                )
                client = FakeClient(world)
                controller = QuestController(client, PartyConfig())
                controller.combat = Combat(client, clock=client.clock, sleep=client.sleep)
                oid = 10
                client.spawn(oid, master.id, master.x, master.y, master.z, attackable=False)
                client.put_item(11, quest.mark_item_id)

                script = f"npc_{oid}_Quest FirstClassChange"

                def show(command):
                    client.page(oid, f'<a action="bypass -h {command}">continue</a>')

                def on_bypass(command):
                    if command == script:
                        show(f"{script} {page}")
                    elif command == f"{script} {page}":
                        show(f"{script} {path.key}")
                    elif command == f"{script} {path.key}":
                        world.remove_inventory(11)
                        world.me.class_id = path.target_class_id

                client.on_action = lambda object_id: show(script)
                client.on_bypass = on_bypass
                report = await _do_class_change(controller, quest, lambda: False)
                self.assertIn("сменил класс", report)
                self.assertEqual(world.me.class_id, path.target_class_id)
                self.assertEqual(world.item_count(quest.mark_item_id), 0)
                self.assertEqual(client.events[-1], ("skills",))
                self.assertEqual(
                    [event[1] for event in client.events if event[0] == "bypass"],
                    [script, f"{script} {page}", f"{script} {path.key}"],
                )
