"""Планировщик обучения скиллов: SP, книги, адена, безопасное окно."""

from __future__ import annotations

import unittest
from unittest.mock import AsyncMock

from l2bot.ai.learner import LearnController, Safety, is_learn_yes, learn_mode
from l2bot.ai.planner import (
    STATUS_NEED_ADENA,
    STATUS_NEED_BOOK,
    STATUS_NEED_SP,
    STATUS_READY,
    build_plan,
    format_ask,
    format_need_reports,
)
from l2bot.data.skilltree import skill_nodes_for_class
from l2bot.config.loader import PartyConfig
from l2bot.data.quests import load_quests
from l2bot.protocol import opcodes as op
from l2bot.world.state import Actor, InventoryItem, WorldState
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class ModeTests(unittest.TestCase):
    def test_modes(self) -> None:
        self.assertEqual(learn_mode("off"), "off")
        self.assertEqual(learn_mode("ask"), "ask")
        self.assertEqual(learn_mode("command"), "ask")
        self.assertEqual(learn_mode("auto"), "auto_full")
        self.assertEqual(learn_mode("auto_full"), "auto_full")
        self.assertEqual(learn_mode(None), "ask")

    def test_yes_words(self) -> None:
        self.assertTrue(is_learn_yes("да"))
        self.assertTrue(is_learn_yes("Иди!"))
        self.assertTrue(is_learn_yes("yes"))
        self.assertFalse(is_learn_yes("нет"))
        self.assertFalse(is_learn_yes("за мной"))


class ProfessionLearningTests(unittest.IsolatedAsyncioTestCase):
    @requires_acis_datapack
    async def test_class_change_replans_and_honors_learning_mode(self):
        quest = load_quests()[409]
        for mode in ("ask", "auto_full", "off"):
            with self.subTest(mode=mode):
                world = make_world(class_id=quest.source_class_ids[0], level=20)
                client = FakeClient(world)
                client.world.sp = 100_000
                for node in skill_nodes_for_class(quest.target_class_id):
                    if node.book_id:
                        client.put_item(node.book_id, node.book_id, max(1, node.book_count))
                controller = LearnController(client, PartyConfig(learn_skills=mode))
                controller.recompute()
                controller._run_mission = AsyncMock()
                controller.approved = True
                controller._next_try = float("inf")
                world.me.class_id = quest.target_class_id
                started = await controller.tick()
                self.assertEqual(controller.plan.class_id, quest.target_class_id)
                self.assertTrue(controller.plan.ready)
                if mode == "auto_full":
                    self.assertTrue(started)
                    controller._run_mission.assert_awaited_once_with(do_learn=True, do_shop=False)
                else:
                    self.assertFalse(started)
                    controller._run_mission.assert_not_awaited()
                    self.assertEqual(any(event[0] == "say_party" for event in client.events), mode == "ask")


class SkillTreeTests(unittest.TestCase):
    @requires_acis_datapack
    def test_elven_mystic_heal_needs_book(self) -> None:
        nodes = skill_nodes_for_class(25)
        heal = next(n for n in nodes if n.skill_id == 1011 and n.level == 1)
        self.assertEqual(heal.min_level, 7)
        self.assertEqual(heal.sp_cost, 170)
        self.assertEqual(heal.book_id, 1152)

    def test_heal_level2_no_book(self) -> None:
        nodes = skill_nodes_for_class(25)
        heal2 = next((n for n in nodes if n.skill_id == 1011 and n.level == 2), None)
        if heal2 is None:
            self.skipTest("no Heal lvl 2 in tree")
        self.assertEqual(heal2.book_id, 0)


class PlannerTests(unittest.TestCase):
    @requires_acis_datapack
    def test_ready_when_sp_and_book(self) -> None:
        plan = build_plan(
            class_id=25,
            char_level=7,
            sp=5000,
            adena=1000,
            known={},
            item_counts={1152: 1, 1058: 1, 1048: 1, 1049: 1, 1053: 1},
        )
        ready_ids = {s.skill_id for s in plan.ready}
        self.assertIn(1011, ready_ids)
        self.assertTrue(format_ask(plan).startswith("Доступны новые скиллы:"))

    @requires_acis_datapack
    def test_need_sp_no_travel_candidates(self) -> None:
        plan = build_plan(
            class_id=25,
            char_level=7,
            sp=10,
            adena=1000,
            known={},
            item_counts={1152: 1, 1058: 1, 1048: 1, 1049: 1, 1053: 1},
        )
        self.assertFalse(plan.ready)
        self.assertTrue(plan.by_status(STATUS_NEED_SP))
        msgs = format_need_reports(plan)
        self.assertTrue(any("Не хватает SP" in m for m in msgs))

    @requires_acis_datapack
    def test_need_book_but_others_ready(self) -> None:
        # книги только на Shield 1040 (1058); Heal 1011 (1152) нет
        plan = build_plan(
            class_id=25,
            char_level=7,
            sp=5000,
            adena=1000,
            known={},
            item_counts={1058: 1},
        )
        statuses = {s.skill_id: s.status for s in plan.skills}
        self.assertEqual(statuses.get(1040), STATUS_READY)
        self.assertEqual(statuses.get(1011), STATUS_NEED_BOOK)
        book_msgs = [m for m in format_need_reports(plan) if "книг" in m.lower() or "книг" in m]
        self.assertTrue(any("1152" in m or "Heal" in m for m in format_need_reports(plan)))

    def test_need_adena(self) -> None:
        from l2bot.data.skilltree import SkillNode
        from l2bot.ai.planner import classify_node

        node = SkillNode(skill_id=9999, level=1, sp_cost=10, min_level=1, class_id=25, adena_cost=500)
        planned = classify_node(node, char_level=7, sp=100, adena=10, known={}, item_counts={})
        self.assertIsNotNone(planned)
        self.assertEqual(planned.status, STATUS_NEED_ADENA)
        self.assertEqual(planned.need_adena, 490)


class SafetyTests(unittest.TestCase):
    def test_blocks_when_leader_in_combat(self) -> None:
        world = WorldState()
        world.me = Actor(object_id=1, name="Heal", x=0, y=0, z=0, hp=200, max_hp=200, mp=100, max_mp=100)
        world.party_leader_id = 2
        world.mark_combat(2, stance=True)
        client = type("C", (), {"world": world})()
        reason = Safety().reason(client)
        self.assertEqual(reason, "лидер в бою")
        world.mark_combat(2, stance=False)
        world.last_combat_at.pop(2, None)
        self.assertIsNone(Safety().reason(client))

    def test_blocks_low_hp(self) -> None:
        world = WorldState()
        world.me = Actor(object_id=1, name="Heal", hp=10, max_hp=200, mp=100, max_mp=100)
        client = type("C", (), {"world": world})()
        self.assertEqual(Safety().reason(client), "мало HP")


class OpcodeTests(unittest.TestCase):
    def test_new_opcodes(self) -> None:
        self.assertEqual(op.C_USE_ITEM, 0x14)
        self.assertEqual(op.C_APPEARING, 0x30)
        self.assertEqual(op.S_INVENTORY_UPDATE, 0x27)
        self.assertEqual(op.S_AUTO_ATTACK_START, 0x2B)
        self.assertEqual(op.S_AUTO_ATTACK_STOP, 0x2C)
        self.assertEqual(op.S_TELEPORT, 0x28)


class BypassParseTests(unittest.TestCase):
    def test_skill_list_strips_html(self) -> None:
        from l2bot.ai.learner import _skill_bypass
        html = (
            '<a action="bypass -h npc_268443239_SkillList">Learn skills</a><br>'
        )
        self.assertEqual(_skill_bypass(html, 268443239), "npc_268443239_SkillList")


if __name__ == "__main__":
    unittest.main()

class ShopAndGateTests(unittest.TestCase):
    @requires_acis_datapack
    def test_shop_hint_uses_xml_name_not_alias(self) -> None:
        from l2bot.data.skilltree import shops_for_item
        from l2bot.ai.planner import _shop_hint

        shops = shops_for_item(1152)
        self.assertTrue(shops)
        name = shops[0].npc_name
        self.assertNotEqual(name.lower(), "gentler")
        self.assertIn("Gentler", name)
        hint = _shop_hint(1152)
        self.assertIn("Gentler", hint)
        self.assertNotIn("gentler", hint)

    @requires_acis_datapack
    def test_town_gatekeepers_skip_event_and_prefer_roxxy(self) -> None:
        from l2bot.data.travel import (
            is_event_gatekeeper,
            nearest_gatekeeper,
            town_gatekeepers,
        )

        gks = town_gatekeepers()
        self.assertTrue(gks)
        self.assertFalse(any(is_event_gatekeeper(g) for g in gks))
        ids = {g.npc_id for g in gks}
        self.assertIn(30006, ids)  # Roxxy
        self.assertIn(30146, ids)  # Mirabel
        self.assertNotIn(31212, ids)
        self.assertNotIn(31213, ids)
        near_ti = nearest_gatekeeper(-84100, 244560, town=True)
        self.assertIsNotNone(near_ti)
        self.assertEqual(near_ti.npc_id, 30006)
        near_any = nearest_gatekeeper(-84100, 244560, town=False)
        self.assertIsNotNone(near_any)
        self.assertNotIn("event", (near_any.name or "").lower())

    def test_level_for_exp(self) -> None:
        from l2bot.data.levels import level_for_exp, exp_table

        table = exp_table()
        self.assertEqual(level_for_exp(table[7] - 1), 6)
        self.assertEqual(level_for_exp(table[7]), 7)
