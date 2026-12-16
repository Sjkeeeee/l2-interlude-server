from dataclasses import replace
import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.zone_guide import POINT_WAIT_SECONDS, ZoneGuide
from l2bot.config.loader import HuntConfig, PartyConfig
from l2bot.data.zones import load_zones, recommend_zones
from l2bot.world.state import Actor, WorldState
from sim.fake_client import FakeClient
from sim.acis_fixture import requires_acis_datapack


class ZoneRouteTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.zone = load_zones()["talking_island_outskirts"]
        self.point = self.zone.hunting_points[0]
        self.world = WorldState(entered=True)
        self.world.me = Actor(1, x=self.point.x, y=self.point.y, z=self.point.z, level=1)
        self.client = FakeClient(self.world)
        combat = Combat(self.client, clock=self.client.clock, sleep=self.client.sleep)
        self.guide = ZoneGuide(self.client, PartyConfig(), hunt=HuntConfig(radius=150), combat=combat)
        self.guide.zone = self.zone
        self.mob_id = min(self.zone.target_ids(max_level=3) - self.zone.danger_ids)

    async def test_travels_to_point_without_attacking_mob_along_the_way(self):
        self.world.me.x += self.point.radius + 40
        self.client.spawn(10, self.mob_id, self.world.me.x + 40, self.world.me.y, self.world.me.z)
        with patch("l2bot.ai.zone_guide.travel_to_point", AsyncMock(return_value=(False, "blocked"))) as travel:
            await self.guide.solo_tick()
        self.assertEqual(travel.await_args.args[1:4], (self.point.x, self.point.y, self.point.z))
        self.assertFalse(self.client.events)

    async def test_fights_back_when_attacked_away_from_point_live_windmill(self):
        # Живой прогон раунда 3: оракул после неудачного перехода 30 с не отвечал Vuku Orc Fighter и погиб.
        import time as _time
        self.world.me.x += self.point.radius + 400
        mob = self.client.spawn(10, self.mob_id, self.world.me.x + 30, self.world.me.y, self.world.me.z)
        self.world.last_aggressors[mob.object_id] = _time.time()
        self.guide._fail_until = _time.monotonic() + 30
        with patch("l2bot.ai.zone_guide.travel_to_point", AsyncMock(return_value=(False, "x"))) as travel:
            for _ in range(3):
                await self.guide.solo_tick()
                await self.client.sleep(1)
        travel.assert_not_awaited()
        self.assertIn(("attack", mob.object_id), self.client.events)

    async def test_death_defers_zone_live_q409(self):
        # Раунд 3: оракул трижды шёл в ту же зону через агрессивных орков и трижды погиб.
        self.world.me.is_dead = True
        await self.guide.solo_tick()
        self.assertIsNone(self.guide.zone)
        self.assertIn(self.zone.id, self.guide._death_deferred)
        self.world.me.is_dead = False
        with patch("l2bot.ai.zone_guide.recommend_zones", return_value=[self.zone]):
            self.assertIsNone(self.guide.pick_zone())

    async def test_retries_short_walk_after_a_progressing_detour_at_thalia(self):
        from l2bot.ai import zone_guide
        me = self.world.me
        me.x, me.y, me.z = 49837, 81673, -3928
        goal = (51210, 82474, -3283)
        detour = (53736, 82040, -3952)
        self.client.put_item(20, 736)
        positions = iter((detour, goal))

        async def walk(client, *_args, **_kwargs):
            me.x, me.y, me.z = next(positions)
            return (me.x, me.y, me.z) == goal

        with (
            patch.object(zone_guide, "_walk_far", AsyncMock(side_effect=walk)) as walk_mock,
            patch.object(zone_guide, "_escape_pocket", AsyncMock(return_value=False)),
            patch.object(zone_guide, "_gatekeeper_towards", AsyncMock(return_value=(False, ""))) as gate,
            patch.object(zone_guide, "_use_soe", AsyncMock(return_value=False)) as recall,
            patch.object(zone_guide, "town_at", return_value=None),
        ):
            ok, note = await zone_guide.travel_to_point(self.client, *goal, lambda: False)

        self.assertTrue(ok, note)
        self.assertEqual(walk_mock.await_count, 2)
        gate.assert_not_awaited()
        recall.assert_not_awaited()

    async def test_far_point_without_soe_uses_any_gatekeeper_route_live_q211(self):
        from l2bot.ai import zone_guide
        self.world.me.x, self.world.me.y = 15624, 108771
        calls = []

        async def gk(client, x, y, aborting, *, better_than_walk=False, **kw):
            calls.append(better_than_walk)
            if better_than_walk:
                return False, "Нет подходящего доступного телепорта."
            self.world.me.x, self.world.me.y = x + 1000, y
            return True, ""

        with patch("l2bot.ai.zone_guide._gatekeeper_towards", gk), \
                patch("l2bot.ai.zone_guide._walk_far", AsyncMock(return_value=True)), \
                patch("l2bot.ai.zone_guide.town_at", return_value=None):
            ok, note = await zone_guide.travel_to_point(self.client, -3115, 52948, -3400, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(calls, [True, False])

    async def test_poor_bot_walks_far_on_same_island_live_round4(self):
        # Круг 4: TestHeal (209 адены) на TI, до Stone Spider Ridge 43 тыс. — бот стоял: «нет телепорта».
        from l2bot.ai import zone_guide
        self.world.me.x, self.world.me.y = -70355, 258385
        no_gk = AsyncMock(return_value=(False, "Нет подходящего доступного телепорта."))
        walk = AsyncMock(return_value=True)
        with patch("l2bot.ai.zone_guide._gatekeeper_towards", no_gk), patch("l2bot.ai.zone_guide._walk_far", walk), \
                patch("l2bot.ai.zone_guide.town_at", return_value=None):
            ok, note = await zone_guide.travel_to_point(self.client, -105530, 232914, -3580, lambda: False)
        self.assertTrue(ok, note)
        walk.assert_awaited_once()
        walk.reset_mock()
        with patch("l2bot.ai.zone_guide._gatekeeper_towards", no_gk), patch("l2bot.ai.zone_guide._walk_far", walk), \
                patch("l2bot.ai.zone_guide.town_at", return_value=None):
            ok, _ = await zone_guide.travel_to_point(self.client, -71888, 113218, -3320, lambda: False)
        self.assertFalse(ok)  # на материк пешком с острова не идём
        walk.assert_not_awaited()

    async def test_second_gatekeeper_hop_when_still_far_live_q211(self):
        # Живой Q211: SoE → Деревня Тёмных Эльфов → врата в Глудио, затем 8 мин пешком до Kash в Дионе.
        from l2bot.ai import zone_guide
        self.world.me.x, self.world.me.y = 9733, 15510
        hops = [(-12676, 122768), (19831 - 3000, 144514)]
        calls = []

        async def gk(client, x, y, aborting, *, better_than_walk=False, **kw):
            calls.append(better_than_walk)
            if not hops:
                return False, "нет"
            self.world.me.x, self.world.me.y = hops.pop(0)
            return True, ""

        walk = AsyncMock(return_value=True)
        with patch("l2bot.ai.zone_guide._gatekeeper_towards", gk), patch("l2bot.ai.zone_guide._walk_far", walk):
            ok, note = await zone_guide.travel_to_point(self.client, 19831, 144514, -3098, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(len(calls), 2)
        self.assertLess(self.world.me.distance_to((19831, 144514, self.world.me.z)), 8000)

    async def test_party_invite_interrupts_long_zone_travel_live(self):
        # Живой прогон: гном 90 с шёл к зоне и ответил на приглашение лидера только после перехода.
        self.world.me.x += self.point.radius + 400
        self.assertFalse(self.guide._travel_blocked())
        self.world.pending_invite_from = "TestLead"
        self.assertTrue(self.guide._travel_blocked())
        with patch("l2bot.ai.zone_guide.travel_to_point", AsyncMock(return_value=(True, ""))) as travel:
            await self.guide.solo_tick()
        travel.assert_not_awaited()
        self.assertEqual(self.guide._empty_points, 0)

    async def test_skips_target_outside_point_and_moves_on_after_a_dry_wait(self):
        self.world.me.x += self.point.radius - 5
        self.client.spawn(10, self.mob_id, self.world.me.x + 10, self.world.me.y, self.world.me.z)
        with patch("l2bot.ai.zone_guide._walk_to", AsyncMock(return_value=True)):
            await self.guide.solo_tick()
        self.assertFalse(self.client.events)
        self.guide._idle_since -= POINT_WAIT_SECONDS
        await self.guide.solo_tick()
        self.assertEqual(self.guide._point_index, 1)

    def test_solo_selection_skips_party_and_out_of_range_targets(self):
        self.assertNotIn("gludio_ant_nest", {z.id for z in recommend_zones("human", 32, limit=34, solo=True)})
        difficult = replace(self.zone, id="high", monsters=[replace(self.zone.monsters[0], level=30)])
        with patch("l2bot.ai.zone_guide.recommend_zones", return_value=[difficult, self.zone]):
            self.assertEqual(self.guide.pick_zone(), self.zone)


class TwoHopRouteTests(unittest.TestCase):
    @requires_acis_datapack
    def test_route_counts_second_gatekeeper_hop_live_q211(self):
        # Живой Q211: к Gorr у Флорана из Гирана бот выбирал Giran Harbor (41 тыс. от цели).
        from l2bot.data.travel import gatekeeper_routes
        routes = gatekeeper_routes(83326, 147971, 6351, 184544, {57: 300000})
        self.assertTrue(routes)
        self.assertNotIn("Harbor", routes[0].dest.desc)
        self.assertLess(routes[0].onward, 20000)
