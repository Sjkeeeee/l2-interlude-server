"""Круг 4: дальние маршруты по геодате (подземная Деревня Тёмных Эльфов, пещера Gorr)."""

import unittest
from types import SimpleNamespace

from l2bot.geo.conv import ALL_DIRECTIONS, DIRECTIONS, STEP_CEILING, Cell, cell_center, geo_xy
from l2bot.geo.pathfind import find_path, find_route, walkable_forward
from sim.acis_fixture import requires_acis_datapack


class GridMap:
    """Ровная площадка с препятствиями и уступами; один слой на клетку."""

    def __init__(self, size, walls=(), heights=None):
        self.size, self.walls, self.heights = size, set(walls), heights or {}

    def _inside(self, gx, gy):
        return 0 <= gx < self.size and 0 <= gy < self.size and (gx, gy) not in self.walls

    def cell(self, gx, gy, near_z):
        if not self._inside(gx, gy):
            return None
        mask = 0
        for (dx, dy), flag in DIRECTIONS.items():
            if self._inside(gx + dx, gy + dy):
                mask |= flag
        return Cell(self.heights.get((gx, gy), 0), mask)

    def layers(self, gx, gy):
        cell = self.cell(gx, gy, 0)
        return (cell,) if cell is not None else ()

    def landing(self, gx, gy, from_z):
        cell = self.cell(gx, gy, from_z)
        return cell if cell is not None and cell.height < from_z + STEP_CEILING else None


def pocket_map():
    # «Мешок» стенкой П вокруг прямой к цели: цель за ним, вход в мешок смотрит на старт.
    walls = {(x, 70) for x in range(20, 81)} | {(20, y) for y in range(30, 71)} | {(80, y) for y in range(30, 71)}
    return GridMap(120, walls)


def point(gx, gy, z=0):
    return (*cell_center(gx, gy), z)


class LongRouteTests(unittest.TestCase):
    def test_small_budget_astar_fails_but_reverse_stage_reaches_goal(self):
        terrain = pocket_map()
        start, goal = point(50, 35), point(50, 110)
        self.assertIsNone(find_path(terrain, start, goal, 0, max_nodes=2500))
        path = find_route(terrain, start, goal, 0, max_nodes=2500, stage_nodes=2500, stages=6)
        self.assertIsNotNone(path)
        self.assertEqual(geo_xy(*path[-1][:2]), (50, 110))
        self.assertFalse(any(geo_xy(*p[:2]) in terrain.walls for p in path))

    def test_reverse_search_only_returns_forward_walkable_steps(self):
        # уступ 100: вниз спрыгнуть можно, обратно забраться нельзя
        terrain = GridMap(10, heights={(x, y): 100 for x in range(5) for y in range(10)})
        high, low = (4, 3, 100), (5, 3, 0)
        self.assertTrue(walkable_forward(terrain, [high, low]))
        self.assertFalse(walkable_forward(terrain, [low, high]))
        self.assertIsNone(find_route(terrain, point(7, 3), point(2, 3, 100), 0, max_nodes=50, stage_nodes=50))
        self.assertIsNotNone(find_route(terrain, point(2, 3, 100), point(7, 3), 0))

    def test_drop_limit_preserves_a_walkable_ramp_and_excludes_a_cliff(self):
        ramp_top, ramp_bottom = (1, 2), (1, 3)
        heights = {(1, 1): 1200, ramp_top: 800, ramp_bottom: 400, (2, 3): 0, (3, 3): 0,
                   (3, 2): 0, (2, 1): 0, (3, 1): 0}
        terrain = GridMap(5, walls={(x, y) for x in range(5) for y in range(5)} - heights.keys(), heights=heights)
        start, goal = point(1, 1, 1200), point(3, 1)
        self.assertEqual(find_path(terrain, start, goal, 0), [goal])
        path = find_route(terrain, start, goal, 0, max_drop=600)
        self.assertIsNotNone(path)
        self.assertIn(point(*ramp_bottom, 400), path)
        self.assertEqual(path[-1], goal)

    def test_real_geodata_plains_of_dion_down_into_gorr_cave_live_round4(self):
        from l2bot.geo.conv import configured_geomap

        terrain = configured_geomap()
        if terrain is None:
            self.skipTest("нет geodata")
        # живой Q211: обычный A* (80 000 узлов) не находил спуск, бот стоял на гребне z -2576 над Gorr
        self.assertIsNone(find_path(terrain, (626, 179199, -3720), (6351, 184544, -3160), 300))
        path = find_route(terrain, (626, 179199, -3720), (6351, 184544, -3160), 300)
        self.assertIsNotNone(path)
        self.assertLess(abs(path[-1][2] - -3160), STEP_CEILING)


    def test_real_geodata_cave_of_trials_reaches_martankus_via_directed_cells(self):
        from math import dist

        from l2bot.data.quests import load_quests
        from l2bot.data.travel import standard_teleports
        from l2bot.geo.conv import configured_geomap

        terrain = configured_geomap()
        if terrain is None:
            self.skipTest("нет geodata")
        teleport = next(d for d in standard_teleports(30576) if d.desc == "Cave of Trials")
        start = (teleport.x, teleport.y, teleport.z)
        npc = load_quests()[215].npc(30649)
        goal = (npc.x, npc.y, npc.z)
        path = find_route(terrain, start, goal, 100, max_nodes=20_000, stage_nodes=25_000, stages=1)
        self.assertTrue(path)
        self.assertLessEqual(dist(path[-1], goal), 100)


class FloorTrackingTests(unittest.TestCase):
    def test_interpolated_z_follows_floor_not_destination_z(self):
        from l2bot.protocol.game import GameClient

        terrain = GridMap(50, heights={(x, y): -4568 for x in range(50) for y in range(50)})
        client = SimpleNamespace(terrain=terrain)
        # цель хода сервер вернул с z поверхности (-3409), под нами пол подземной деревни
        x, y, _ = point(10, 10)
        self.assertEqual(GameClient._floor_z(client, x, y, -4560, -3409), -4568)
        # слой дальше 600 от прошлой высоты — не доверяем, оставляем интерполяцию
        self.assertEqual(GameClient._floor_z(client, x, y, -3000, -3409), -3409)
        self.assertEqual(GameClient._floor_z(SimpleNamespace(terrain=GridMap(1)), x, y, -4560, -3409), -3409)


if __name__ == "__main__":
    unittest.main()


class DetourWalkTests(unittest.IsolatedAsyncioTestCase):
    async def test_server_move_to_pawn_replaces_the_old_movement_projection(self):
        from unittest.mock import patch

        from l2bot.protocol import opcodes as op
        from l2bot.protocol.buffer import PacketWriter
        from l2bot.protocol.game import GameClient

        client = GameClient(None)
        client.world.me.object_id = 1
        old = (20124, -107730, -3038)
        server = (20946, old[1], old[2])
        with patch.object(client, "_arm_move_interp"):
            move = PacketWriter().c(op.S_MOVE_TO_LOCATION).d(1)
            for coordinate in (*old, *server):
                move.d(coordinate)
            client._dispatch(op.S_MOVE_TO_LOCATION, move.to_bytes())

        correction = PacketWriter().c(op.S_MOVE_TO_PAWN).d(1).d(10).d(600)
        for coordinate in server:
            correction.d(coordinate)
        client._dispatch(op.S_MOVE_TO_PAWN, correction.to_bytes())
        with patch("l2bot.protocol.game.time.monotonic", return_value=client._move_t0 + 100):
            client._interp_me()
        me = client.world.me
        self.assertEqual((me.x, me.y, me.z), server)

    async def test_walk_far_keeps_going_while_route_detours_away_live_round4(self):
        from unittest.mock import AsyncMock, patch

        from l2bot.ai.zone_guide import _walk_far
        from l2bot.world.state import Actor, WorldState

        me = Actor(1, x=-6552, y=51848, z=-3080)  # гребень над Shyslassys, спуск идёт на запад
        legs = iter([(-8200, 51960, -3528), (-3115, 52948, -3432)])

        async def walk(client, x, y, z, stop_at, aborting, **kwargs):
            me.x, me.y, me.z = next(legs)
            return me.distance_to((x, y, z)) <= stop_at

        client = SimpleNamespace(world=WorldState(me=me))
        with patch("l2bot.ai.zone_guide._walk_to", AsyncMock(side_effect=walk)) as walk_to:
            self.assertTrue(await _walk_far(client, -3115, 52948, -3432, lambda: False, 300, timeout=60))
        self.assertEqual(walk_to.await_count, 2)


    async def test_walk_far_renews_time_after_detour_reduces_distance(self):
        from unittest.mock import AsyncMock, patch

        from l2bot.ai import zone_guide
        from l2bot.world.state import Actor, WorldState

        me = Actor(1, x=34456, y=188111, z=-2976)
        goal = (20966, 184679, -3288)
        client = SimpleNamespace(world=WorldState(me=me))
        clock = SimpleNamespace(now=0.0)
        legs = iter([(29864, 193480, -3688), goal])

        async def walk(*args, **kwargs):
            me.x, me.y, me.z = next(legs)
            clock.now += 70.0
            return me.distance_to(goal) <= 400

        with (
            patch.object(zone_guide, "time", SimpleNamespace(monotonic=lambda: clock.now)),
            patch.object(zone_guide, "_walk_to", AsyncMock(side_effect=walk)) as route,
        ):
            self.assertTrue(await zone_guide._walk_far(client, *goal, lambda: False, 400, timeout=60.0))
        self.assertEqual(route.await_count, 2)

    async def test_walk_time_starts_after_slow_geodata_search(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, goal = point(10, 10), point(24, 10)
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        clock = SimpleNamespace(now=0.0)

        def find_path(*args, **kwargs):
            clock.now += 60.0
            return [goal]

        with (
            patch.object(learner, "time", SimpleNamespace(monotonic=lambda: clock.now)),
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_path", side_effect=find_path),
        ):
            self.assertTrue(await learner._walk_to(client, *goal, stop_at=0, timeout=10.0))
        self.assertEqual(client.events, [("move", *goal)])

    async def test_walk_budget_covers_the_computed_detour_length(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, goal = point(10, 10), point(260, 10)
        detour = [point(10, 510), point(260, 510), goal]
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        clock = SimpleNamespace(now=0.0)
        move = client.move_to

        async def move_with_elapsed_time(x, y, z):
            clock.now += 30.0
            await move(x, y, z)

        client.move_to = move_with_elapsed_time
        with (
            patch.object(learner, "time", SimpleNamespace(monotonic=lambda: clock.now)),
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_route", return_value=detour),
        ):
            self.assertTrue(await learner._walk_to(client, *goal, stop_at=0, timeout=20.0, avoid_aggro=False))
        self.assertEqual(client.events, [("move", *point) for point in detour])

    async def test_mithril_walk_resumes_the_planned_route_after_an_interruption(self):
        from unittest.mock import patch

        from l2bot.ai import learner, zone_guide
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        landing = (171946, -173352, 3440)
        turn = (171994, -173352, 3440)
        goal = (176870, -185282, -3602)
        client = FakeClient(make_world(x=landing[0], y=landing[1], z=landing[2]))
        interrupted = False
        move = client.move_to

        async def move_then_interrupt(x, y, z):
            nonlocal interrupted
            await move(x, y, z)
            if (x, y, z) == turn:
                interrupted = True

        client.move_to = move_then_interrupt
        with (
            patch.object(learner, "mithril_mines_landing", return_value=landing),
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_route", return_value=[turn, goal]) as descent,
        ):
            self.assertFalse(await learner._walk_to(
                client, *goal, stop_at=400, aborting=lambda: interrupted, avoid_aggro=False,
            ))
            interrupted = False
            self.assertTrue(await zone_guide._walk_far(client, *goal, lambda: interrupted, 400, avoid_aggro=False))
        descent.assert_called_once()
        self.assertEqual(descent.call_args.kwargs["max_drop"], learner.MITHRIL_MAX_STEP_DROP)
        self.assertEqual(client.events, [("move", *turn), ("move", *goal)])

    async def test_mithril_descent_weights_only_visible_mobs_of_relevant_level(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from l2bot.world.state import Actor
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        landing = (171946, -173352, 3440)
        goal = (176870, -185282, -3602)
        world = make_world(x=landing[0], y=landing[1], z=landing[2])
        world.me.level = 40
        weak = (173271, -174403, 3480, 1000)
        strong = (174948, -173300, -232, 1000)
        world.npcs.update({2: Actor(2, level=19), 3: Actor(3, level=40)})
        client = FakeClient(world)
        with (
            patch.object(learner, "mithril_mines_landing", return_value=landing),
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(type(world), "visible_aggro_by_oid", return_value={2: weak, 3: strong}),
            patch("l2bot.data.spawns.aggro_spawn_areas", return_value=()),
            patch.object(learner, "find_route", return_value=[goal]) as descent,
        ):
            self.assertTrue(await learner._walk_to(
                client, *goal, stop_at=400, seen_aggro={4: (175616, -172907, 3232, 1000)},
            ))
        self.assertEqual(descent.call_args.kwargs["aggro_areas"], (strong,))

    async def test_mithril_walker_reaches_landing_before_starting_the_descent(self):
        from unittest.mock import AsyncMock, patch

        from l2bot.ai import learner, zone_guide
        from l2bot.geo.conv import CELL_SIZE
        from l2bot.world.state import Actor, WorldState

        landing = (171946, -173352, 3440)  # Wirphy, teleports.xml
        goal = (176870, -185282, -3602)
        me = Actor(1, x=172448, y=-173968, z=3480)
        client = SimpleNamespace(world=WorldState(me=me))

        async def walk(client, x, y, z, stop_at, aborting, **options):
            me.x, me.y, me.z = x, y, z
            return True

        with (
            patch.object(learner, "mithril_mines_landing", return_value=landing),
            patch("l2bot.geo.conv.configured_geomap", return_value=object()),
            patch.object(zone_guide, "_walk_to", AsyncMock(side_effect=walk)) as movement,
        ):
            self.assertTrue(await zone_guide._walk_far(client, *goal, lambda: False, 400))
        self.assertEqual([call.args[1:5] for call in movement.await_args_list],
                         [(*landing, CELL_SIZE), (*goal, 400)])

    async def test_mithril_walk_uses_xml_landing_from_displaced_server_positions(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from l2bot.data.travel import mithril_mines_landing
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        terrain = learner.configured_geomap()
        landing = mithril_mines_landing()
        if terrain is None or landing is None:
            self.skipTest("нет геодаты или teleports.xml")
        # Q211 Succubus Queen spawn, with the live teleport and the later drift.
        goal = (176870, -185282, -3602)
        starts = (landing, (171958, -173367, 3440), (172127, -173784, 3472), (172448, -173968, 3480))
        for start in starts:
            with self.subTest(start=start):
                client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
                with (
                    patch.object(learner, "configured_geomap", return_value=terrain),
                    patch.object(learner, "find_route", return_value=[goal]) as descent,
                ):
                    self.assertTrue(await learner._walk_to(client, *goal, stop_at=400, avoid_aggro=False))
                self.assertEqual(descent.call_args.args[:4], (terrain, landing, goal, 300))
                self.assertEqual(client.events[-1], ("move", *goal))
                if start != landing:
                    self.assertEqual(client.events[-2], ("move", *landing))

    async def test_walk_to_nearby_hill_can_take_a_long_detour(self):
        from math import dist

        from l2bot.ai import learner
        from l2bot.data.quests import load_quests
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        if learner.configured_geomap() is None:
            self.skipTest("нет geodata")
        # Начальная позиция с живого прогона Q218 на низком берегу.
        start = (51264, 80543, -4024)
        thalia = load_quests()[218].npc(30371)
        goal = (thalia.x, thalia.y, thalia.z)
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))

        self.assertLess(dist(start, goal), learner.LONG_ROUTE_DISTANCE)
        self.assertTrue(await learner._walk_to(client, *goal, stop_at=145, avoid_aggro=False))
        self.assertGreater(max(event[1] for event in client.events if event[0] == "move"), max(start[0], goal[0]))

    async def test_walk_replans_from_server_position_off_the_planned_leg(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, blocked, drifted, goal = (point(10, 10), point(17, 10), point(13, 11), point(24, 10))
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        original_move = client.move_to

        async def move(x, y, z):
            if (x, y, z) == blocked:
                client.events.append(("move", x, y, z))
                client.world.sync_actor_position(client.world.me.object_id, *drifted)
                return
            await original_move(x, y, z)

        client.move_to = move
        with (
            patch.object(learner, "time", SimpleNamespace(monotonic=client.clock)),
            patch.object(learner.asyncio, "sleep", side_effect=client.sleep),
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_path", side_effect=([blocked], [goal])) as planner,
        ):
            self.assertTrue(await learner._walk_to(client, *goal, 0))
        self.assertEqual([call.args[1] for call in planner.call_args_list], [start, drifted])
        self.assertEqual(client.events, [("move", *blocked), ("move", *goal)])

    async def test_walk_aborts_slow_search_before_combat_movement(self):
        import asyncio
        import time
        from unittest.mock import patch

        from l2bot.ai import learner
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, goal = point(10, 10), point(24, 10)
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        attacked, searching, stopped = asyncio.Event(), asyncio.Event(), asyncio.Event()
        loop = asyncio.get_running_loop()

        def find_path(*args, cancelled, **kwargs):
            loop.call_soon_threadsafe(searching.set)
            deadline = time.monotonic() + 3.0
            while time.monotonic() < deadline:
                if cancelled():
                    loop.call_soon_threadsafe(stopped.set)
                    return None
                time.sleep(0.01)
            return [goal]

        with (
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_path", side_effect=find_path),
        ):
            walking = asyncio.create_task(learner._walk_to(client, *goal, stop_at=0, aborting=attacked.is_set))
            await asyncio.wait_for(searching.wait(), 2.0)
            attacked.set()
            self.assertFalse(await asyncio.wait_for(walking, 1.5))
            await asyncio.wait_for(stopped.wait(), 1.0)
        self.assertEqual(client.events, [])

    async def test_walk_times_out_threat_replan_without_using_late_route(self):
        import asyncio
        import time
        from unittest.mock import patch

        from l2bot.ai import learner
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, goal = point(10, 10), point(27, 10)
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        legs = [point(gx, 10) for gx in range(11, 12 + learner.AGGRO_CHECK_EVERY)]
        loop = asyncio.get_running_loop()
        stopped = asyncio.Event()

        def plan(_terrain, origin, _goal, _stop_at, *, cancelled, **_options):
            if origin == start:
                return legs
            until = time.monotonic() + 1.5
            while time.monotonic() < until:
                if cancelled():
                    loop.call_soon_threadsafe(stopped.set)
                    return None
                time.sleep(0.01)
            return [goal]

        with (
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_path", side_effect=plan),
            patch.object(learner, "_new_threat_on_path", return_value=True),
            patch.object(learner, "AGGRO_REPLAN_TIMEOUT", 0.5),
        ):
            self.assertFalse(await learner._walk_to(client, *goal, stop_at=0))
            await asyncio.wait_for(stopped.wait(), 2.0)
        self.assertEqual(client.events, [("move", *leg) for leg in legs[:learner.AGGRO_CHECK_EVERY]])

    async def test_aggro_area_stays_known_after_mob_leaves_view(self):
        from unittest.mock import patch

        from l2bot.ai import learner
        from l2bot.world.state import Actor
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        start, first, second = point(10, 10), point(16, 10), point(23, 10)
        client = FakeClient(make_world(x=start[0], y=start[1], z=start[2]))
        mob = Actor(5, npc_id=20933, x=first[0], y=first[1] + 200, z=first[2], is_attackable=True)
        client.world.npcs[mob.object_id] = mob
        seen_aggro = {}
        with (
            patch.object(learner, "configured_geomap", return_value=GridMap(30)),
            patch.object(learner, "find_path", side_effect=([first], [second])) as planner,
            patch("l2bot.world.state.npc_combat_info", return_value=SimpleNamespace(aggro_range=1000)),
        ):
            self.assertTrue(await learner._walk_to(client, *first, stop_at=0, seen_aggro=seen_aggro))
            client.world.npcs.clear()
            self.assertTrue(await learner._walk_to(client, *second, stop_at=0, seen_aggro=seen_aggro))
        self.assertEqual(planner.call_count, 2)
        self.assertEqual(planner.call_args.kwargs["aggro_areas"], ((mob.x, mob.y, mob.z, 1000),))

    async def test_hatu_approach_has_enough_time_to_walk(self):
        from unittest.mock import AsyncMock, patch

        from l2bot.ai import zone_guide
        from l2bot.world.state import Actor, WorldState

        me = Actor(1, x=34456, y=188111, z=-2976, level=39)
        goal = (20966, 184679, -3288)
        client = SimpleNamespace(world=WorldState(me=me))
        walk = AsyncMock(return_value=True)
        with (
            patch.object(zone_guide, "_walk_far", walk),
            patch.object(zone_guide, "_gatekeeper_towards", AsyncMock(return_value=(False, ""))),
            patch.object(zone_guide, "_escape_pocket", AsyncMock(return_value=False)),
        ):
            ok, note = await zone_guide.travel_to_point(client, *goal, lambda: False)
        self.assertTrue(ok, note)
        self.assertGreaterEqual(walk.await_args.kwargs["timeout"], me.distance_to(goal) / 25.0)


class LinkAvoidTests(unittest.TestCase):
    @requires_acis_datapack
    def test_prefers_mob_without_aggressive_neighbour_live_round4(self):
        from l2bot.data.combat_stats import npc_combat_info
        from l2bot.world.state import Actor, WorldState

        calm, aggressive = 16019, 20545
        aggro = npc_combat_info(aggressive).aggro_range
        self.assertGreater(aggro, 0)
        npcs = {
            10: Actor(10, npc_id=calm, is_attackable=True, x=300, y=0, z=0, hp=100, max_hp=100),
            11: Actor(11, npc_id=aggressive, is_attackable=True, x=300 + aggro // 2, y=0, z=0, hp=100, max_hp=100),
            12: Actor(12, npc_id=calm, is_attackable=True, x=-600, y=0, z=0, hp=100, max_hp=100),
        }
        world = WorldState(me=Actor(1, x=0, y=0, z=0), npcs=npcs)
        mob = world.nearest_mob(3000, npc_ids={calm})
        self.assertEqual(mob.object_id, 12)


class ServerMoveLandingTests(unittest.TestCase):
    def test_no_drop_under_overhang_live_round4_shyslassys_ledge(self):
        # Живой круг 4: бот на уступе -1696, рядом обрыв до -3488 под навесом -920 — сервер шаг не пускал.
        from l2bot.geo.conv import configured_geomap

        terrain = configured_geomap()
        if terrain is None:
            self.skipTest("нет geodata")
        gx, gy = geo_xy(-6708, 56832)
        region, x, y = terrain._locate(gx + 1, gy)
        self.assertIsNotNone(region.layer_below(x, y, -1696 + STEP_CEILING))
        self.assertIsNone(terrain.landing(gx + 1, gy, -1696))
        self.assertIsNone(find_route(terrain, (-6708, 56832, -1696), (-3115, 52948, -3432), 300))


class PocketTests(unittest.TestCase):
    def test_trapped_on_tiny_island_not_on_open_field(self):
        walls = {(x, y) for x in range(10) for y in range(10) if not (4 <= x <= 5 and 4 <= y <= 5)}
        from l2bot.geo.pathfind import trapped
        self.assertTrue(trapped(GridMap(10, walls), point(4, 4)))
        self.assertFalse(trapped(GridMap(60), point(30, 30)))

    def test_real_shyslassys_ledge_is_a_pocket_live_round4(self):
        from l2bot.geo.conv import configured_geomap
        from l2bot.geo.pathfind import trapped

        terrain = configured_geomap()
        if terrain is None:
            self.skipTest("нет geodata")
        self.assertTrue(trapped(terrain, (-6708, 56832, -1696)))
        self.assertFalse(trapped(terrain, (-4904, 105048, -2936)))


class PocketEscapeTests(unittest.IsolatedAsyncioTestCase):
    async def test_travel_uses_soe_when_trapped(self):
        from unittest.mock import AsyncMock, patch

        from l2bot.ai import zone_guide
        from l2bot.world.state import Actor, WorldState

        world = WorldState(me=Actor(1, x=-6708, y=56832, z=-1696))
        world.item_object_id = lambda item_id: 77 if item_id == 736 else 0
        client = SimpleNamespace(world=world)
        soe = AsyncMock(return_value=True)
        with patch("l2bot.geo.conv.configured_geomap", return_value=object()), patch("l2bot.ai.zone_guide._use_soe", soe):
            with patch("l2bot.geo.pathfind.trapped", return_value=True):
                self.assertTrue(await zone_guide._escape_pocket(client, lambda: False))
            with patch("l2bot.geo.pathfind.trapped", return_value=False):
                self.assertFalse(await zone_guide._escape_pocket(client, lambda: False))
        soe.assert_awaited_once()


class AggroReplanTests(unittest.TestCase):
    def test_new_aggressive_mob_on_path_triggers_replan_live_round4_q211(self):
        from unittest.mock import patch

        from l2bot.ai.learner import _new_threat_on_path
        from l2bot.world.state import Actor, WorldState

        world = WorldState(me=Actor(1, x=0, y=0, z=0, level=38))
        world.npcs[5] = Actor(5, npc_id=1_020_933, x=3000, y=200, z=0, level=40, is_attackable=True)
        ahead = [(x, 0, 0) for x in range(0, 4000, 100)]
        info = SimpleNamespace(aggro_range=1000)
        with patch("l2bot.ai.learner.npc_combat_info", return_value=info):
            self.assertTrue(_new_threat_on_path(world, ahead, set()))
            self.assertFalse(_new_threat_on_path(world, ahead, {5}))  # уже учтён при планировании
            world.npcs[5].level = 30
            self.assertFalse(_new_threat_on_path(world, ahead, set()))  # слабый — не обходим

    def test_static_aggro_spawns_only_compact_camps_near_route(self):
        from l2bot.data.spawns import aggro_spawn_areas

        areas = aggro_spawn_areas((34456, 188111, -2976), (21000, 184700, -3290), 38)
        self.assertTrue(all(r <= 1500 for *_, r in areas))
