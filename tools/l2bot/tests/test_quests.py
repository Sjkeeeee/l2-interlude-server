"""Юнит-тесты M9: зоны, квесты профессии, QuestList, интенты."""

from __future__ import annotations

import os
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "src"))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from l2bot.commands.intents import Intent, parse_party_text
from l2bot.data.quests import (
    cond_from_flags,
    change_token,
    load_quests,
    pick_profession_quest,
)
from l2bot.data.races import race_of
from l2bot.data.travel import overland_waypoints
from l2bot.data.zones import format_zone_advice, load_zone_index, load_zones, recommend_zones
from l2bot.ai.quester import MAX_QUEST_ATTEMPTS, MAX_TRAVEL_TRIES, html_bypasses, is_fightable_reason, pick_bypass
from l2bot.ai.chat_say import split_chat
from l2bot.world.state import Actor, WorldState


class ZoneLoaderTests(unittest.TestCase):
    def test_loads_thirty_four_zones_and_index(self) -> None:
        zones = load_zones()
        self.assertEqual(len(zones), 34)
        idx = load_zone_index()
        self.assertIn("elf", idx)
        self.assertIn("human", idx)
        self.assertIn("orc", idx)

    def test_recommend_three_races_levels(self) -> None:
        cases = [("elf", 1), ("human", 20), ("orc", 5)]
        for race, level in cases:
            zones = recommend_zones(race, level, limit=3)
            self.assertTrue(1 <= len(zones) <= 3, msg=f"{race} {level}: {zones}")
            text = format_zone_advice(
                {"elf": 25, "human": 0, "orc": 44}[race],
                level,
            )
            self.assertIn("ур.", text)
            self.assertIn("город", text)
            self.assertTrue(any(z.name_ru and z.name_ru in text for z in zones), text)

    def test_outskirts_targets_and_dangers(self) -> None:
        zone = load_zones()["elven_village_outskirts"]
        self.assertIn(20530, zone.target_ids())
        self.assertTrue(zone.danger_ids)
        self.assertIn(20468, zone.danger_ids)
        self.assertTrue(zone.town and zone.town.gatekeeper_name == "Mirabel")


    def test_gludin_to_harbor_has_wall_bypass(self) -> None:
        pts = overland_waypoints(-80818, 149759, -3040, -92310, 154223, -3284)
        self.assertGreaterEqual(len(pts), 2)
        self.assertTrue(any(p[1] >= 153000 for p in pts), pts)
        # из города к тренеру точки не нужны
        self.assertEqual(overland_waypoints(-13360, 121541, -2966, -12784, 121709, -2952), [])


class QuestLoaderTests(unittest.TestCase):
    def test_loads_forty_one_quests(self) -> None:
        quests = load_quests()
        self.assertEqual(len(quests), 41)
        self.assertIn(409, quests)
        self.assertIn(408, quests)
        q = quests[409]
        self.assertEqual(q.profession_level, 1)
        self.assertEqual(q.source_class_ids, [25])
        self.assertEqual(q.target_class_id, 29)
        self.assertEqual(q.mark_item_id, 1235)
        self.assertEqual(q.steps[0].id, "accept")
        self.assertEqual(q.steps[1].dialog_bypass, "spawn_lizards")
        self.assertEqual(q.npc(30293).name, "Manuel")

    def test_healer_defaults_to_oracle(self) -> None:
        q = pick_profession_quest(25, role="healer")
        self.assertIsNotNone(q)
        self.assertEqual(q.quest_id, 409)
        q2 = pick_profession_quest(25, role="nuker", prefer="wizard")
        self.assertEqual(q2.quest_id, 408)

    def test_change_token_eo(self) -> None:
        self.assertEqual(change_token(29), "EO")
        self.assertEqual(change_token(26), "EW")

    def test_cond_from_flags(self) -> None:
        self.assertEqual(cond_from_flags(0), 0)
        # cond=1: (1<<1)-1 | high bit
        self.assertEqual(cond_from_flags(0x80000001), 1)
        self.assertEqual(cond_from_flags(0x80000007), 3)
        self.assertEqual(cond_from_flags(0x8000007F), 7)

    def test_html_bypass_picks_event_not_yaml_guess(self) -> None:
        html = (
            '<a action="bypass -h Quest Q409_PathToAnElvenOracle 30424-08.htm">next</a>'
            '<a action="bypass -h Quest Q409_PathToAnElvenOracle spawn_lizards">go</a>'
        )
        links = html_bypasses(html)
        self.assertEqual(len(links), 2)
        self.assertEqual(pick_bypass(html, ["spawn_lizards"]), "Quest Q409_PathToAnElvenOracle spawn_lizards")
        # на первой странице события нет — не берём чужой yaml вслепую
        page1 = '<a action="bypass -h Quest Q409_PathToAnElvenOracle 30424-08.htm">next</a>'
        self.assertIsNone(pick_bypass(page1, ["spawn_lizards"]))
        self.assertIn("30424-08.htm", pick_bypass(page1, ["30424-08.htm"]) or "")


class WorldQuestTests(unittest.TestCase):
    def test_nearest_mob_filters_ids_and_dangers(self) -> None:
        w = WorldState()
        w.me = Actor(object_id=1, x=0, y=0, z=0)
        w.npcs[10] = Actor(object_id=10, x=50, y=0, z=0, is_attackable=True, npc_id=20530, level=1)
        w.npcs[11] = Actor(object_id=11, x=40, y=0, z=0, is_attackable=True, npc_id=20468, level=6)
        hit = w.nearest_mob(500, npc_ids={20530}, avoid_ids={20468})
        self.assertIsNotNone(hit)
        self.assertEqual(hit.object_id, 10)
        skipped = w.nearest_mob(500, npc_ids={20530}, avoid_ids={20530})
        self.assertIsNone(skipped)

    def test_quest_cond_from_world(self) -> None:
        w = WorldState()
        w.quests[409] = 0x80000007
        self.assertEqual(w.quest_cond(409), 3)

    def test_race_of_elven_mystic(self) -> None:
        self.assertEqual(race_of(25), "elf")
        self.assertEqual(race_of(0), "human")
        self.assertEqual(race_of(44), "orc")


class IntentTests(unittest.TestCase):
    def test_zone_and_quest_aliases(self) -> None:
        self.assertEqual(parse_party_text("где качаться").intent, Intent.WHERE_TO_HUNT)
        self.assertEqual(parse_party_text("куда качаться").intent, Intent.WHERE_TO_HUNT)
        self.assertEqual(parse_party_text("квест").intent, Intent.QUEST)
        self.assertEqual(parse_party_text("профа").intent, Intent.QUEST)
        self.assertEqual(parse_party_text("иди на квест").intent, Intent.QUEST_GO)



class CombatReasonTests(unittest.TestCase):
    def test_fightable_reason_for_kill_window(self) -> None:
        self.assertTrue(is_fightable_reason("я в бою"))
        self.assertTrue(is_fightable_reason("моб в агрессии рядом"))
        self.assertFalse(is_fightable_reason("мертв"))
        self.assertFalse(is_fightable_reason("опасная зона"))
        self.assertFalse(is_fightable_reason(None))

    def test_attempt_caps(self) -> None:
        self.assertEqual(MAX_QUEST_ATTEMPTS, 3)
        self.assertEqual(MAX_TRAVEL_TRIES, 3)


class ChatSplitTests(unittest.TestCase):
    def test_splits_long_advice(self) -> None:
        text = format_zone_advice(25, 7)
        chunks = split_chat(text, 90)
        self.assertTrue(chunks)
        self.assertTrue(all(len(c) <= 90 for c in chunks))
        self.assertIn("ур.", chunks[0])



class ApproachTests(unittest.TestCase):
    def test_server_interact_is_strictly_under_150(self) -> None:
        from l2bot.ai.approach import can_interact, needs_approach, SERVER_INTERACT, APPROACH_WANT
        self.assertEqual(SERVER_INTERACT, 150)
        self.assertEqual(APPROACH_WANT, 100)
        self.assertFalse(can_interact(150))
        self.assertFalse(can_interact(150.0))
        self.assertTrue(can_interact(149.9))
        self.assertTrue(can_interact(100))
        self.assertTrue(needs_approach(150))
        self.assertTrue(needs_approach(140))
        self.assertFalse(needs_approach(139.9))
        self.assertFalse(needs_approach(100))

    def test_approach_xy_lands_near_100(self) -> None:
        from l2bot.ai.approach import approach_xy
        import math
        # Allana 30424 (квестовые координаты) и точка с залива, как в прогоне
        npc = (-92310, 154223)
        me = (-91603, 153965)
        tx, ty = approach_xy(npc[0], npc[1], me[0], me[1], 100)
        dist = math.hypot(tx - npc[0], ty - npc[1])
        self.assertAlmostEqual(dist, 100, delta=2)
        # точка лежит на луче me -> npc
        self.assertLess(math.hypot(tx - npc[0], ty - npc[1]), 150)

    def test_move_to_pawn_keeps_packet_coords(self) -> None:
        from l2bot.ai.approach import apply_move_to_pawn_coords
        # пакет несёт текущую позицию, её нельзя подменять «остановкой на 80-120»
        x, y, z = apply_move_to_pawn_coords(-92000, 154000, -3440)
        self.assertEqual((x, y, z), (-92000, 154000, -3440))


class ScriptMobSpawnlistTests(unittest.TestCase):
    def test_script_marked_mob_with_world_spawn_is_searched_live_q211(self):
        # Живой баг Q211: Shyslassys помечен скриптовым, но стоит в spawnlist aCis.
        from l2bot.ai.quester import _script_only
        from l2bot.data.spawns import spawn_search_points

        # Данные исправлены (раунд 3, tools/check_spawn_modes.py), но защита в коде остаётся:
        # даже ошибочно помеченный script моб со спавном в мире ищется в мире.
        self.assertNotIn(27110, load_quests()[211].script_mob_ids)
        if not spawn_search_points({27110}, (0, 0, 0)):
            self.skipTest("нет datapack aCis")
        self.assertNotIn(27110, _script_only({27110}, (0, 0, 0)))
        q409 = load_quests()[409]
        self.assertEqual(_script_only(q409.script_mob_ids, (0, 0, 0)), q409.script_mob_ids)


if __name__ == "__main__":
    unittest.main()
