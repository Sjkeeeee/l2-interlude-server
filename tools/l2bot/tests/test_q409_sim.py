"""Переходы Q409 по данным квеста на офлайн-модели ответов сервера."""

from __future__ import annotations

import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.quester import MAX_QUEST_ATTEMPTS, QuestController, _do_class_change, run_profession_quest
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import FIRST_CLASS_MASTERS, change_token, nearest_class_master
from sim.fake_client import FakeClient
from sim.q409 import QUEST, STEP, WIND_STRIKE
from sim.world_factory import make_world

STEPS = {step.id: step for step in QUEST.steps}
ALLANA = STEPS["allana_half_diary"]
LIZARDS = STEPS["spawn_lizards"]
SPAWN = STEPS["perrin_spawn_tamil"]
TAMIL = STEPS["kill_tamil"]
FINISH = STEPS["manuel_finish"]
TOKEN = change_token(QUEST.target_class_id)


def html(*links):
    return "".join(f'<a action="bypass -h {link}">link</a>' for link in links)


class QuestScenario(FakeClient):
    def __init__(self, *, wrong_dialog=False, from_lizards=False, late_mark=False):
        start = QUEST.npc(ALLANA.npc_id)
        super().__init__(make_world(
            level=QUEST.min_level + 1, class_id=QUEST.source_class_ids[0],
            x=start.x + 90, y=start.y, z=start.z,
        ))
        self.learn(WIND_STRIKE, 5)
        self.transitions = []
        self.advance(LIZARDS.cond_from if from_lizards else STEP.cond_to)
        self.give(STEPS["accept"].give_items)
        if not from_lizards:
            self.give(STEP.drop_items)
        self.dialogs = {}
        self.served = {}
        self.wrong_dialog = wrong_dialog
        self.on_hit = self.kill_quest_mob
        self.mark_at_class_change = 0
        for index, npc in enumerate(QUEST.npcs.values(), start=10):
            self.spawn(index, npc.id, npc.x, npc.y, npc.z, attackable=False)
        x, y, _ = self.position(FINISH.npc_id)
        mid, mx, my, mz, _ = nearest_class_master(x, y)
        self.master = self.spawn(30, mid, mx, my, mz, attackable=False)
        self.class_bypass = f"Quest FirstClassChange {TOKEN}"
        self.late_mark = late_mark

    def position(self, template_id):
        npc = QUEST.npc(template_id)
        return npc.x, npc.y, npc.z

    def advance(self, cond):
        self.set_cond(QUEST.quest_id, cond)
        self.transitions.append(cond)

    def give(self, items):
        for item in items:
            self.put_item(item.id, item.id, item.count)

    def finish_step(self, step):
        for item in step.take_items:
            self.world.remove_inventory(item.id)
        if step is FINISH and self.late_mark:
            # как на aCis: квест исчез из QuestList, а Leaf в инвентаре — через ~1,5 с
            sleeps = []

            def later():
                sleeps.append(1)
                if len(sleeps) == 2:
                    self.give(step.give_items)
                    self.on_sleep = None
            self.on_sleep = later
            self.advance(step.cond_to)
            return
        self.give(step.give_items or step.drop_items)
        if step.cond_to:
            self.advance(step.cond_to)

    def publish(self, oid, *links):
        self.page(oid, html(*links))
        self.served = {command: oid for command in links}

    async def action(self, object_id, shift=False):
        await super().action(object_id, shift)
        npc = self.world.npcs.get(object_id)
        if not npc or npc.is_attackable:
            return
        if npc == self.master:
            self.publish(object_id, f"npc_{object_id}_Quest FirstClassChange")
            return
        cond = self.world.quest_cond(QUEST.quest_id)
        step = next((step for step in QUEST.steps if step.npc_id == npc.npc_id and step.cond_from == cond), None)
        if step and self.wrong_dialog:
            self.publish(object_id, f"Quest OtherQuest {step.dialog or step.dialog_bypass}")
        elif step:
            self.dialogs[object_id] = step
            self.publish(object_id, f"npc_{object_id}_Quest")

    async def bypass(self, command):
        await super().bypass(command)
        oid = self.served[command]
        if command == f"npc_{oid}_Quest FirstClassChange":
            self.publish(oid, f"Quest FirstClassChange {self.master.npc_id}-02.htm",
                         f"Quest FirstClassChange {self.master.npc_id}-05.htm")
            return
        if command == f"Quest FirstClassChange {self.master.npc_id}-05.htm":
            self.publish(oid, f"Quest FirstClassChange {self.master.npc_id}-06.htm", self.class_bypass)
            return
        if command == self.class_bypass:
            self.mark_at_class_change = self.world.item_count(QUEST.mark_item_id)
            if not self.mark_at_class_change:
                raise AssertionError("Leaf of Oracle was never awarded")
            self.world.remove_inventory(self.world.item_object_id(QUEST.mark_item_id))
            self.world.me.class_id = QUEST.target_class_id
            return
        step = self.dialogs[oid]
        event = step.dialog_bypass or step.dialog
        if command == f"npc_{oid}_Quest":
            self.publish(oid, f"Quest {QUEST.script}")
        elif command == f"Quest {QUEST.script}":
            if step is LIZARDS:
                self.publish(oid, f"Quest {QUEST.script} 30424-07.htm", f"Quest {QUEST.script} 30424-08.htm")
            elif step is SPAWN:
                self.publish(oid, f"Quest {QUEST.script} 30428-02.htm", f"Quest {QUEST.script} 30428-03.htm")
            else:
                self.finish_step(step)
        elif step is LIZARDS and command == f"Quest {QUEST.script} 30424-08.htm":
            self.publish(oid, f"Quest {QUEST.script} {event}")
        elif step is SPAWN and command == f"Quest {QUEST.script} 30428-02.htm":
            self.publish(oid, f"Quest {QUEST.script} {event}")
        elif command == f"Quest {QUEST.script} {event}":
            if step is SPAWN:
                self.spawn_tamil()
            elif step is LIZARDS:
                x, y, z = self.position(LIZARDS.npc_id)
                for index, mob_id in enumerate(LIZARDS.script_spawns, 41):
                    self.spawn(index, mob_id, x, y, z)
                self.advance(LIZARDS.cond_to)
            else:
                raise AssertionError(command)
        else:
            raise AssertionError(command)

    def spawn_tamil(self):
        x, y, z = self.position(SPAWN.npc_id)
        self.spawn(40, TAMIL.mob_ids[0], x, y, z)

    def kill_quest_mob(self, object_id):
        mob = self.world.npcs[object_id]
        if mob.npc_id in STEP.mob_ids:
            self.die(object_id)
            if self.world.quest_cond(QUEST.quest_id) == STEP.cond_from:
                self.finish_step(STEP)
        if mob.npc_id in TAMIL.mob_ids:
            self.die(object_id)
            self.finish_step(TAMIL)

    async def travel(self, client, x, y, z, aborting, *, stop_at, avoid_aggro=True):
        if aborting():
            return False, "Прервано."
        await self.move_to(x + 90, y, z)
        return True, ""


class Q409Tests(unittest.IsolatedAsyncioTestCase):
    def controller(self, client, mode="auto"):
        config = PartyConfig(quest_mode=mode, quest_prefer="oracle")
        controller = QuestController(client, config)
        controller.combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller.persist = lambda: None
        controller._say = AsyncMock(side_effect=client.say_all)
        return controller

    async def test_progresses_from_lizard_drop_to_oracle(self):
        client = QuestScenario()
        controller = self.controller(client)
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("сменил класс", report)
        self.assertEqual(client.transitions, [STEP.cond_to, ALLANA.cond_to, TAMIL.cond_to,
                                              STEPS["perrin_money"].cond_to, STEPS["allana_diary"].cond_to,
                                              FINISH.cond_to])
        self.assertEqual(client.world.me.class_id, QUEST.target_class_id)
        self.assertEqual(client.mark_at_class_change, 1)
        self.assertFalse(client.world.item_count(QUEST.mark_item_id))
        self.assertIn(("bypass", client.class_bypass), client.events)
        self.assertIn(("bypass", f"Quest {QUEST.script} 30428-02.htm"), client.events)
        self.assertEqual(client.first_hit, {40: client.world.me.object_id})

    async def test_mark_item_arriving_after_quest_list_still_changes_class_live(self):
        client = QuestScenario(late_mark=True)
        controller = self.controller(client)
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("сменил класс", report)
        self.assertEqual(client.world.me.class_id, QUEST.target_class_id)

    async def test_leaf_with_level_lost_on_death_releases_quest_for_hunting_live(self):
        client = QuestScenario()
        controller = self.controller(client)
        client.give([type("I", (), {"id": QUEST.mark_item_id, "count": 1})()])
        client.world.quests.pop(QUEST.quest_id, None)  # квест сдан и исчез из QuestList
        client.world.me.level = 19
        self.assertFalse(controller.needs_work())
        client.world.me.level = 20
        self.assertTrue(controller.needs_work())

    async def test_after_death_returns_to_allana_for_living_lizards(self):
        client = QuestScenario(from_lizards=True)
        client.advance(LIZARDS.cond_to)  # ящеры уже призваны (cond=2)
        allana = QUEST.npc(LIZARDS.npc_id)
        for i, mob_id in enumerate(LIZARDS.script_spawns):
            client.spawn(60 + i, mob_id, allana.x + 50, allana.y + 20 * i, allana.z)
        # воскрес в Глудине, ящеров отсюда не видно
        far = {oid: client.world.npcs.pop(oid) for oid in (60, 61, 62)}
        client.world.me.x, client.world.me.y = -82035, 152647

        async def travel(c, x, y, z, aborting, *, stop_at, avoid_aggro=True):
            await client.move_to(x + 90, y, z)
            client.world.npcs.update(far)
            return True, ""

        controller = self.controller(client)
        from l2bot.ai.quester import _do_kill
        with patch("l2bot.ai.quester.travel_to_point", travel):
            ok, note = await _do_kill(controller, QUEST, STEP, lambda: False)
        self.assertTrue(ok, note)
        self.assertLess(client.world.me.distance_to((allana.x, allana.y, allana.z)), 600)
        self.assertGreaterEqual(client.world.item_count(STEP.drop_items[0].id), 1)

    async def test_quest_kill_rests_before_new_mob_on_low_hp_live_q401(self):
        # Живой баг Q401: боец брал нового моба на 9–60 % HP и погибал.
        client = QuestScenario(from_lizards=True)
        client.advance(LIZARDS.cond_to)
        allana = QUEST.npc(LIZARDS.npc_id)
        for i, mob_id in enumerate(LIZARDS.script_spawns):
            client.spawn(60 + i, mob_id, allana.x + 50, allana.y + 20 * i, allana.z)
        client.world.me.x, client.world.me.y = allana.x + 90, allana.y
        client.world.me.hp = max(1, client.world.me.max_hp * 3 // 10)
        controller = self.controller(client)
        from l2bot.ai.quester import _do_kill
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            ok, note = await _do_kill(controller, QUEST, STEP, lambda: False)
        self.assertTrue(ok, note)
        kinds = [event[0] for event in client.events]
        self.assertIn("sit", kinds)
        self.assertLess(kinds.index("sit"), min((i for i, k in enumerate(kinds) if k in ("attack", "skill")), default=10**9))

    async def test_allana_opens_published_intermediate_page_before_spawn(self):
        client = QuestScenario(from_lizards=True)
        controller = self.controller(client)
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("сменил класс", report)
        commands = [event[1] for event in client.events if event[0] == "bypass"]
        first = commands.index(f"Quest {QUEST.script} 30424-08.htm")
        self.assertEqual(commands[first + 1], f"Quest {QUEST.script} {LIZARDS.dialog_bypass}")
        self.assertIn(LIZARDS.cond_to, client.transitions)
        self.assertTrue({41, 42, 43}.issubset(client.first_hit))

    async def test_all_three_masters_follow_oracle_page_not_wizard(self):
        for npc_id, x, y, z, name in FIRST_CLASS_MASTERS:
            with self.subTest(master=name):
                client = QuestScenario()
                client.world.npcs.pop(client.master.object_id)
                client.master = client.spawn(30, npc_id, x, y, z, attackable=False)
                client.world.me.x, client.world.me.y, client.world.me.z = x + 90, y, z
                client.finish_step(FINISH)
                controller = self.controller(client)
                report = await _do_class_change(controller, QUEST, lambda: False)
                self.assertIn("сменил класс", report)
                self.assertIn(("bypass", f"Quest FirstClassChange {npc_id}-05.htm"), client.events)
                self.assertNotIn(("bypass", f"Quest FirstClassChange {npc_id}-02.htm"), client.events)

    async def test_resumes_at_live_tamil_without_spawning_again(self):
        client = QuestScenario()
        client.finish_step(ALLANA)
        client.spawn_tamil()
        controller = self.controller(client)
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("сменил класс", report)
        self.assertNotIn(("bypass", f"Quest {QUEST.script} {SPAWN.dialog_bypass}"), client.events)
        self.assertIn(40, client.first_hit)

    async def test_wrong_script_never_clicks_and_three_failures_stop(self):
        client = QuestScenario(wrong_dialog=True)
        controller = self.controller(client)
        with patch("l2bot.ai.quester.travel_to_point", client.travel):
            for _ in range(MAX_QUEST_ATTEMPTS):
                self.assertTrue(await controller.tick())
                client.now = controller._next_try + 1
            self.assertFalse(await controller.tick())
        self.assertTrue(controller.gave_up)
        self.assertEqual(controller._fail_count, MAX_QUEST_ATTEMPTS)
        self.assertFalse(any(event[0] == "bypass" for event in client.events))
        self.assertEqual(client.world.quest_cond(QUEST.quest_id), STEP.cond_to)

    async def test_failed_attempt_with_item_progress_is_not_counted_live_q401(self):
        # Живой баг Q401: мечи падают с шансом 40 %, после 3 «неудачных» попыток с ростом
        # предметов бот бросил квест.
        client = QuestScenario()
        controller = self.controller(client)
        item_id = STEP.drop_items[0].id if STEP.drop_items else 1234
        grow = {"n": 0}

        async def fake_run(ctrl, should_abort=None):
            grow["n"] += 1
            client.world.inventory[900000 + grow["n"]] = SimpleNamespace(item_id=item_id, count=1)
            return "Не получилось подтвердить добычу шага."

        with patch("l2bot.ai.quester.run_profession_quest", fake_run), \
                patch.object(QuestController, "_say", AsyncMock()):
            for _ in range(MAX_QUEST_ATTEMPTS + 2):
                await controller._run_mission()
        self.assertFalse(controller.gave_up)
        self.assertEqual(controller._fail_count, 0)

        async def no_progress(ctrl, should_abort=None):
            return "Не получилось подтвердить добычу шага."

        with patch("l2bot.ai.quester.run_profession_quest", no_progress), \
                patch.object(QuestController, "_say", AsyncMock()):
            for _ in range(MAX_QUEST_ATTEMPTS):
                await controller._run_mission()
        self.assertTrue(controller.gave_up)

    async def test_no_teleport_note_counts_as_failure_live_q211(self):
        # Раунд 3: «Нет подходящего доступного телепорта.» считалось успехом — 144 повтора в чат подряд.
        client = QuestScenario()
        controller = self.controller(client)

        async def no_route(ctrl, should_abort=None):
            return "Нет подходящего доступного телепорта."

        with patch("l2bot.ai.quester.run_profession_quest", no_route), \
                patch.object(QuestController, "_say", AsyncMock()):
            await controller._run_mission()
            self.assertEqual(controller._fail_count, 1)
            self.assertGreater(controller._next_try, controller.combat.clock())
            for _ in range(MAX_QUEST_ATTEMPTS - 1):
                await controller._run_mission()
        self.assertTrue(controller.gave_up)

    async def test_ask_waits_for_yes_and_both_modes_wait_for_safe_window(self):
        for mode in ("ask", "auto"):
            with self.subTest(mode=mode):
                client = QuestScenario()
                controller = self.controller(client, mode)
                controller._run_mission = AsyncMock()
                if mode == "ask":
                    self.assertFalse(await controller.tick())
                    controller._run_mission.assert_not_awaited()
                    controller.accept_yes()
                client.start_combat(client.master.object_id)
                self.assertFalse(await controller.tick())
                controller._run_mission.assert_not_awaited()
                client.end_combat()
                self.assertTrue(await controller.tick())
                controller._run_mission.assert_awaited_once()
