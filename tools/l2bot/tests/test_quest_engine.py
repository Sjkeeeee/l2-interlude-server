"""Проверки выбора шага на данных Codex и подтверждения сервера."""

from __future__ import annotations

import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.learner import _MithrilRoute
from l2bot.ai.quester import (
    MAX_TRAVEL_FIGHTS, QuestController, _eligible_step, _run_step, _step_done, _travel_for_quest, run_profession_quest,
)
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import load_quests
from l2bot.data.spawns import spawn_search_points
from l2bot.data.travel import mithril_mines_landing
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


def scenario(quest_id, cond, *, level=None):
    quest = load_quests()[quest_id]
    client = FakeClient(make_world(class_id=quest.source_class_ids[0], level=level or quest.min_level))
    if cond:
        client.set_cond(quest.quest_id, cond)
    controller = QuestController(client, PartyConfig())
    controller.combat = Combat(client, clock=client.clock, sleep=client.sleep)
    controller.chosen = lambda: quest
    controller.persist = lambda: None
    return client, controller, quest


class QuestEngineTests(unittest.IsolatedAsyncioTestCase):
    def mithril_resume(self):
        client, controller, quest = scenario(211, 9, level=40)
        origin = mithril_mines_landing()
        client.world.me.x, client.world.me.y, client.world.me.z = origin
        step, _, _ = _eligible_step(controller, quest)
        self.assertEqual(step.id, "succubus_queen")
        goal = spawn_search_points(set(step.mob_ids), origin)[0]
        client._mithril_route = _MithrilRoute(goal, 400, (goal,))
        controller.request_now()
        client.world.me.mp = 5
        return client, controller, goal

    @requires_acis_datapack
    async def test_solo_melee_resumes_mithril_walk_after_a_low_mana_fight(self):
        client, controller, goal = self.mithril_resume()
        with patch.object(controller, "_run_mission", AsyncMock()) as mission:
            self.assertTrue(await controller.tick())
        mission.assert_awaited_once()

        with patch("l2bot.ai.quester.travel_to_point", AsyncMock(return_value=(True, ""))) as travel:
            ok, note = await _travel_for_quest(controller, *goal, lambda: False, stop_at=400)
        self.assertTrue(ok, note)
        travel.assert_awaited_once()
        self.assertNotIn(("sit",), client.events)
        self.assertEqual(client.world.me.mp, 5)

    @requires_acis_datapack
    async def test_mithril_resume_still_checks_health_combat_and_caster_mana(self):
        for hp, role, fighting in ((45, "melee_dd", False), (100, "mage", False), (100, "melee_dd", True)):
            with self.subTest(hp=hp, role=role, fighting=fighting):
                client, controller, _ = self.mithril_resume()
                client.world.me.hp = hp
                controller.combat.role = role
                with (
                    patch.object(client.world, "in_combat", return_value=fighting),
                    patch.object(controller, "_run_mission", AsyncMock()) as mission,
                ):
                    self.assertFalse(await controller.tick())
                mission.assert_not_awaited()

    @requires_acis_datapack
    async def test_mithril_walk_keeps_trying_after_combat_while_the_route_shortens(self):
        for advances in (True, False):
            with self.subTest(advances=advances):
                client, controller, goal = self.mithril_resume()
                length = MAX_TRAVEL_FIGHTS + 5
                path = tuple((goal[0] - offset, goal[1], goal[2]) for offset in reversed(range(length)))
                client._mithril_route = _MithrilRoute(goal, 400, path)
                attempts = 0

                async def travel(game, x, y, z, abort, **kwargs):
                    nonlocal attempts
                    attempts += 1
                    if attempts > MAX_TRAVEL_FIGHTS + 2:
                        return True, ""
                    if advances:
                        game._mithril_route = _MithrilRoute(goal, 400, game._mithril_route.waypoints[1:])
                    controller.interrupted = True
                    self.assertTrue(abort())
                    return False, "Нет подходящего доступного телепорта."

                with patch("l2bot.ai.quester.travel_to_point", travel):
                    ok, note = await _travel_for_quest(
                        controller, *goal, lambda: controller.interrupted, stop_at=400,
                    )
                self.assertEqual(ok, advances)
                self.assertEqual(attempts, MAX_TRAVEL_FIGHTS + (3 if advances else 1))
                if not advances:
                    self.assertIn("Повторные бои не дали продвинуться", note)

    async def test_same_cond_quest_can_resume_at_delivery_and_finish(self):
        client, controller, quest = scenario(408, 1)
        steps = {step.id: step for step in quest.steps}
        ruby = steps["greenis_ruby"]
        self.assertEqual(_eligible_step(controller, quest)[0].id, "rosella_ruby_request")
        letter = steps["rosella_ruby_request"].give_items[0]
        client.put_item(letter.id, letter.id)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "greenis_charm")
        client.world.remove_inventory(letter.id)
        for step_id in ("thalia_aquamarine", "northwind_amethyst"):
            for item in steps[step_id].give_items:
                client.put_item(item.id, item.id, item.count)
        for item in ruby.take_items:
            client.put_item(item.id, item.id, max(1, item.count))
        for requirement in ruby.prerequisites["required_items"]:
            client.put_item(requirement["id"], requirement["id"], requirement["count"])
        self.assertFalse(_step_done(controller, quest, ruby))
        self.assertEqual(_eligible_step(controller, quest)[0], ruby)

        for index, npc in enumerate(quest.npcs.values(), 10):
            client.spawn(index, npc.id, npc.x, npc.y, npc.z, attackable=False)

        async def travel(ctrl, x, y, z, aborting, stop_at):
            await client.move_to(x + 90, y, z)
            return True, ""

        finish = steps["rosella_finish"]
        exchanges = {ruby.npc_id: ruby, finish.npc_id: finish}

        def on_action(oid):
            step = exchanges[client.world.npcs[oid].npc_id]
            event = step.dialog_bypass or step.dialog
            client.page(oid, f'<a action="bypass -h Quest {quest.script} {event}">continue</a>')

        def on_bypass(command):
            step = next(step for step in exchanges.values() if command.endswith(step.dialog_bypass or step.dialog))
            for item in step.take_items:
                client.world.remove_inventory(item.id)
            for item in step.give_items:
                client.put_item(item.id, item.id, item.count)
            if step.cond_to == "completed":
                client.set_cond(quest.quest_id, "completed")

        client.on_action = on_action
        client.on_bypass = on_bypass
        with patch("l2bot.ai.quester._travel_for_quest", travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("20 уровень", report)
        self.assertEqual(client.world.item_count(quest.mark_item_id), 1)
        self.assertEqual(len([event for event in client.events if event[0] == "bypass"]), 2)

    async def test_equipment_condition_is_confirmed_before_the_first_hit(self):
        client, controller, quest = scenario(401, 5)
        step = next(step for step in quest.steps if step.id == "collect_spider_legs")
        weapon_id = step.prerequisites["equipped_item_id"]
        client.put_item(9, weapon_id)
        mob = client.spawn(10, step.mob_ids[0], 80)
        drops = step.drop_items[0]

        async def equip(oid):
            client.events.append(("item", oid))
            client.world.equipped_oids = frozenset({oid})

        def hit(oid):
            client.put_item(11, drops.id, drops.count)
            client.set_cond(quest.quest_id, step.cond_to)

        client.use_item = equip
        client.on_hit = hit
        ok, note = await _run_step(controller, quest, step, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(client.events[0], ("item", 9))
        self.assertEqual(client.first_hit[mob.object_id], client.world.me.object_id)

    @requires_acis_datapack
    async def test_world_spawn_is_used_for_hunt_but_not_script_spawn(self):
        client, controller, quest = scenario(401, 2)
        step = next(step for step in quest.steps if step.id == "collect_bronze_swords")
        expected = spawn_search_points(set(step.mob_ids), (0, 0, 0))[0]

        async def travel(ctrl, x, y, z, aborting, stop_at):
            await client.move_to(x, y, z)
            client.spawn(10, step.mob_ids[0], x + 50, y, z)
            return True, ""

        def hit(oid):
            item = step.drop_items[0]
            client.put_item(11, item.id, item.count)
            client.set_cond(quest.quest_id, step.cond_to)

        client.on_hit = hit
        with patch("l2bot.ai.quester._travel_for_quest", travel):
            ok, note = await _run_step(controller, quest, step, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(client.events[0], ("move", *expected))
        self.assertIn(10, client.first_hit)

        client, controller, quest = scenario(409, 2)
        step = next(step for step in quest.steps if step.id == "kill_lizards")
        travel = AsyncMock(return_value=(True, ""))
        with patch("l2bot.ai.quester._travel_for_quest", travel):
            ok, note = await _run_step(controller, quest, step, lambda: False)
        self.assertFalse(ok)
        self.assertIn("спаун", note)
        # Мировых точек у скриптовых ящеров нет: идём только к призвавшей их Allana.
        allana = quest.npc(30424)
        travel.assert_awaited_once()
        self.assertEqual(travel.await_args.args[1:4], (allana.x, allana.y, allana.z))


if __name__ == "__main__":
    unittest.main()
