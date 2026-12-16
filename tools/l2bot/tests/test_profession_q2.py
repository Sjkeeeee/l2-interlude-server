from __future__ import annotations

import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.quester import QuestController, _do_class_change, _do_kill, _eligible_step, _run_step, run_profession_quest
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import (
    class_change_master,
    class_change_path,
    load_class_paths,
    load_quests,
    pick_profession_quest,
    second_class_paths,
)
from l2bot.data.combat_stats import skill_combat_stats
from l2bot.data.recipes import load_recipes
from l2bot.data.spawns import spawn_search_points
from l2bot.protocol import opcodes as op
from l2bot.world.state import PetKind, PetState
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


def make_controller(class_id, level, prefer="auto"):
    client = FakeClient(make_world(class_id=class_id, level=level))
    controller = QuestController(client, PartyConfig(quest_prefer=prefer))
    controller.combat = Combat(client, clock=client.clock, sleep=client.sleep)
    controller.persist = lambda: None
    return client, controller


class SecondProfessionTests(unittest.IsolatedAsyncioTestCase):
    async def test_third_profession_reports_missing_data_and_does_not_start_a_quest(self):
        second = next(path for path in load_class_paths() if path.profession_level == 2)
        client, controller = make_controller(second.target_class_id, 76)
        self.assertFalse(controller.needs_work())
        self.assertIn("третьей профессии", controller.progress_text())
        self.assertEqual(await run_profession_quest(controller, lambda: False), controller.progress_text())
        self.assertEqual(client.events, [("quests",)])

    @requires_acis_datapack
    def test_all_second_quests_and_paths_use_consistent_class_mark_and_master_data(self):
        quests = load_quests()
        paths = [path for path in load_class_paths() if path.profession_level == 2]
        self.assertEqual({qid for qid, quest in quests.items() if quest.profession_level == 2}, set(range(211, 234)))
        self.assertEqual(len(paths), 31)
        self.assertEqual({qid for path in paths for qid in path.required_quest_ids}, set(range(211, 234)))
        for quest in (quest for quest in quests.values() if quest.profession_level == 2):
            for step in quest.steps:
                if step.type in {"kill", "collect"}:
                    with self.subTest(quest=quest.quest_id, step=step.id):
                        self.assertTrue(step.requires_owner_kill)
        for path in paths:
            with self.subTest(path=path.target_slug):
                trials = [quests[qid] for qid in path.required_quest_ids]
                self.assertEqual(len(trials), 3)
                self.assertEqual(tuple(quest.mark_item_id for quest in trials), path.mark_item_ids)
                self.assertTrue(all(path.source_class_id in quest.source_class_ids for quest in trials))
                self.assertTrue(all(quest.steps for quest in trials))
                self.assertEqual(path.change_script, "SecondClassChange")
                self.assertIsNotNone(class_change_master(trials[-1], path, (0, 0, 0)))
                first = class_change_path(path.source_class_id)
                chosen = pick_profession_quest(first.source_class_id, prefer=path.target_slug)
                self.assertEqual(chosen.quest_id, first.path_quest_id)

    @requires_acis_datapack
    async def test_each_second_class_selects_its_three_trials_and_changes_at_the_master(self):
        quests = load_quests()
        paths = [path for path in load_class_paths() if path.profession_level == 2]
        self.assertEqual(len(paths), 31)
        for path in paths:
            with self.subTest(class_name=path.target_class):
                client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
                world = client.world
                marks = {}
                for quest_id, mark_id in zip(path.required_quest_ids, path.mark_item_ids, strict=True):
                    self.assertEqual(controller.chosen().quest_id, quest_id)
                    self.assertEqual(world.item_count(mark_id), 0)
                    object_id = 100 + len(marks)
                    marks[mark_id] = object_id
                    client.put_item(object_id, mark_id)

                quest = quests[path.required_quest_ids[-1]]
                master = class_change_master(quest, path, (0, 0, 0))
                self.assertIsNotNone(master)
                world.sync_actor_position(world.me.object_id, master.x + 90, master.y, master.z)
                oid = 10
                client.spawn(oid, master.id, master.x, master.y, master.z, attackable=False)
                root = f"npc_{oid}_Quest {path.change_script}"
                page = f"{root} {path.dialog_pages[master.id]}"
                change = f"{root} {path.key}"

                def show(command):
                    client.page(oid, f'<a action="bypass -h {command}">continue</a>')

                def on_bypass(command):
                    if command == root:
                        show(page)
                    elif command == page:
                        show(change)
                    elif command == change:
                        for mark_id, object_id in marks.items():
                            self.assertEqual(world.item_count(mark_id), 1)
                            world.remove_inventory(object_id)
                        world.me.class_id = path.target_class_id

                client.on_action = lambda object_id: show(root)
                client.on_bypass = on_bypass
                report = await run_profession_quest(controller, lambda: False)
                self.assertIn("сменил класс", report)
                self.assertEqual(world.me.class_id, path.target_class_id)
                self.assertTrue(all(world.item_count(mark_id) == 0 for mark_id in marks))
                commands = [event[1] for event in client.events if event[0] == "bypass"]
                self.assertEqual(commands, [root, page, change])
                self.assertEqual(client.events[-1], ("skills",))

    async def test_resume_active_trial_and_skip_marks_and_wait_for_level(self):
        path = second_class_paths(1)[0]
        client, controller = make_controller(path.source_class_id, 34, path.target_slug)
        first, testimony, test = path.required_quest_ids
        self.assertFalse(controller.needs_work())
        report = await run_profession_quest(controller, lambda: False)
        self.assertIn("35 уровень", report)
        self.assertEqual(client.events, [("quests",)])

        client.world.me.level = 39
        client.set_cond(test, 2)
        self.assertEqual(controller.chosen().quest_id, test)
        client.put_item(100, path.mark_item_ids[2])
        self.assertEqual(controller.chosen().quest_id, first)
        client.put_item(101, path.mark_item_ids[0])
        self.assertEqual(controller.chosen().quest_id, testimony)
        client.put_item(102, path.mark_item_ids[1])
        report = await run_profession_quest(controller, lambda: False)
        self.assertIn("40 уровень", report)
        self.assertEqual({event[0] for event in client.events}, {"quests"})

    async def test_ambiguous_second_profession_only_starts_common_trials(self):
        paths = second_class_paths(1)
        client, controller = make_controller(1, 40)
        common = set(paths[0].mark_item_ids).intersection(paths[1].mark_item_ids)
        self.assertIn(controller.chosen().mark_item_id, common)
        for oid, item in enumerate(common, 100):
            client.put_item(oid, item)
        self.assertIsNone(controller.chosen())
        self.assertIn("quest_prefer", controller.progress_text())
        client.put_item(200, paths[1].mark_item_ids[-1])
        self.assertEqual(controller.second_path(), paths[1])
        client.put_item(201, paths[0].mark_item_ids[-1])
        self.assertIsNone(controller.second_path())
        self.assertEqual(await run_profession_quest(controller, lambda: False), controller.progress_text())
        self.assertEqual(client.events, [("quests",)])

    async def test_duelist_from_acceptance_through_both_hunts_and_second_class(self):
        quest = load_quests()[222]
        path = next(path for path in second_class_paths(quest.source_class_ids[0]) if 222 in path.required_quest_ids)
        client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
        world = client.world
        for oid, item in enumerate(path.mark_item_ids[:-1], 100):
            client.put_item(oid, item)
        start, regional, final_order, final, finish, _ = quest.steps
        kaien = quest.npc(start.npc_id)
        master = class_change_master(quest, path, (kaien.x, kaien.y, kaien.z))
        kaien_oid, master_oid = 10, 11
        client.spawn(kaien_oid, kaien.id, kaien.x, kaien.y, kaien.z, attackable=False)
        client.spawn(master_oid, master.id, master.x, master.y, master.z, attackable=False)
        transitions = []
        active_hunt = None

        async def travel(ctrl, x, y, z, aborting, stop_at):
            await client.move_to(x + 90, y, z)
            return True, ""

        def award(step):
            for item in step.take_items:
                world.remove_inventory(item.id)
            for item in step.give_items:
                client.put_item(item.id, item.id, item.count)
            client.set_cond(quest.quest_id, step.cond_to)
            transitions.append(step.cond_to)

        def publish(oid, script, *events):
            client.page(oid, "".join(
                f'<a action="bypass -h npc_{oid}_Quest {script}{(" " + event) if event else ""}">go</a>'
                for event in events
            ))

        def spawn_hunt(hunt):
            nonlocal active_hunt
            active_hunt = hunt
            for index, mob_id in enumerate(hunt.mob_ids):
                client.spawn(200 + index, mob_id, kaien.x + 100 + index, kaien.y, kaien.z)

        def on_action(oid):
            if oid == master_oid:
                publish(oid, path.change_script, "")
            elif quest.quest_id not in world.quests:
                publish(oid, quest.script, start.dialog_start)
            elif controller.cond(quest) == final_order.cond_from:
                publish(oid, quest.script, "30623-15.htm")
            elif controller.cond(quest) == finish.cond_from:
                award(finish)

        def on_bypass(command):
            oid = int(command.split("_")[1])
            _, script, *rest = command.split()
            event = " ".join(rest)
            if oid == master_oid:
                page = path.dialog_pages[master.id]
                if not event:
                    publish(oid, script, page)
                elif event == page:
                    publish(oid, script, path.key)
                elif event == path.key:
                    self.assertTrue(all(world.item_count(item) for item in path.mark_item_ids))
                    world.me.class_id = path.target_class_id
            elif event == start.dialog_start:
                publish(oid, script, "30623-04.htm")
            elif event == "30623-04.htm":
                publish(oid, script, "30623-06.htm")
            elif event == "30623-06.htm":
                publish(oid, script, start.dialog_bypass)
            elif event == start.dialog_bypass:
                award(start)
                spawn_hunt(regional)
            elif event == "30623-15.htm":
                publish(oid, script, final_order.dialog_bypass)
            elif event == final_order.dialog_bypass:
                award(final_order)
                spawn_hunt(final)

        def on_hit(oid):
            npc = world.npcs[oid]
            drop = next(item for item in active_hunt.drop_items if npc.npc_id in item.from_mob_ids)
            count = world.item_count(drop.id) + 1
            self.assertLessEqual(count, drop.count)
            client.put_item(drop.id, drop.id, count)
            if count == drop.count:
                client.die(oid)
            if all(world.item_count(item.id) == item.count for item in active_hunt.drop_items):
                award(active_hunt)

        client.on_action = on_action
        client.on_bypass = on_bypass
        client.on_hit = on_hit
        with patch("l2bot.ai.quester._travel_for_quest", travel):
            report = await run_profession_quest(controller, lambda: False)
        self.assertIn("сменил класс", report)
        self.assertEqual(transitions, [2, 3, 4, 5, "completed"])
        self.assertEqual(world.me.class_id, path.target_class_id)
        self.assertEqual(client.events[-1], ("skills",))

    async def test_q211_defends_against_queen_guard_before_raldo_turn_in(self):
        quest = load_quests()[211]
        step = next(step for step in quest.steps if step.id == "finish_with_raldo")
        path = next(path for path in load_class_paths() if path.target_slug == "swordsinger")

        for reentering in (False, True):
            with self.subTest(reentering=reentering):
                client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
                client.set_cond(quest.quest_id, step.cond_from)
                tool = step.take_items[0]
                client.put_item(tool.id, tool.id)
                raldo = client.spawn(10, step.npc_id, 90, attackable=False)
                guard = client.spawn(11, 27115, 35)
                other_guard = client.spawn(12, 27115, 75)
                client.start_combat(guard.object_id)
                menu = f"npc_{raldo.object_id}_Quest"

                def on_action(oid):
                    if oid == raldo.object_id:
                        client.page(oid, f'<a action="bypass -h {menu}">Quest</a>')

                def on_hit(oid):
                    self.assertEqual(oid, guard.object_id)
                    client.die(oid)
                    client.end_combat()

                def on_bypass(command):
                    self.assertEqual(command, menu)
                    self.assertTrue(guard.is_dead)
                    self.assertFalse(other_guard.is_dead)
                    client.set_cond(quest.quest_id, "completed")
                    client.put_item(quest.mark_item_id, quest.mark_item_id)

                client.on_action = on_action
                client.on_hit = on_hit
                client.on_bypass = on_bypass
                if reentering:
                    self.assertTrue(await controller._defend_pending_step())
                await run_profession_quest(controller, lambda: False)
                self.assertEqual(client.world.item_count(quest.mark_item_id), 1)
                self.assertFalse(controller.combat.quest_mob_ids)

    async def test_q232_uses_first_orc_link_in_immortal_flame_page(self):
        quest = load_quests()[232]
        flame = next(step for step in quest.steps if step.id == "receive_immortal_flame")
        summon = next(step for step in quest.steps if step.id == "summon_first_orc")
        path = next(path for path in load_class_paths() if path.target_slug == "overlord")
        client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
        client.set_cond(quest.quest_id, flame.cond_from)
        martankus = quest.npc(flame.npc_id)
        world = client.world
        world.sync_actor_position(world.me.object_id, martankus.x + 100, martankus.y, martankus.z)
        npc = client.spawn(10, martankus.id, martankus.x, martankus.y, martankus.z, attackable=False)
        first_orc_id, x, y, z = summon.script_spawn_points[0]
        menu = f"npc_{npc.object_id}_Quest"
        summon_command = f"Quest {quest.script} {summon.dialog_bypass}"
        opened = 0

        def on_action(oid):
            nonlocal opened
            self.assertEqual(oid, npc.object_id)
            opened += 1
            client.page(oid, f'<a action="bypass -h {menu}">Quest</a>')

        def on_bypass(command):
            if command == menu:
                if controller.cond(quest) == flame.cond_from:
                    client.set_cond(quest.quest_id, flame.cond_to)
                    client.put_item(flame.give_items[0].id, flame.give_items[0].id)
                    client.page(npc.object_id, f'<a action="bypass -h {summon_command}">Meet the First Orc</a>')
                else:
                    client.page(npc.object_id, "<html><body>I shall conjure the spirit.</body></html>")
            else:
                self.assertEqual(command, summon_command)
                client.spawn(11, first_orc_id, x, y, z, attackable=False)

        client.on_action = on_action
        client.on_bypass = on_bypass
        self.assertEqual(await _run_step(controller, quest, flame, lambda: False), (True, ""))
        self.assertEqual(await _run_step(controller, quest, summon, lambda: False), (True, ""))
        self.assertEqual(opened, 1)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "hear_first_orc")

    async def test_q213_waits_for_level_after_receiving_terrys_order(self):
        quest = load_quests()[213]
        order = next(step for step in quest.steps if step.id == "receive_order_to_level_up")
        exchange = next(step for step in quest.steps if step.id == "exchange_order_for_host_list")
        level = exchange.prerequisites["min_level"]
        path = next(path for path in load_class_paths() if path.target_slug == "hawkeye")
        client, controller = make_controller(path.source_class_id, quest.min_level, path.target_slug)
        controller.config.quest_mode = "auto"
        client.set_cond(quest.quest_id, order.cond_from)

        self.assertTrue(controller.needs_work())
        analysis_result = order.take_items[0].id
        client.put_item(analysis_result, analysis_result)
        order_item = order.give_items[0].id

        async def receive_order(_, active_quest, step, aborting):
            self.assertEqual((active_quest, step), (quest, order))
            client.world.remove_inventory(analysis_result)
            client.put_item(order_item, order_item)
            return True, ""

        with patch("l2bot.ai.quester._run_step", side_effect=receive_order) as run_step:
            self.assertTrue(await controller.tick())
            self.assertEqual(controller.cond(quest), order.cond_from)
            self.assertIn(f"нужен {level} уровень", controller.last_report)
            for _ in range(4):
                await client.sleep(11)
                self.assertFalse(await controller.tick())
            run_step.assert_awaited_once()

        self.assertFalse(controller.gave_up)
        self.assertEqual(controller._fail_count, 0)
        client.world.me.level = level
        self.assertTrue(controller.wants_go())
        self.assertEqual(_eligible_step(controller, quest)[0], exchange)

    async def test_q213_waits_for_terrys_report_at_unchanged_cond(self):
        quest = load_quests()[213]
        step = next(step for step in quest.steps if step.id == "receive_terrys_report")
        client, controller = make_controller(22, 40, "silver_ranger")
        world = client.world
        terry = quest.npc(step.npc_id)
        world.sync_actor_position(world.me.object_id, terry.x + 90, terry.y, terry.z)
        npc = client.spawn(10, terry.id, terry.x, terry.y, terry.z, attackable=False)
        client.set_cond(quest.quest_id, step.cond_from)
        for item in step.take_items:
            client.put_item(item.id, item.id, item.count)

        command = f"npc_{npc.object_id}_Quest"
        receipt = step.give_items[0]
        report_due = float("inf")

        def reply(actual):
            nonlocal report_due
            self.assertEqual(actual, command)
            for item in step.take_items:
                world.remove_inventory(item.id)
            client.page(npc.object_id, "<html><body>Take this report to Dufner.</body></html>")
            report_due = client.clock() + 0.5

        def update_inventory():
            if client.clock() >= report_due and not world.item_count(receipt.id):
                client.put_item(receipt.id, receipt.id)

        client.on_action = lambda oid: client.page(oid, f'<a action="bypass -h {command}">Quest</a>')
        client.on_bypass = reply
        client.on_sleep = update_inventory

        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        self.assertEqual(controller.cond(quest), step.cond_from)
        self.assertEqual(world.item_count(receipt.id), 1)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "finish_with_dufner")

    async def test_q215_martankus_recovers_dialogue_after_attack_and_ignores_stance(self):
        quest = load_quests()[215]
        step = next(step for step in quest.steps if step.id == "receive_martankus_trial")
        npc = quest.npc(step.npc_id)
        for attacked in (True, False):
            with self.subTest(attacked=attacked):
                client, controller = make_controller(29, 40, "elven_elder")
                me = client.world.me
                client.world.sync_actor_position(me.object_id, npc.x + 90, npc.y, npc.z)
                client.set_cond(quest.quest_id, 2)
                client.spawn(10, npc.id, npc.x, npc.y, npc.z, attackable=False)
                longbowman = client.spawn(11, 20542, me.x + 30, me.y, me.z)
                menu = "npc_10_Quest"
                opened = 0

                def open_dialog(oid):
                    nonlocal opened
                    if oid != 10:
                        return
                    client.page(oid, f'<a action="bypass -h {menu}">Quest</a>')
                    opened += 1
                    if opened == 1:
                        if attacked:
                            client.start_combat(longbowman.object_id)
                        else:
                            client.world.mark_combat(me.object_id, stance=True)

                def clear_attacker(oid):
                    self.assertEqual(oid, longbowman.object_id)
                    client.die(oid)
                    client.end_combat()

                def turn_in(command):
                    self.assertEqual(command, menu)
                    self.assertEqual(longbowman.is_dead, attacked)
                    client.set_cond(quest.quest_id, 3)

                client.on_action = open_dialog
                client.on_hit = clear_attacker
                client.on_bypass = turn_in
                self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
                self.assertEqual(controller.cond(quest), 3)
                self.assertEqual([event for event in client.events if event[0] == "bypass"], [("bypass", menu)])

    async def test_q215_reaches_south_approach_before_attacking_visible_nahir(self):
        quest = load_quests()[215]
        step = next(step for step in quest.steps if step.id == "collect_nahirs_hair")
        client, controller = make_controller(29, 40, "elven_elder")
        client.set_cond(quest.quest_id, step.cond_from)
        client.spawn(100, step.mob_ids[0], 47952, 244368, -6570)
        client.world.sync_actor_position(client.world.me.object_id, 47560, 244408, -6560)
        self.assertEqual(step.hunt_approach, (48312, 244664, -6560))
        events = []

        async def travel(controller, x, y, z, aborting, stop_at):
            events.append("approach")
            self.assertEqual((x, y, z), step.hunt_approach)
            await client.move_to(x, y, z)
            return True, ""

        async def engage(mob, skills, *, threats, single_target):
            events.append("engage")
            self.assertEqual(mob.npc_id, step.mob_ids[0])
            item = step.drop_items[0]
            client.put_item(item.id, item.id, item.count)
            client.set_cond(quest.quest_id, step.cond_to)

        controller.combat.engage = engage
        with patch("l2bot.ai.quester._travel_for_quest", side_effect=travel):
            complete, note = await _do_kill(controller, quest, step, lambda: False)
        self.assertTrue(complete, note)
        self.assertEqual(events, ["approach", "engage"])

    async def test_q215_keeps_waiting_while_nahir_is_killed_without_a_drop(self):
        quest = load_quests()[215]
        step = next(step for step in quest.steps if step.id == "collect_nahirs_hair")
        client, controller = make_controller(29, 40, "elven_elder")
        client.set_cond(quest.quest_id, step.cond_from)
        client.world.sync_actor_position(client.world.me.object_id, *step.hunt_approach)
        respawns = [(0, 100), (150, 101), (300, 102)]
        killed = []

        def spawn_ready_nahir():
            if respawns and client.clock() >= respawns[0][0]:
                _, oid = respawns.pop(0)
                client.spawn(oid, step.mob_ids[0], 47952, 244368, -6570)

        async def engage(mob, skills, *, threats, single_target):
            killed.append(mob.object_id)
            client.die(mob.object_id)
            if len(killed) == 3:
                drop = step.drop_items[0]
                client.put_item(drop.id, drop.id, drop.count)
                client.set_cond(quest.quest_id, step.cond_to)

        client.on_sleep = spawn_ready_nahir
        controller.combat.engage = engage
        spawn_ready_nahir()
        complete, note = await _do_kill(controller, quest, step, lambda: False)
        self.assertTrue(complete, note)
        self.assertEqual(killed, [100, 101, 102])

    async def test_q215_answers_ambush_before_starting_a_new_quest_fight(self):
        quest = load_quests()[215]
        step = next(step for step in quest.steps if step.id == "gather_essence_of_flame")
        essence = step.drop_items[0]
        for already_fighting in (False, True):
            with self.subTest(already_fighting=already_fighting):
                client, controller = make_controller(29, 40, "elven_elder")
                client.set_cond(quest.quest_id, step.cond_from)
                client.world.in_party = True
                target = client.spawn(100, step.mob_ids[0], 250)
                attacker = client.spawn(101, 20612, 280)  # Salamander Rowin
                neutral = client.spawn(102, 20612, 120)
                client.start_combat(attacker.object_id)
                if already_fighting:
                    client.world.own_npc_hits.add(target.object_id)

                selected = []

                async def engage(mob, skills, *, threats, single_target):
                    selected.append(mob.object_id)
                    self.assertEqual(client.world.quest_cond(quest.quest_id), step.cond_from)
                    self.assertEqual(client.world.item_count(essence.id), 0)
                    client.die(mob.object_id)
                    if mob.object_id == target.object_id:
                        client.set_cond(quest.quest_id, step.cond_to)
                        client.put_item(essence.id, essence.id, essence.count)

                controller.combat.engage = engage
                complete, note = await _do_kill(controller, quest, step, lambda: False)
                self.assertTrue(complete, note)
                expected = [target.object_id] if already_fighting else [attacker.object_id, target.object_id]
                self.assertEqual(selected, expected)
                self.assertFalse(neutral.is_dead)
                self.assertEqual(controller.assist_target, 0)
                self.assertEqual(client.world.item_count(essence.id), essence.count)

    async def test_hunt_chases_only_sources_of_remaining_trial_materials(self):
        quests = load_quests()
        cases = (
            (218, "pushkin_materials", 3163, 20176),
            (218, "adonius_materials", 3165, 20145),
            (219, "collect_belladonna_materials", 3179, 20233),
            (219, "collect_pixy_skulls", 3197, 20582),
            (220, "collect_vokian_materials", 3205, 20563),
            (220, "voltar_heads", 3222, 27081),
            (220, "collect_timak_tamlin", 3218, 20602),
            (221, "bright_materials", 3266, 20228),
            (223, "groot_materials", 3288, 20158),
            (224, "collect_bow_materials", 3302, 20551),
        )
        for quest_id, step_id, missing_item, expected_mob in cases:
            with self.subTest(quest_id=quest_id, step_id=step_id):
                quest = quests[quest_id]
                step = next(step for step in quest.steps if step.id == step_id)
                client, controller = make_controller(quest.source_class_ids[0], 40)
                client.set_cond(quest.quest_id, step.cond_from)
                expected = next(item for item in step.drop_items if item.id == missing_item)
                for item in step.drop_items:
                    if item.id != missing_item:
                        client.put_item(item.id, item.id, item.count)
                client.spawn(100, expected_mob, 180)
                closer = next(npc_id for npc_id in step.mob_ids if npc_id not in expected.from_mob_ids)
                client.spawn(101, closer, 70)
                chosen = []

                async def engage(mob, skills, *, threats, single_target):
                    chosen.append(mob.npc_id)
                    client.die(mob.object_id)
                    client.put_item(expected.id, expected.id, expected.count)
                    client.set_cond(quest.quest_id, step.cond_to)

                controller.combat.engage = engage
                complete, note = await _do_kill(controller, quest, step, lambda: False)
                self.assertTrue(complete, note)
                self.assertEqual(chosen, [expected_mob])

    async def test_q218_uses_the_surface_for_acid_after_both_dragon_materials_are_ready(self):
        quest = load_quests()[218]
        steps = {step.id: step for step in quest.steps}
        dragon = steps["pushkin_materials"]
        ants = steps["pushkin_ant_acid"]
        ore, talon = dragon.drop_items
        acid, = ants.drop_items
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        client.set_cond(quest.quest_id, dragon.cond_from)
        client.put_item(ore.id, ore.id, ore.count)
        client.put_item(talon.id, talon.id, talon.count - 1)
        client.put_item(acid.id, acid.id, acid.count - 1)
        self.assertEqual(_eligible_step(controller, quest)[0], dragon)
        client.put_item(talon.id, talon.id, talon.count)
        self.assertEqual(_eligible_step(controller, quest)[0], ants)

        approaches = []

        def approach(_controller, x, y, z, _abort, *, stop_at):
            self.assertEqual((x, y, z), ants.hunt_approach)
            self.assertEqual(stop_at, 220)
            self.assertFalse(client.world.sitting)
            approaches.append((x, y, z))
            client.world.sync_actor_position(client.world.me.object_id, x, y, z)
            if len(approaches) == 1:
                client.spawn(100, 20087, x + 40, y, z)
            else:
                controller.combat._target_retry_at.pop(100, None)
            return True, ""

        def kills(oid):
            self.assertEqual(oid, 100)
            if len(approaches) == 1:
                x, y, z = ants.hunt_approach
                client.world.sync_actor_position(client.world.me.object_id, x + 315, y, z)
                client.world.sitting = True
                controller.combat._defer_target(oid)
                return
            client.die(oid)
            client.put_item(acid.id, acid.id, acid.count)
            client.set_cond(quest.quest_id, ants.cond_to)

        client.on_hit = kills
        with patch("l2bot.ai.quester._travel_for_quest", new_callable=AsyncMock, side_effect=approach) as travel:
            self.assertEqual(await _run_step(controller, quest, ants, lambda: False), (True, ""))
            self.assertEqual(travel.await_count, 2)
        self.assertEqual(controller.cond(quest), ants.cond_to)

    async def test_q218_keeps_a_confirmed_attacker_at_the_edge_of_the_hunt_area(self):
        quest = load_quests()[218]
        step = next(step for step in quest.steps if step.id == "pushkin_ant_acid")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        client.set_cond(quest.quest_id, step.cond_from)
        x, y, z = step.hunt_approach
        world = client.world
        radius = controller.combat.hunt.radius
        world.sync_actor_position(world.me.object_id, x, y, z)
        opponent = client.spawn(100, 20087, x + 40, y, z)
        strikes = []
        award, = step.drop_items

        def hit(oid):
            self.assertEqual(oid, opponent.object_id)
            strikes.append(oid)
            if len(strikes) == 1:
                world.sync_actor_position(world.me.object_id, x + radius - 20, y, z)
                world.sync_actor_position(oid, x + radius + 20, y, z)
                client.start_combat(oid)
            else:
                client.die(oid)
                client.put_item(award.id, award.id, award.count)
                client.set_cond(quest.quest_id, step.cond_to)

        client.on_hit = hit
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        self.assertEqual(strikes, [opponent.object_id, opponent.object_id])

    async def test_q216_follows_valkon_after_payment_and_uses_altran_after_a_reconnect(self):
        quest = load_quests()[216]
        steps = {step.id: step for step in quest.steps}
        accept = steps["accept"]
        recommendation = accept.give_items[0]
        fee = accept.take_items[0]
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.put_item(fee.id, fee.id, fee.count)
        self.assertEqual(_eligible_step(controller, quest)[0], accept)
        valkon = quest.npc(accept.npc_id)
        oid = 100
        world.sync_actor_position(world.me.object_id, valkon.x + 90, valkon.y, valkon.z)
        client.spawn(oid, valkon.id, valkon.x, valkon.y, valkon.z, attackable=False)
        menu = f"npc_{oid}_Quest"
        entry = f"Quest {quest.script}"
        pages = ("30103-04.htm", "30103-05.htm", "30103-06.htm", "30103-06a.htm", "30103-06b.htm", accept.dialog_bypass)
        commands = [menu, entry, *(f"{entry} {page}" for page in pages)]

        def show_link(command):
            client.page(oid, f'<a action="bypass -h {command}">Continue</a>')

        def click(command):
            if command == f"{entry} 30103-06.htm":
                self.assertEqual(world.item_count(fee.id), fee.count)
                world.remove_inventory(fee.id)
                client.put_item(recommendation.id, recommendation.id)
                client.set_cond(quest.quest_id, 1)
            elif command == commands[-1]:
                client.set_cond(quest.quest_id, accept.cond_to)
                return
            show_link(commands[commands.index(command) + 1])

        client.on_action = lambda _: show_link(menu)
        client.on_bypass = click
        self.assertEqual(await _run_step(controller, quest, accept, lambda: False), (True, ""))
        self.assertEqual([event[1] for event in client.events if event[0] == "bypass"], commands)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "collect_mandragora_berry")

        resumed, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        resumed.set_cond(quest.quest_id, 1)
        resumed.put_item(recommendation.id, recommendation.id)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "ask_altran_about_berry_alternative")
        resumed.set_cond(quest.quest_id, 2)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "ask_valkon_after_altran")

    async def test_q216_finishes_the_norman_dialogue_after_the_keys_are_consumed(self):
        quest = load_quests()[216]
        step = next(step for step in quest.steps if step.id == "turn_in_keys_to_norman")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, step.cond_from)
        keys = step.take_items[0].id
        required_count = step.prerequisites["total_item_count"]["min"]
        client.put_item(keys, keys, required_count)
        self.assertEqual(_eligible_step(controller, quest)[0], step)
        listing = step.give_items[0].id
        npc = quest.npc(step.npc_id)
        world.sync_actor_position(world.me.object_id, npc.x + 90, npc.y, npc.z)
        npc_oid = 100
        client.spawn(npc_oid, npc.id, npc.x, npc.y, npc.z, attackable=False)
        menu = f"npc_{npc_oid}_Quest"
        entry = f"Quest {quest.script}"
        commands = [menu, entry, *(f"{entry} {page}" for page in ("30210-08.htm", "30210-09.htm", step.dialog_bypass))]

        def show_link(command):
            client.page(npc_oid, f'<a action="bypass -h {command}">Continue</a>')

        def click(command):
            if command == entry:
                self.assertEqual(world.item_count(keys), required_count)
                world.remove_inventory(keys)
            index = commands.index(command)
            if index == len(commands) - 1:
                client.put_item(listing, listing)
            else:
                show_link(commands[index + 1])

        client.on_action = lambda _: show_link(menu)
        client.on_bypass = click
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        self.assertEqual([event[1] for event in client.events if event[0] == "bypass"], commands)
        self.assertEqual(world.item_count(keys), 0)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "collect_normans_components")

    def test_q214_continues_to_casian_after_receiving_valkons_chapter(self):
        quest = load_quests()[214]
        steps = {step.id: step for step in quest.steps}
        path = next(path for path in load_class_paths() if path.target_slug == "sorcerer")

        for cond, suffix in ((26, ""), (27, "_after_casian")):
            with self.subTest(cond=cond):
                client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
                client.set_cond(quest.quest_id, cond)
                request = steps[f"get_valkons_request{suffix}"]
                crystal = steps[f"exchange_request_for_second_crystal{suffix}"]
                chapter = steps[f"receive_second_scripture_from_valkon{suffix}"]
                casian = steps[f"accept_casians_collection_{cond}"]
                chapter_id = chapter.give_items[0].id
                for item in {*request.prerequisites["must_have_items"], *casian.prerequisites["must_have_items"]} - {chapter_id}:
                    client.put_item(item, item)

                self.assertEqual(_eligible_step(controller, quest)[0], request)
                request_id = request.give_items[0].id
                client.put_item(request_id, request_id)
                self.assertEqual(_eligible_step(controller, quest)[0], crystal)
                client.world.remove_inventory(request_id)
                crystal_id = crystal.give_items[0].id
                client.put_item(crystal_id, crystal_id)
                self.assertEqual(_eligible_step(controller, quest)[0], chapter)
                client.world.remove_inventory(crystal_id)
                client.put_item(chapter_id, chapter_id)
                self.assertEqual(_eligible_step(controller, quest)[0], casian)
                client.put_item(request_id, request_id)
                self.assertEqual(_eligible_step(controller, quest)[0], casian)

    def test_q217_collects_each_spirit_before_starting_the_other_hunt(self):
        quest = load_quests()[217]
        steps = {step.id: step for step in quest.steps}
        path = next(path for path in load_class_paths() if path.target_slug == "bishop")
        client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
        client.set_cond(quest.quest_id, steps["spawn_actea"].cond_from)
        order = steps["take_asterios_order"].give_items[0]
        client.put_item(order.id, order.id, order.count)

        for object_id, (spawner_id, gather_id) in enumerate((
            ("spawn_actea", "collect_actea_seed"),
            ("spawn_luell", "collect_luell_breath"),
        ), start=10):
            self.assertEqual(_eligible_step(controller, quest)[0].id, spawner_id)
            spirit = client.spawn(object_id, steps[spawner_id].script_spawns[0], 100)
            self.assertEqual(_eligible_step(controller, quest)[0].id, gather_id)

            drop = steps[gather_id].drop_items[0]
            client.put_item(drop.id, drop.id, drop.count)
            client.die(spirit.object_id)

        client.set_cond(quest.quest_id, steps["get_elf_scroll"].cond_from)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "get_elf_scroll")

    def test_q216_allows_either_exchange_order_after_the_intermediate_items_are_spent(self):
        quest = load_quests()[216]
        steps = {step.id: step for step in quest.steps}
        for first, second, hunt in (
            ("receive_gems_before_deco_beads", "receive_deco_beads_after_gems", "gather_amber_beads"),
            ("receive_deco_beads_before_gems", "receive_gems_after_deco_beads", "collect_normans_components"),
        ):
            with self.subTest(first=first):
                client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
                opening, conclusion = steps[first], steps[second]
                client.set_cond(quest.quest_id, opening.cond_from)
                for requirement in opening.prerequisites["must_have_items"]:
                    item, count = (requirement["id"], requirement["count"]) if isinstance(requirement, dict) else (requirement, 1)
                    client.put_item(item, item, count)
                for item in opening.take_items:
                    if not client.world.item_count(item.id):
                        client.put_item(item.id, item.id)
                self.assertEqual(_eligible_step(controller, quest)[0], opening)

                for item in opening.take_items:
                    client.world.remove_inventory(item.id)
                for item in opening.give_items:
                    client.put_item(item.id, item.id, item.count)
                for item in conclusion.take_items:
                    if item.id not in {drop.id for drop in steps[hunt].drop_items}:
                        client.put_item(item.id, item.id)
                self.assertEqual(_eligible_step(controller, quest)[0].id, hunt)
                for drop in steps[hunt].drop_items:
                    if not drop.optional:
                        client.put_item(drop.id, drop.id, drop.count)
                self.assertEqual(_eligible_step(controller, quest)[0], conclusion)

    @requires_acis_datapack
    async def test_q216_learns_ring_recipe_and_resumes_partial_crafting(self):
        quest = load_quests()[216]
        step = next(step for step in quest.steps if step.id == "craft_journeyman_rings")
        recipe = next(r for r in load_recipes().values() if r.scroll_id == step.recipe_scroll_id)
        rings = step.give_items[0]
        self.assertEqual(recipe.product_id, rings.id)
        self.assertEqual(dict(recipe.ingredients), {item.id: item.count // rings.count for item in step.take_items})
        cases = (
            (54, 0, 4 * recipe.mp + recipe.mp // 2, 4 * recipe.mp + recipe.mp // 2, 1),
            (56, 3, recipe.mp, 2 * recipe.mp, 2),
        )
        for class_id, held, initial_mp, max_mp, expected_rests in cases:
            with self.subTest(class_id=class_id, rings_already_held=held):
                client, controller = make_controller(class_id, 40)
                world = client.world
                client.set_cond(quest.quest_id, step.cond_from)
                client.put_item(recipe.scroll_id, recipe.scroll_id)
                if held:
                    client.put_item(rings.id, rings.id, held)
                for item_id, amount in recipe.ingredients:
                    client.put_item(item_id, item_id, amount * (rings.count - held))
                world.me.mp, world.me.max_mp = initial_mp, max_mp
                book: set[int] = set()
                craft_times: list[float] = []
                learn = client.use_item

                async def learn_recipe(oid):
                    self.assertEqual(oid, recipe.scroll_id)
                    await learn(oid)
                    book.add(recipe.id)
                    world.remove_inventory(oid)

                async def create(recipe_id):
                    craft_times.append(client.clock())
                    self.assertEqual(recipe_id, recipe.id)
                    self.assertFalse(world.sitting)
                    self.assertGreaterEqual(world.me.mp, recipe.mp)
                    world.me.mp -= recipe.mp
                    for item_id, amount in recipe.ingredients:
                        self.assertGreaterEqual(world.item_count(item_id), amount)
                        client.put_item(item_id, item_id, world.item_count(item_id) - amount)
                    client.put_item(rings.id, rings.id, world.item_count(rings.id) + recipe.product_count)

                def recover_mp():
                    if world.sitting:
                        world.me.mp = min(world.me.max_mp, world.me.mp + max(1, recipe.mp // 10))

                client.use_item = AsyncMock(side_effect=learn_recipe)
                client.request_recipe_book = AsyncMock(side_effect=lambda dwarven: frozenset(book))
                client.refresh_inventory = AsyncMock(return_value=True)
                client.make_recipe = AsyncMock(side_effect=create)
                client.on_sleep = recover_mp
                self.assertEqual(_eligible_step(controller, quest)[0].id, step.id)
                ok, note = await _run_step(controller, quest, step, lambda: False)
                self.assertTrue(ok, note)
                client.use_item.assert_awaited_once_with(recipe.scroll_id)
                self.assertEqual(client.make_recipe.await_count, rings.count - held)
                for previous, following in zip(craft_times, craft_times[1:]):
                    self.assertGreaterEqual(following - previous, 2.0)
                self.assertEqual(world.item_count(rings.id), rings.count)
                self.assertEqual(client.events.count(("sit",)), expected_rests)
                self.assertEqual(_eligible_step(controller, quest)[0].id, "finish_with_valkon")

    @requires_acis_datapack
    async def test_q221_crafts_the_key_before_opening_the_titan_box(self):
        quest = load_quests()[221]
        step = next(step for step in quest.steps if step.id == "craft_titan_key")
        recipe = next(recipe for recipe in load_recipes().values() if recipe.scroll_id == step.recipe_scroll_id)
        self.assertEqual(dict(recipe.ingredients), {item.id: item.count for item in step.take_items})
        self.assertEqual(recipe.product_id, step.give_items[0].id)
        client, controller = make_controller(54, 40, "bounty_hunter")
        world = client.world
        client.set_cond(quest.quest_id, step.cond_from)
        world.me.mp = recipe.mp
        for item_id, count in recipe.ingredients:
            client.put_item(item_id, item_id, count)

        async def create(recipe_id):
            self.assertEqual(recipe_id, recipe.id)
            for item_id, _ in recipe.ingredients:
                world.remove_inventory(item_id)
            client.put_item(recipe.product_id, recipe.product_id, recipe.product_count)

        client.request_recipe_book = AsyncMock(return_value=frozenset({recipe.id}))
        client.refresh_inventory = AsyncMock(return_value=True)
        client.make_recipe = AsyncMock(side_effect=create)
        self.assertEqual(_eligible_step(controller, quest)[0].id, step.id)
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        self.assertEqual(_eligible_step(controller, quest)[0].id, "open_titan_box")
        client.make_recipe.assert_awaited_once_with(recipe.id)

    def test_cond_one_trials_resume_from_the_inventory_after_economy_and_hunt_exchanges(self):
        cases = (
            (221, "all_four_testimonies", "parman_nikola_letter", (1867, 57)),
            (231, "all_recommendations", "receive_mark", ()),
            (232, "all_tribal_offerings", "receive_bear_fang_necklace", (1341, 57)),
            (233, "all_ancestor_remains", "receive_vendetta_totem", ()),
        )
        for quest_id, transition_id, following_step, ordinary_supplies in cases:
            with self.subTest(quest=quest_id):
                quest = load_quests()[quest_id]
                transition = next(step for step in quest.steps if step.id == transition_id)
                accept = next(step for step in quest.steps if step.id == "accept")
                steps = [step for step in quest.steps if step.cond_from == transition.cond_from
                         and step.id != transition.id and not step.optional]
                client, controller = make_controller(quest.source_class_ids[0], 40)
                world = client.world
                client.set_cond(quest_id, transition.cond_from)
                for item in accept.give_items:
                    client.put_item(item.id, item.id, item.count)
                for step in steps:
                    for item in step.take_items:
                        if item.id in ordinary_supplies:
                            client.put_item(item.id, item.id, item.count)

                for step in steps:
                    with self.subTest(step=step.id):
                        self.assertEqual(_eligible_step(controller, quest)[0], step)
                        if step.id == "start_balanki_branch":
                            controller._observed_steps.add((quest_id, step.id))
                        for item in step.take_items:
                            remaining = world.item_count(item.id) - item.count if item.count > 0 else 0
                            if remaining > 0:
                                client.put_item(item.id, item.id, remaining)
                            else:
                                world.remove_inventory(item.id)
                        for item in (*step.give_items, *step.drop_items):
                            client.put_item(item.id, item.id, item.count)

                client.set_cond(quest_id, transition.cond_to)
                self.assertEqual(_eligible_step(controller, quest)[0].id, following_step)

    async def test_q231_accepts_balankis_followup_without_local_observed_state(self):
        quest = load_quests()[231]
        step = next(step for step in quest.steps if step.id == "start_balanki_branch")
        client, controller = make_controller(quest.source_class_ids[0], 40)
        client.set_cond(quest.quest_id, step.cond_from)
        npc = quest.npc(step.npc_id)
        client.world.sync_actor_position(client.world.me.object_id, npc.x + 90, npc.y, npc.z)
        npc_oid = 100
        client.spawn(npc_oid, npc.id, npc.x, npc.y, npc.z, attackable=False)
        client.on_action = lambda _: client.page(npc_oid, "<html><body>Elder Balanki.</body></html>")
        ok, _ = await _run_step(controller, quest, step, lambda: False)
        self.assertFalse(ok)
        self.assertEqual(_eligible_step(controller, quest)[0], step)
        client.on_action = lambda _: client.page(
            npc_oid, "<html><body>Have you met with Croto, the leader of the Orcs?</body></html>",
        )
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        self.assertEqual(_eligible_step(controller, quest)[0].id, "receive_kamuru_picture")
        self.assertFalse(any(event[0] == "bypass" for event in client.events))

    async def test_q224_keeps_hunting_until_kadesh_spawns_then_equips_quest_bow(self):
        quest = load_quests()[224]
        summon = next(step for step in quest.steps if step.id == "summon_kadesh")
        fight = next(step for step in quest.steps if step.id == "kadesh_with_bow")
        client, controller = make_controller(quest.source_class_ids[0], 40)
        world = client.world
        client.set_cond(quest.quest_id, summon.cond_from)
        bow = fight.prerequisites["equipped_right_hand_item_id"]
        client.put_item(bow, bow)
        self.assertEqual(_eligible_step(controller, quest)[0], summon)
        blood = summon.take_items[0].id
        client.put_item(blood, blood, 120)
        lizard = summon.mob_ids[0]
        kadesh = summon.script_spawns[0]
        client.spawn(100, lizard, 70)
        defeated = []

        async def engage(mob, skills, *, threats, single_target):
            defeated.append(mob.npc_id)
            client.die(mob.object_id)
            if mob.npc_id == lizard:
                if world.item_count(blood) == 120:
                    client.put_item(blood, blood, 121)
                    client.spawn(101, lizard, 70)
                else:
                    world.remove_inventory(blood)
                    client.spawn(102, kadesh, 70)
                    client.start_combat(102)
                await client.sleep(130.0)
            else:
                self.assertEqual(mob.npc_id, kadesh)
                self.assertEqual(world.right_hand_item_id, bow)
                client.put_item(fight.drop_items[0].id, fight.drop_items[0].id)
                client.set_cond(quest.quest_id, fight.cond_to)

        async def equip(oid):
            world.right_hand_item_id = world.inventory[oid].item_id

        controller.combat.engage = engage
        client.use_item = AsyncMock(side_effect=equip)
        self.assertEqual(await _run_step(controller, quest, summon, lambda: False), (True, ""))
        self.assertEqual(world.item_count(blood), 0)
        self.assertEqual(_eligible_step(controller, quest)[0], fight)
        self.assertTrue(controller.combat.is_fighting())
        self.assertEqual(await _run_step(controller, quest, fight, lambda: False), (True, ""))
        client.use_item.assert_awaited_once_with(bow)
        self.assertEqual(defeated, [lizard, lizard, kadesh])
        self.assertEqual(_eligible_step(controller, quest)[0].id, "hamil_finish")

    async def test_q224_defends_with_quest_bow_when_kadesh_attacks_after_login(self):
        quest = load_quests()[224]
        fight = next(step for step in quest.steps if step.id == "kadesh_with_bow")
        client, controller = make_controller(22, 40, "silver_ranger")
        client.set_cond(quest.quest_id, fight.cond_from)
        kadesh = client.spawn(11, fight.mob_ids[0], 70)
        client.start_combat(kadesh.object_id)
        bow = fight.prerequisites["equipped_right_hand_item_id"]
        client.put_item(bow, bow)

        async def equip(oid):
            client.world.right_hand_item_id = client.world.inventory[oid].item_id

        async def attack(target, *args, **kwargs):
            self.assertEqual(target, kadesh)
            self.assertEqual(client.world.right_hand_item_id, bow)

        client.use_item = AsyncMock(side_effect=equip)
        controller.combat.engage = AsyncMock(side_effect=attack)
        self.assertTrue(await controller._defend_pending_step())
        client.use_item.assert_awaited_once_with(bow)
        controller.combat.engage.assert_awaited_once()

    def test_q220_resumes_each_scepter_branch_from_the_current_items(self):
        quest = load_quests()[220]
        steps = {step.id: step for step in quest.steps}
        branches = (
            ("kasman_driko_letter", "driko_contract", "", "driko_husks", "driko_scepter"),
            ("kasman_burai_letter", "burai_guards", "burai_respawn_guards", "burai_heads", "burai_scepter"),
            ("kasman_harak_letter", "", "", "", "harak_scepter"),
            ("manakia_voltar_letter", "voltar_sons", "voltar_respawn_sons", "voltar_heads", "voltar_scepter"),
            ("manakia_kepra_letter", "kepra_guards", "kepra_respawn_guards", "kepra_heads", "kepra_scepter"),
        )
        client, controller = make_controller(quest.source_class_ids[0], 40)
        world = client.world
        all_scepters = steps["all_five_scepters"]
        client.set_cond(quest.quest_id, all_scepters.cond_from)
        order = steps[branches[0][0]].prerequisites["required_item_id"]
        client.put_item(order, order)

        for letter_id, prepare_id, respawn_id, hunt_id, exchange_id in branches:
            with self.subTest(exchange=exchange_id):
                letter = steps[letter_id]
                self.assertEqual(_eligible_step(controller, quest)[0], letter)
                for item in letter.give_items:
                    client.put_item(item.id, item.id, item.count)

                if prepare_id:
                    prepare = steps[prepare_id]
                    self.assertEqual(_eligible_step(controller, quest)[0], prepare)
                    for item in prepare.take_items:
                        world.remove_inventory(item.id)
                    for item in prepare.give_items:
                        client.put_item(item.id, item.id, item.count)

                    if respawn_id:
                        respawn = steps[respawn_id]
                        self.assertEqual(_eligible_step(controller, quest)[0], respawn)
                        npc = quest.npc(respawn.npc_id)
                        for mob_id in respawn.script_spawns:
                            client.spawn(mob_id, mob_id, npc.x, npc.y, npc.z)
                    hunt = steps[hunt_id]
                    self.assertEqual(_eligible_step(controller, quest)[0], hunt)
                    for item in hunt.drop_items:
                        self.assertEqual(_eligible_step(controller, quest)[0], hunt)
                        client.put_item(item.id, item.id, item.count)
                    for item in hunt.take_items:
                        world.remove_inventory(item.id)

                exchange = steps[exchange_id]
                self.assertEqual(_eligible_step(controller, quest)[0], exchange)
                for item in exchange.take_items:
                    world.remove_inventory(item.id)
                for item in exchange.give_items:
                    client.put_item(item.id, item.id, item.count)

        client.set_cond(quest.quest_id, all_scepters.cond_to)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "chianta_hunt_orders")

    def test_preserve_completed_exchanges_when_the_server_consumes_the_start_item(self):
        cases = (
            (219, 17, (
                ("pixy_garnet", ("collect_pixy_skulls",), "pixy_dust"),
                ("treant_seed", ("collect_willow_leaf",), "treant_sap"),
            ), 17, "arkenia_letter"),
            (228, 5, (
                ("receive_undine_charm", ("collect_dazzling_drops",), "receive_tone_of_water"),
                ("receive_salamander_charm", ("collect_flame_crystals",), "receive_tone_of_fire"),
                ("receive_sylph_charm", tuple(f"collect_wind_component_{i}" for i in (1, 2, 3)), "receive_tone_of_wind"),
                ("receive_serpent_charm", tuple(f"collect_earth_component_{i}" for i in (1, 2, 3)), "receive_tone_of_earth"),
            ), 6, "receive_mark"),
        )
        for qid, cond, branches, end_cond, final_step in cases:
            with self.subTest(quest=qid):
                quest = load_quests()[qid]
                steps = {step.id: step for step in quest.steps}
                client, controller = make_controller(quest.source_class_ids[0], 40)
                client.set_cond(qid, cond)
                for start_id, hunts, turn_in in branches:
                    self.assertEqual(_eligible_step(controller, quest)[0].id, start_id)
                    for item in steps[start_id].give_items:
                        client.put_item(item.id, item.id, item.count)
                    for hunt_id in hunts:
                        self.assertEqual(_eligible_step(controller, quest)[0].id, hunt_id)
                        for item in steps[hunt_id].drop_items:
                            client.put_item(item.id, item.id, item.count)
                    exchange = steps[turn_in]
                    self.assertEqual(_eligible_step(controller, quest)[0], exchange)
                    for item in exchange.take_items:
                        client.world.remove_inventory(item.id)
                    for item in exchange.give_items:
                        client.put_item(item.id, item.id, item.count)
                client.set_cond(qid, end_cond)
                self.assertEqual(_eligible_step(controller, quest)[0].id, final_step)

    def test_q230_collects_the_items_for_the_active_lara_list(self):
        quest = load_quests()[230]
        by_id = {step.id: step for step in quest.steps}
        for cond in (2, 3):
            for variant in range(1, 6):
                with self.subTest(cond=cond, variant=variant):
                    client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
                    client.set_cond(quest.quest_id, cond)
                    exchange = by_id[f"exchange_lara_{variant}_at_{cond}"]
                    collect_first = by_id[f"collect_lara_{variant}_1_at_{cond}"]
                    collect_second = by_id[f"collect_lara_{variant}_2_at_{cond}"]
                    listing = exchange.take_items[0]
                    first, second = collect_first.drop_items[0], collect_second.drop_items[0]
                    client.put_item(listing.id, listing.id)
                    self.assertEqual(_eligible_step(controller, quest)[0], collect_first)
                    client.put_item(first.id, first.id, first.count)
                    client.put_item(second.id, second.id, second.count - 1)
                    self.assertEqual(_eligible_step(controller, quest)[0], collect_second)
                    client.put_item(second.id, second.id, second.count)
                    self.assertEqual(_eligible_step(controller, quest)[0], exchange)

    async def test_q230_repeats_lara_only_when_cards_and_duel_progress_are_exhausted(self):
        quest = load_quests()[230]
        by_id = {step.id: step for step in quest.steps}
        repeat = by_id["receive_next_lara_list"]
        prepare = by_id["prepare_duel_almors"]
        begin = by_id["begin_duel_almors"]
        win = by_id["win_duel_almors"]
        receive = by_id["receive_arcana_almors"]
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, repeat.cond_from)
        controller._observed_steps.add((quest.quest_id, repeat.id))
        self.assertEqual(_eligible_step(controller, quest)[0], repeat)

        lara = quest.npc(repeat.npc_id)
        world.sync_actor_position(world.me.object_id, lara.x + 90, lara.y, lara.z)
        npc_oid = 100
        client.spawn(npc_oid, lara.id, lara.x, lara.y, lara.z, attackable=False)
        command = f"Quest {quest.script} {repeat.dialog_bypass}"

        def show_page(_):
            client.page(npc_oid, f'<a action="bypass -h {command}">continue</a>')

        client.on_action = show_page
        ok, _ = await _run_step(controller, quest, repeat, lambda: False)
        self.assertFalse(ok)
        self.assertEqual(_eligible_step(controller, quest)[0], repeat)

        list_id = repeat.give_any_item_ids[-1]

        def give_list(bypass):
            self.assertEqual(bypass, command)
            client.put_item(list_id, list_id)

        client.on_bypass = give_list
        self.assertEqual(await _run_step(controller, quest, repeat, lambda: False), (True, ""))
        self.assertEqual(_eligible_step(controller, quest)[0].id, "collect_lara_5_1_at_3")

        world.remove_inventory(list_id)
        card = prepare.take_items[0].id
        starting = begin.take_items[0].id
        progress = win.take_items[0].id
        victory = receive.take_items[0].id
        arcana = receive.give_items[0].id
        client.put_item(card, card)
        self.assertEqual(_eligible_step(controller, quest)[0], prepare)
        client.put_item(starting, starting)
        self.assertTrue(begin.optional)
        self.assertEqual(_eligible_step(controller, quest)[0], win)
        world.remove_inventory(starting)
        client.put_item(progress, progress)
        self.assertEqual(_eligible_step(controller, quest)[0], win)
        world.remove_inventory(progress)
        world.remove_inventory(card)
        client.put_item(victory, victory)
        self.assertEqual(_eligible_step(controller, quest)[0], receive)
        world.remove_inventory(victory)
        client.put_item(arcana, arcana)
        self.assertEqual(_eligible_step(controller, quest)[0], repeat)
        self.assertEqual(await _run_step(controller, quest, repeat, lambda: False), (True, ""))

    @requires_acis_datapack
    async def test_q230_stops_travel_when_the_current_lara_material_arrives(self):
        quest = load_quests()[230]
        step = next(s for s in quest.steps if s.id == "collect_lara_3_1_at_3")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        client.set_cond(quest.quest_id, step.cond_from)
        list_id, = step.prerequisites["must_have_items"]
        client.put_item(list_id, list_id)
        material, = step.drop_items

        async def travel(current_controller, x, y, z, aborting, *, stop_at):
            self.assertIs(current_controller, controller)
            self.assertFalse(aborting())
            client.put_item(material.id, material.id, material.count)
            self.assertTrue(aborting())
            return False, "Квест прерван."

        with patch("l2bot.ai.quester._travel_for_quest", side_effect=travel) as moving:
            self.assertEqual(await _do_kill(controller, quest, step, lambda: False), (True, ""))
        moving.assert_awaited_once()

    async def test_q230_prepares_a_rematch_through_the_published_challenge_link(self):
        quest = load_quests()[230]
        prepare = next(step for step in quest.steps if step.id == "prepare_duel_belthus")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, prepare.cond_from)
        card, foul, defeat = prepare.take_items
        fight = next(step for step in quest.steps if step.id == "win_duel_belthus")
        active = fight.summon_duel_active_item_id
        starting = prepare.give_items[0]
        for opponent in ("almors", "camoniell"):
            earlier = next(step for step in quest.steps if step.id == f"receive_arcana_{opponent}")
            reward = earlier.give_items[0]
            client.put_item(reward.id, reward.id)
        client.put_item(card.id, card.id)
        client.put_item(active, active)
        self.assertEqual(_eligible_step(controller, quest)[0], fight)
        for loss in (foul, defeat):
            client.put_item(loss.id, loss.id)
            self.assertEqual(_eligible_step(controller, quest)[0], prepare)
            world.remove_inventory(loss.id)
        client.put_item(defeat.id, defeat.id)
        npc = quest.npc(prepare.npc_id)
        world.sync_actor_position(world.me.object_id, npc.x + 90, npc.y, npc.z)
        oid = 100
        client.spawn(oid, npc.id, npc.x, npc.y, npc.z, attackable=False)
        challenge = f"Quest {quest.script} {prepare.dialog_via[0]}"
        confirm = f"Quest {quest.script} {prepare.dialog_bypass}"
        client.on_action = lambda _: client.page(oid, f'<a action="bypass -h {challenge}">I demand a rematch!</a>')

        def click(command):
            if command == challenge:
                client.page(oid, f'<a action="bypass -h {confirm}">Begin the battle</a>')
            elif command == confirm:
                world.remove_inventory(card.id)
                world.remove_inventory(defeat.id)
                client.put_item(starting.id, starting.id)

        client.on_bypass = click
        self.assertEqual(await _run_step(controller, quest, prepare, lambda: False), (True, ""))
        self.assertEqual([event for event in client.events if event[0] == "bypass"],
                         [("bypass", challenge), ("bypass", confirm)])
        self.assertEqual(world.item_count(defeat.id), 0)
        self.assertEqual(world.item_count(active), 1)
        self.assertIs(_eligible_step(controller, quest)[0], fight)

        target = client.spawn(10, fight.mob_ids[0], world.me.x + 90, world.me.y, world.me.z)
        target.hp = target.max_hp = 100
        world.pet = PetState(11, PetKind.SERVITOR, hp=100, max_hp=100)
        victory = fight.drop_items[0]

        def command(action):
            if action == op.PET_ATTACK:
                self.assertEqual(world.target_id, target.object_id)
                self.assertEqual(world.item_count(starting.id), 1)
                world.remove_inventory(starting.id)
                world.remove_inventory(active)
                client.put_item(victory.id, victory.id, victory.count)
                client.die(target.object_id)

        client.pet_action = AsyncMock(side_effect=command)
        self.assertEqual(await _run_step(controller, quest, fight, lambda: False), (True, ""))
        self.assertEqual([call.args[0] for call in client.pet_action.await_args_list], [op.PET_ATTACK, op.PET_STOP])

    @requires_acis_datapack
    async def test_q230_all_six_duels_use_the_same_servitor_until_the_victory_crystal(self):
        quest = load_quests()[230]
        for step in (s for s in quest.steps if s.summon_duel_active_item_id):
            with self.subTest(step=step.id):
                client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
                world = client.world
                client.set_cond(quest.quest_id, step.cond_from)
                active = step.summon_duel_active_item_id
                starting = next(item for item in step.prerequisites["required_any_items"] if item != active)
                victory = step.drop_items[0]
                client.put_item(starting, starting)
                self.assertEqual(_eligible_step(controller, quest)[0], step)
                (x, y, z), *_ = spawn_search_points(set(step.mob_ids), (0, 0, 0))
                world.sync_actor_position(world.me.object_id, x + 90, y, z)
                opponent = client.spawn(10, step.mob_ids[0], x, y, z)
                opponent.hp = opponent.max_hp = 100
                world.pet = PetState(11, PetKind.SERVITOR, hp=100, max_hp=100)

                def command(action):
                    if action == op.PET_ATTACK:
                        self.assertEqual(world.target_id, opponent.object_id)
                        self.assertEqual(world.pet.object_id, 11)
                        self.assertEqual(opponent.hp, opponent.max_hp)
                        world.remove_inventory(starting)
                        client.put_item(active, active)

                reward_at = None

                def resolve():
                    nonlocal reward_at
                    if not world.item_count(active):
                        return
                    self.assertEqual(world.pet.object_id, 11)
                    if reward_at is None:
                        client.die(opponent.object_id)
                        reward_at = client.clock() + 4.0
                    elif client.clock() >= reward_at:
                        world.remove_inventory(active)
                        client.put_item(victory.id, victory.id, victory.count)

                client.pet_action = AsyncMock(side_effect=command)
                client.on_sleep = resolve
                self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
                self.assertEqual([call.args[0] for call in client.pet_action.await_args_list],
                                 [op.PET_ATTACK, op.PET_STOP])
                self.assertEqual(client.events, [("action", opponent.object_id)])
                self.assertEqual(controller.assist_target, 0)
                self.assertIsNone(controller._summon_duel)

    async def test_q230_waits_for_the_sent_summon_during_the_trainers_cast(self):
        quest = load_quests()[230]
        step = next(s for s in quest.steps if s.id == "win_duel_almors")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, step.cond_from)
        active = step.summon_duel_active_item_id
        starting = next(item for item in step.prerequisites["required_any_items"] if item != active)
        victory = step.drop_items[0]
        client.put_item(starting, starting)
        summon_id = 1111
        client.learn(summon_id)
        stats = skill_combat_stats(summon_id, 1)
        world.me.mp = max(world.me.mp, stats.mp)
        client.put_item(stats.item_id, stats.item_id, stats.item_count)
        x, y, z = world.me.x, world.me.y, world.me.z
        opponent = client.spawn(10, step.mob_ids[0], x + 90, y, z)
        opponent.hp = opponent.max_hp = 100
        original_cast = client.use_skill

        async def cast(skill_id, **options):
            await original_cast(skill_id, **options)
            client.start_combat(opponent.object_id)

        def observe():
            if world.pet is None and client.clock() >= 2.0:
                client.end_combat()
                world.pet = PetState(11, PetKind.SERVITOR, hp=100, max_hp=100)
            elif world.item_count(active):
                client.die(opponent.object_id)
                world.remove_inventory(active)
                client.put_item(victory.id, victory.id, victory.count)

        def command(action):
            if action == op.PET_ATTACK:
                self.assertGreaterEqual(client.clock(), 2.0)
                self.assertEqual(world.target_id, opponent.object_id)
                world.remove_inventory(starting)
                client.put_item(active, active)

        client.use_skill = AsyncMock(side_effect=cast)
        client.pet_action = AsyncMock(side_effect=command)
        client.on_sleep = observe
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        client.use_skill.assert_awaited_once_with(summon_id, ctrl=False)
        self.assertEqual(world.item_count(victory.id), 1)

    @requires_acis_datapack
    async def test_q230_heals_the_duelling_servitor_without_hitting_or_reselecting_the_opponent(self):
        quest = load_quests()[230]
        step = next(s for s in quest.steps if s.id == "win_duel_belthus")
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, step.cond_from)
        active = step.summon_duel_active_item_id
        starting = next(item for item in step.prerequisites["required_any_items"] if item != active)
        client.put_item(starting, starting)
        client.put_item(6645, 6645, 30)
        client.learn(1127)
        x, y, z = world.me.x, world.me.y, world.me.z
        opponent = client.spawn(10, step.mob_ids[0], x + 90, y, z)
        opponent.hp = opponent.max_hp = 100
        pet = world.pet = PetState(11, PetKind.SERVITOR, x=x, y=y, z=z, hp=55, max_hp=100)
        client.auto_shot = AsyncMock()

        async def cast(skill_id, *, ctrl):
            self.assertEqual((skill_id, ctrl), (1127, False))
            expected_target = opponent.object_id if world.item_count(active) else 0
            self.assertEqual(world.target_id, expected_target)
            self.assertEqual(world.pet.object_id, pet.object_id)
            world.record_cast(world.me.object_id, pet.object_id, skill_id, hit_time_ms=1000, reuse_ms=5000)
            pet.hp = pet.max_hp

        def command(action):
            if action == op.PET_ATTACK:
                self.assertEqual(world.target_id, opponent.object_id)
                self.assertEqual(client.use_skill.await_count, 1)
                self.assertEqual(pet.hp, pet.max_hp)
                world.remove_inventory(starting)
                client.put_item(active, active)
                pet.hp = 35

        opponent_defeated = False

        def resolve():
            nonlocal opponent_defeated
            if not opponent_defeated and client.use_skill.await_count == 2 and client.clock() >= 7:
                client.die(opponent.object_id)
                opponent_defeated = True
                pet.hp = 35
            if opponent_defeated and world.item_count(active) and client.use_skill.await_count == 3:
                world.remove_inventory(active)
                victory = step.drop_items[0]
                client.put_item(victory.id, victory.id, victory.count)

        client.use_skill = AsyncMock(side_effect=cast)
        client.pet_action = AsyncMock(side_effect=command)
        client.on_sleep = resolve
        self.assertEqual(await _run_step(controller, quest, step, lambda: False), (True, ""))
        client.auto_shot.assert_awaited_once_with(6645, True)
        self.assertEqual([entry.args for entry in client.use_skill.await_args_list], [(1127,), (1127,), (1127,)])
        self.assertEqual(pet.hp, pet.max_hp)
        self.assertEqual(client.events, [("action", opponent.object_id)])
        self.assertEqual([call.args[0] for call in client.pet_action.await_args_list], [op.PET_ATTACK, op.PET_STOP])

    @requires_acis_datapack
    async def test_q230_does_not_start_on_a_wounded_opponent_or_replace_a_duelling_servitor(self):
        quest = load_quests()[230]
        step = next(s for s in quest.steps if s.summon_duel_active_item_id)
        active = step.summon_duel_active_item_id
        starting = next(item for item in step.prerequisites["required_any_items"] if item != active)
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, step.cond_from)
        (x, y, z), *_ = spawn_search_points(set(step.mob_ids), (0, 0, 0))
        world.sync_actor_position(world.me.object_id, x + 90, y, z)
        opponent = client.spawn(10, step.mob_ids[0], x, y, z)
        opponent.hp, opponent.max_hp = 80, 100
        world.pet = PetState(11, PetKind.SERVITOR, hp=100, max_hp=100)
        client.pet_action = AsyncMock()
        client.put_item(starting, starting)
        ok, note = await _run_step(controller, quest, step, lambda: False)
        self.assertFalse(ok)
        self.assertIn("восстановить HP", note)
        client.pet_action.assert_not_awaited()

        world.remove_inventory(starting)
        client.put_item(active, active)
        controller._summon_duel = (step.id, world.pet.object_id, opponent.object_id)
        world.pet = PetState(12, PetKind.SERVITOR, hp=100, max_hp=100)
        client.start_combat(opponent.object_id)
        with patch.object(controller, "chosen", return_value=quest):
            self.assertFalse(await controller._defend_pending_step())
        ok, note = await _run_step(controller, quest, step, lambda: False)
        self.assertFalse(ok)
        self.assertIn("прежнего слугу", note)
        client.pet_action.assert_not_awaited()
        self.assertEqual(client.events, [("action", opponent.object_id)])

    def test_q229_resumes_both_inventory_chains_after_exchanges(self):
        quest = load_quests()[229]
        by_id = {step.id: step for step in quest.steps}
        cases = (
            ("receive_alexandria_book", (
                "receive_iker_list", "collect_dire_wyrm_fangs", "collect_enchanted_golem_heartstones",
                "collect_lizardman_charms", "receive_first_gem", "receive_second_gem", "receive_lara_memo",
                "collect_third_gem", "receive_nestle_memo", "receive_leopold_journal",
                "collect_gem_4", "collect_gem_5", "collect_gem_6",
            )),
            ("receive_orim_instructions", (
                "receive_vasper_letter", "receive_vadin_crucifix", "collect_tamlin_amulets",
                "receive_vadin_sanctions", "receive_sword_of_binding", "receive_soultrap_crystal",
            )),
        )
        for starting_name, plan in cases:
            with self.subTest(start=starting_name):
                client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
                start = by_id[starting_name]
                client.set_cond(quest.quest_id, start.cond_to)
                for item in start.give_items:
                    client.put_item(item.id, item.id, item.count)

                for step_id in plan:
                    with self.subTest(step=step_id):
                        step = by_id[step_id]
                        self.assertEqual(_eligible_step(controller, quest)[0], step)
                        for item in step.take_items:
                            self.assertGreater(client.world.item_count(item.id), 0)
                            client.world.remove_inventory(item.id)
                        for item in (*step.give_items, *step.drop_items):
                            client.put_item(item.id, item.id, item.count)

                self.assertIsNone(_eligible_step(controller, quest)[0])
                self.assertFalse(controller._observed_steps)

        # Iker also gives both items before Vasper's sword, leaving cond at six.
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        soultrap = by_id["receive_soultrap_crystal"]
        client.set_cond(quest.quest_id, soultrap.cond_from)
        for item in (*soultrap.give_items, *by_id["receive_vadin_sanctions"].give_items):
            client.put_item(item.id, item.id, item.count)
        self.assertEqual(_eligible_step(controller, quest)[0].id, "receive_sword_of_binding")

    async def test_q229_reopens_evert_and_equips_binding_sword_before_the_first_hit(self):
        quest = load_quests()[229]
        by_id = {step.id: step for step in quest.steps}
        recovery = by_id["summon_zeruel_at_evert"]
        fight = by_id["bind_zeruel"]
        client, controller = make_controller(quest.source_class_ids[0], quest.min_level)
        world = client.world
        client.set_cond(quest.quest_id, fight.cond_from)
        for item_id in fight.prerequisites["must_have_items"]:
            client.put_item(item_id, item_id)
        sword = fight.prerequisites["equipped_right_hand_item_id"]
        self.assertEqual(recovery.prerequisites["equipped_right_hand_item_id"], sword)
        evert = quest.npc(recovery.npc_id)
        mob_id, x, y, z = recovery.script_spawn_points[0]
        world.sync_actor_position(world.me.object_id, evert.x + 90, evert.y, evert.z)
        client.spawn(10, evert.id, evert.x, evert.y, evert.z, attackable=False)

        # The pending-step defense must also defer until the quest weapon is equipped.
        client.spawn(99, mob_id, x, y, z)
        client.start_combat(99)
        with patch.object(controller, "chosen", return_value=quest):
            self.assertFalse(await controller._defend_pending_step())
        self.assertFalse(client.first_hit)
        world.npcs.pop(99)
        client.end_combat()

        menu = "npc_10_Quest"
        entry = f"Quest {quest.script}"
        client.on_action = lambda oid: client.page(oid, f'<a action="bypass -h {menu}">Quest</a>') if oid == 10 else None

        def talk(command):
            if command == menu:
                client.page(10, f'<a action="bypass -h {entry}">Test of Witchcraft</a>')
            elif command == entry:
                client.spawn(100, mob_id, x, y, z)
                client.page(10, "<html>Zeruel has appeared.</html>")
            else:
                self.fail(f"Unexpected earlier summoning event: {command}")

        async def equip(item_oid):
            world.right_hand_item_id = world.inventory[item_oid].item_id

        def bind(oid):
            self.assertEqual(oid, 100)
            self.assertEqual(world.right_hand_item_id, sword)
            client.die(oid)
            for item in fight.drop_items:
                client.put_item(item.id, item.id, item.count)
            client.set_cond(quest.quest_id, fight.cond_to)

        client.use_item = AsyncMock(side_effect=equip)
        client.on_bypass = talk
        client.on_hit = bind
        self.assertEqual(await _run_step(controller, quest, fight, lambda: False), (True, ""))
        client.use_item.assert_awaited_once_with(sword)
        self.assertEqual([event[1] for event in client.events if event[0] == "bypass"], [menu, entry])
        self.assertEqual(controller.cond(quest), fight.cond_to)

    async def test_q227_revenants_receive_required_spell_even_if_mana_is_temporarily_empty(self):
        quest = load_quests()[227]
        step = next(step for step in quest.steps if step.id == "collect_revenant_diaries")
        aruraune = next(step for step in quest.steps if step.id == "defeat_aruraune")
        path = next(path for path in load_class_paths() if path.target_slug == "prophet")
        client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
        client.set_cond(quest.quest_id, step.cond_from)
        disrupt_undead, wind_strike = 1031, 1177
        client.learn(disrupt_undead)
        client.learn(wind_strike)
        client.spawn(10, step.mob_ids[0], 120)
        client.start_combat(10)
        client.world.me.mp = 0
        diary = step.drop_items[0]
        defeated = 0

        def on_hit(oid):
            nonlocal defeated
            self.assertEqual(client.events[-1], ("skill", disrupt_undead, oid))
            client.die(oid)
            defeated += 1
            if defeated < diary.count:
                client.put_item(diary.id, diary.id, defeated)
                client.spawn(oid + 1, step.mob_ids[0], 120)
            else:
                client.world.remove_inventory(diary.id)
                client.spawn(oid + 1, step.script_spawns[0], 120)
                client.set_cond(quest.quest_id, step.cond_to)

        def recover_mana():
            client.world.me.mp = client.world.me.max_mp

        client.on_hit = on_hit
        client.on_sleep = recover_mana
        ok, note = await _do_kill(controller, quest, step, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(defeated, diary.count)
        self.assertEqual(client.world.item_count(diary.id), 0)
        self.assertIs(_eligible_step(controller, quest)[0], aruraune)

    async def test_q227_betrayer_opens_with_root_when_learned_then_deals_damage(self):
        from l2bot.ai.quester import _do_kill

        quest = load_quests()[227]
        step = next(step for step in quest.steps if step.id == "defeat_betrayer")
        spawner = next(step for step in quest.steps if step.id == "pursue_betrayer")
        target_id, x, y, z = spawner.script_spawn_points[0]
        katari = quest.npc(spawner.npc_id)
        path = next(path for path in load_class_paths() if path.target_slug == "shillien_elder")
        root, wind_strike = 1201, 1177

        for knows_root in (True, False):
            with self.subTest(knows_root=knows_root):
                client, controller = make_controller(path.source_class_id, path.min_level, path.target_slug)
                client.world.sync_actor_position(client.world.me.object_id, katari.x, katari.y, katari.z)
                client.set_cond(quest.quest_id, step.cond_from)
                mob = client.spawn(10, target_id, x, y, z)
                client.learn(wind_strike, 5)
                if knows_root:
                    client.learn(root)

                def on_hit(oid):
                    if client.events[-1][1] == wind_strike:
                        client.die(oid)
                        client.put_item(80, step.drop_items[0].id)
                        client.set_cond(quest.quest_id, step.cond_to)

                client.on_hit = on_hit
                ok, note = await _do_kill(controller, quest, step, lambda: False)
                self.assertTrue(ok, note)
                cast_skills = [event[1:] for event in client.events if event[0] == "skill"]
                expected = [(root, mob.object_id)] if knows_root else []
                self.assertEqual(cast_skills, [*expected, (wind_strike, mob.object_id)])

    async def test_q226_reopens_daurin_quest_after_timed_leader_disappears(self):
        quest = load_quests()[226]
        spawn = next(step for step in quest.steps if step.id == "summon_lizardman_leader")
        fight = next(step for step in quest.steps if step.id == "defeat_lizardman_leader")
        daurin = quest.npc(spawn.npc_id)
        mob_id, x, y, z = spawn.script_spawn_points[0]
        client, controller = make_controller(29, 39, "elven_elder")
        client.set_cond(quest.quest_id, fight.cond_from)
        client.world.sync_actor_position(client.world.me.object_id, daurin.x + 90, daurin.y, daurin.z)
        client.spawn(10, daurin.id, daurin.x, daurin.y, daurin.z, attackable=False)
        menu = "npc_10_Quest"
        entry = f"Quest {quest.script}"

        def on_action(oid):
            if oid == 10:
                client.page(oid, f'<a action="bypass -h {menu}">Quest</a>')

        def on_bypass(command):
            if command == menu:
                client.page(10, f'<a action="bypass -h {entry}">Test of the Healer</a>')
            elif command == entry:
                # Java cond 11: opening the quest dialogue itself restores the NPC.
                client.spawn(100, mob_id, x, y, z)
                client.page(10, "<html>The leader has appeared.</html>")
            else:
                self.fail(f"Unexpected replay of an earlier event: {command}")

        def on_hit(oid):
            self.assertEqual(oid, 100)
            client.die(oid)
            letter = fight.drop_items[0]
            client.put_item(letter.id, letter.id, letter.count)
            client.set_cond(quest.quest_id, fight.cond_to)

        client.on_action = on_action
        client.on_bypass = on_bypass
        client.on_hit = on_hit
        ok, note = await _do_kill(controller, quest, fight, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual([event[1] for event in client.events if event[0] == "bypass"], [menu, entry])
        self.assertEqual(controller.cond(quest), fight.cond_to)

    async def test_q226_party_owner_defends_remaining_wave_before_resuming_talk(self):
        quest = load_quests()[226]
        cases = (
            (17, "summon_snipers"),
            (19, "summon_wizards_and_lord"),
        )
        for cond, spawn_id in cases:
            with self.subTest(cond=cond):
                client, controller = make_controller(29, 40, "elven_elder")
                controller.config.quest_mode = "auto"
                client.set_cond(quest.quest_id, cond)
                client.world.in_party = True
                client.world.party_leader_id = client.world.me.object_id
                wave = next(step for step in quest.steps if step.id == spawn_id)
                active = client.spawn(100, wave.script_spawns[0], 25)
                idle = client.spawn(101, wave.script_spawns[0], 28)
                client.start_combat(active.object_id)
                client.on_hit = client.die
                if cond == 19:
                    turn_in = next(step for step in quest.steps if step.id == "receive_kristina_letter")
                    for item in turn_in.take_items:
                        client.put_item(item.id, item.id, item.count)

                self.assertTrue(await controller.tick())
                self.assertTrue(active.is_dead)
                self.assertFalse(idle.is_dead)
                self.assertEqual(controller.cond(quest), cond)
                self.assertFalse(any(event[0] == "bypass" for event in client.events))
                self.assertEqual(controller.protected_mob_ids, set())

    async def test_healer_kristina_letters_resume_after_optional_reports(self):
        quest = load_quests()[226]
        exchange = next(step for step in quest.steps if step.id == "receive_kristina_letter")
        npc = quest.npc(exchange.npc_id)
        for cond in (19, 20, 21):  # Q226 Java permits Kristina's dialogue for 18 < cond < 22.
            with self.subTest(cond=cond):
                client, controller = make_controller(29, 40, "elven_elder")
                client.set_cond(quest.quest_id, cond)
                for item in exchange.take_items:
                    client.put_item(item.id, item.id, item.count)
                step, blockers, _ = _eligible_step(controller, quest)
                self.assertIsNotNone(step, blockers)
                self.assertEqual(step.npc_id, npc.id)
                self.assertEqual(step.cond_to, 22)
                client.world.me.x, client.world.me.y, client.world.me.z = npc.x + 90, npc.y, npc.z
                client.spawn(10, npc.id, npc.x, npc.y, npc.z, attackable=False)
                client.on_action = lambda oid: client.page(
                    oid, f'<a action="bypass -h Quest {quest.script} {exchange.dialog_bypass}">continue</a>',
                )

                def exchange_letters(command):
                    self.assertTrue(command.endswith(exchange.dialog_bypass))
                    self.assertTrue(all(client.world.item_count(item.id) == item.count for item in exchange.take_items))
                    for item in exchange.take_items:
                        client.world.remove_inventory(item.id)
                    for item in exchange.give_items:
                        client.put_item(item.id, item.id, item.count)
                    client.set_cond(quest.quest_id, exchange.cond_to)

                client.on_bypass = exchange_letters
                ok, note = await _run_step(controller, quest, step, lambda: False)
                self.assertTrue(ok, note)
                self.assertEqual(client.world.quest_cond(quest.quest_id), 22)
                self.assertTrue(all(client.world.item_count(item.id) == 0 for item in exchange.take_items))
                self.assertTrue(all(client.world.item_count(item.id) == item.count for item in exchange.give_items))

    async def test_second_class_change_checks_marks_and_rejects_wrong_token(self):
        path = second_class_paths(1)[0]
        quest = load_quests()[path.required_quest_ids[-1]]
        master = class_change_master(quest, path, (0, 0, 0))
        client, controller = make_controller(path.source_class_id, path.min_level)
        world = client.world
        report = await _do_class_change(controller, quest, lambda: False, path=path)
        self.assertIn("все знаки", report)
        self.assertEqual(client.events, [])

        for oid, mark in enumerate(path.mark_item_ids, 100):
            client.put_item(oid, mark)
        world.me.x, world.me.y, world.me.z = master.x + 90, master.y, master.z
        oid = 10
        client.spawn(oid, master.id, master.x, master.y, master.z, attackable=False)
        wrong = second_class_paths(1)[1].key
        client.on_action = lambda _: client.page(
            oid, f'<a action="bypass -h npc_{oid}_Quest {path.change_script} {wrong}">change</a>',
        )
        report = await _do_class_change(controller, quest, lambda: False, path=path)
        self.assertIn("Не получилось подтвердить", report)
        self.assertEqual(world.me.class_id, path.source_class_id)
        self.assertFalse(any(event[0] == "bypass" for event in client.events))
        self.assertNotIn(("skills",), client.events)
