"""Круг 4: соло-зона выбирается с учётом доступности (остров/материк, адена на врата)."""

import unittest
from types import SimpleNamespace

from l2bot.ai.zone_guide import ZoneGuide
from l2bot.data.travel import all_teleports, landmass, travel_plan
from l2bot.world.state import Actor, WorldState

TI = (-70355, 258385, -3100)  # TestHeal на Talking Island (живой прогон круга 3)


def guide(adena, x=TI[0], y=TI[1], z=TI[2], level=20, class_id=29, role="healer"):
    world = WorldState(me=Actor(1, x=x, y=y, z=z))
    world.me.class_id, world.me.level, world.adena = class_id, level, adena
    return ZoneGuide(SimpleNamespace(world=world), SimpleNamespace(role=role, solo_level_diff=None))


class ZoneReachTests(unittest.TestCase):
    def setUp(self):
        if not all_teleports():
            self.skipTest("нет teleports.xml в datapack")

    def test_landmass(self):
        self.assertEqual(landmass(-84318, 244581), "talking_island")
        self.assertEqual(landmass(-80749, 149834), "mainland")
        self.assertEqual(landmass(9716, 15502), "mainland")

    def test_island_to_mainland_needs_teleport_money(self):
        poor = travel_plan(TI[0], TI[1], -80749, 149834, 209)
        rich = travel_plan(TI[0], TI[1], -80749, 149834, 70000)
        self.assertFalse(poor.reachable)
        self.assertTrue(rich.reachable)
        self.assertEqual(rich.how, "gatekeeper")
        self.assertGreater(rich.adena, 209)
        self.assertTrue(travel_plan(TI[0], TI[1], -84318, 244581, 0).reachable)

    def test_poor_bot_on_island_picks_island_zone_live_round3(self):
        zone = guide(209).pick_zone()
        self.assertIsNotNone(zone)
        point = min(zone.hunting_points, key=lambda p: abs(p.x - TI[0]) + abs(p.y - TI[1]))
        self.assertEqual(landmass(point.x, point.y), "talking_island")

    def test_rich_bot_still_takes_recommended_mainland_zone(self):
        # круг 5: лекарь соло берёт мобов ≤ уровень−2, ему остров подходит; боец с деньгами едет на материк
        zone = guide(70000, class_id=1, role="dd").pick_zone()
        self.assertIsNotNone(zone)
        self.assertTrue(any(landmass(p.x, p.y) == "mainland" for p in zone.hunting_points))


if __name__ == "__main__":
    unittest.main()


class CasterLevelBoundsTests(unittest.TestCase):
    def test_caster_hunts_two_levels_below_live_round5_oracle(self):
        from types import SimpleNamespace

        from l2bot.ai.zone_guide import ZoneGuide

        def bounds(distance):
            g = ZoneGuide.__new__(ZoneGuide)
            g.client = SimpleNamespace(world=SimpleNamespace(me=SimpleNamespace(level=19)))
            g.config = SimpleNamespace(solo_level_diff=None)
            g.combat = SimpleNamespace(profile=SimpleNamespace(distance=distance))
            return g._level_bounds()

        self.assertEqual(bounds("caster"), (13, 17))
        self.assertEqual(bounds("melee"), (13, 21))


class FarWalkCostTests(unittest.TestCase):
    def test_remote_respawn_prefers_gatekeeper_over_36k_walk_live_round5(self):
        if not all_teleports():
            self.skipTest("нет teleports.xml")
        zone = guide(43560, -89016, 111142, -3280, level=19).pick_zone()
        self.assertNotEqual(zone.id, "gludio_undead_ruins")
