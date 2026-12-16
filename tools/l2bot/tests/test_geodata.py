from pathlib import Path
from math import dist
import tempfile
import unittest
from xml.etree import ElementTree
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from l2bot.ai.learner import _walk_to
from l2bot.data.combat_stats import npc_combat_info
from l2bot.data.shops import walk_waypoints
from l2bot.geo.conv import (
    ALL_DIRECTIONS, EAST, NORTH, SOUTH, WEST, Cell, ConvRegion, GeoMap,
    cell_center, geo_xy,
)
from l2bot.geo.pathfind import find_path
from l2bot.world.state import Actor, WorldState
from sim.acis_fixture import requires_acis_datapack


FIXTURE = Path(__file__).parent / "fixtures" / "geo" / "16_10_conv.dat"


class FixtureMap(GeoMap):
    def __init__(self):
        super().__init__(FIXTURE.parent)
        self.region = ConvRegion(FIXTURE.read_bytes(), blocks_per_side=2)

    def _locate(self, gx, gy):
        region = self.region if 0 <= gx < 16 and 0 <= gy < 16 else None
        return region, gx, gy


class ConvTests(unittest.TestCase):
    def setUp(self):
        self.payload = FIXTURE.read_bytes()
        self.region = ConvRegion(self.payload, blocks_per_side=2)

    def test_signed_heights_and_x_major_cell_order(self):
        self.assertEqual(self.region.cell(2, 0, 0), Cell(-80, NORTH | SOUTH | WEST))
        self.assertEqual(self.region.cell(3, 4, 0), Cell(-80, NORTH | SOUTH | EAST))
        self.assertEqual(self.region.cell(2, 6, 0), Cell(-80, ALL_DIRECTIONS))
        self.assertEqual(self.region.cell(0, 10, 90), Cell(-80, ALL_DIRECTIONS))

    def test_multilayer_chooses_height_near_current_floor(self):
        self.assertEqual(self.region.cell(8, 0, 25), Cell(64, EAST | WEST))
        self.assertEqual(self.region.cell(8, 0, -80), Cell(-80, ALL_DIRECTIONS))
        self.assertEqual(self.region.cell(8, 0, -8), Cell(-80, ALL_DIRECTIONS))
        self.assertEqual(self.region.layer_below(8, 0, 65), Cell(64, EAST | WEST))
        self.assertEqual(self.region.layer_below(8, 0, 64), Cell(-80, ALL_DIRECTIONS))
        self.assertIsNone(self.region.layer_below(8, 0, -80))

    def test_truncated_region_and_out_of_range_cell(self):
        with self.assertRaisesRegex(ValueError, "region"):
            ConvRegion(self.payload[:-3], blocks_per_side=2)
        with self.assertRaises(IndexError):
            self.region.cell(-1, 0, 0)

    def test_map_interprets_exit_and_distinguishes_unknown_terrain(self):
        map_ = FixtureMap()
        self.assertEqual(geo_xy(*cell_center(8, 0)), (8, 0))
        self.assertEqual(map_.height_at(*cell_center(8, 0), -100), -80)
        self.assertFalse(map_.can_step(2, 0, -80, 3, 0))
        self.assertTrue(map_.can_step(2, 6, -80, 3, 6))
        self.assertIsNone(map_.can_step(0, 0, -80, -1, 0))
        with tempfile.TemporaryDirectory() as root:
            self.assertIsNone(GeoMap(Path(root)).height_at(*cell_center(2, 0), 0))


class PathTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.map = FixtureMap()
        self.start = (*cell_center(2, 2), -80)
        self.goal = (*cell_center(3, 2), -80)

    def test_astar_walks_around_the_wall(self):
        path = find_path(self.map, self.start, self.goal, 0)
        self.assertEqual(path, [(*cell_center(2, 6), -80), (*cell_center(3, 6), -80), self.goal])

    def test_missing_region_inaccessible_upper_floor_and_search_budget(self):
        self.assertIsNone(find_path(self.map, self.start, (*cell_center(0, -1), -80), 0))
        self.assertIsNone(find_path(self.map, self.start, (*cell_center(8, 0), 64), 0))
        self.assertIsNone(find_path(self.map, self.start, self.goal, 0, max_nodes=1))

    @requires_acis_datapack
    def test_uses_actual_npc_aggro_and_can_route_around_observed_exposure(self):
        calm, aggressive = 16019, 20545
        self.assertEqual(npc_combat_info(calm).aggro_range, 0)
        self.assertGreater(npc_combat_info(aggressive).aggro_range, 0)
        world = WorldState(npcs={10: Actor(10, npc_id=calm, is_attackable=True),
                                 11: Actor(11, npc_id=aggressive, is_attackable=True),
                                 12: Actor(12, npc_id=aggressive, is_attackable=True, is_dead=True)})
        self.assertEqual(world.visible_aggro_areas(), ((0, 0, 0, npc_combat_info(aggressive).aggro_range),))
        exposure = (*cell_center(2, 6), -80, 7)
        path = find_path(self.map, self.start, self.goal, 0, aggro_areas=(exposure,))
        self.assertEqual(path[-1], self.goal)
        for a, b in zip([self.start, *path], path):
            covers_x = min(a[0], b[0]) <= exposure[0] <= max(a[0], b[0])
            covers_y = min(a[1], b[1]) <= exposure[1] <= max(a[1], b[1])
            self.assertFalse(covers_x and covers_y)

    def test_elven_village_platform_and_door_fallback_use_xml_spawns(self):
        from l2bot.data.datapack import datapack_xml_dir

        xml = datapack_xml_dir()
        spawn_file = xml / "spawnlist" / "21_19.xml" if xml else None
        if spawn_file is None or not spawn_file.is_file():
            self.skipTest("нет spawnlist/21_19.xml в datapack")
        npcs = ElementTree.parse(spawn_file).iter("npc")
        positions = {
            int(node.attrib["id"]): tuple(map(int, pos.split(";")[:3]))
            for node in npcs if (pos := node.get("pos"))
        }
        start, goal = positions[30154], positions[30150]
        points = walk_waypoints(*start, *goal)
        self.assertGreaterEqual(len(points), 2)
        self.assertTrue(set(points).issubset(set(positions.values())))
        self.assertLess(abs(points[0][2] - start[2]), 80)
        self.assertLess(abs(points[-1][2] - goal[2]), 90)
        self.assertLess(dist(points[-1][:2], goal[:2]), 420)

    async def test_walking_uses_geo_route_and_legacy_without_terrain(self):
        me = Actor(1, x=self.start[0], y=self.start[1], z=self.start[2])
        world = WorldState(me=me)

        async def move_to(x, y, z):
            me.x, me.y, me.z = x, y, z

        client = SimpleNamespace(world=world, move_to=AsyncMock(side_effect=move_to), validate_position=AsyncMock())
        with patch("l2bot.ai.learner.configured_geomap", return_value=self.map):
            self.assertTrue(await _walk_to(client, *self.goal, 0))
        self.assertEqual([c.args for c in client.move_to.await_args_list], find_path(self.map, self.start, self.goal, 0))
        client.move_to.reset_mock()
        me.x, me.y, me.z = self.start
        goal = self.start[0] + 256, self.start[1], self.start[2]
        with (
            patch("l2bot.ai.learner.configured_geomap", return_value=None),
            patch("l2bot.data.travel.overland_waypoints", return_value=[]),
            patch("l2bot.data.shops.walk_waypoints", return_value=[]),
        ):
            self.assertTrue(await _walk_to(client, *goal, 100))
        client.move_to.assert_awaited_once_with(goal[0] - 100, goal[1], goal[2])

    async def test_geo_leg_reached_with_server_z_offset_live_gludio(self):
        # Раунд 3, Глудио: сервер ставит персонажа на z -3089 при узле -3112 — нога не засчитывалась,
        # 16-ед. ноги не давали «сдвинуться на 60», и путь бросался.
        me = Actor(1, x=self.start[0], y=self.start[1], z=self.start[2])

        async def move_to(x, y, z):
            me.x, me.y, me.z = x, y, z + 23

        client = SimpleNamespace(world=WorldState(me=me), move_to=AsyncMock(side_effect=move_to),
                                 validate_position=AsyncMock())
        with patch("l2bot.ai.learner.configured_geomap", return_value=self.map):
            self.assertTrue(await _walk_to(client, *self.goal, 0, timeout=20))
        self.assertEqual([c.args for c in client.move_to.await_args_list][:3],
                         find_path(self.map, self.start, self.goal, 0)[:3])

    async def test_walking_replans_when_server_stops_at_closed_passage(self):
        me = Actor(1, x=self.start[0], y=self.start[1], z=self.start[2])
        blocked = cell_center(3, 6)
        denial_count = 0

        async def move_to(x, y, z):
            nonlocal denial_count
            if (x, y) == blocked and (me.x, me.y) == cell_center(2, 6):
                denial_count += 1
                return
            me.x, me.y, me.z = x, y, z

        client = SimpleNamespace(
            world=WorldState(me=me), move_to=AsyncMock(side_effect=move_to), validate_position=AsyncMock(),
        )
        with patch("l2bot.ai.learner.configured_geomap", return_value=self.map):
            self.assertTrue(await _walk_to(client, *self.goal, 0))
        self.assertEqual(denial_count, 1)
        self.assertIn((*cell_center(2, 7), -80), [call.args for call in client.move_to.await_args_list])



class GeodataRootTests(unittest.TestCase):
    def test_finds_test_server_geodata_without_env_live_round3(self):
        import os
        from pathlib import Path
        from unittest.mock import patch
        from l2bot.geo.conv import geodata_root
        with patch.dict(os.environ, {"L2_GEODATA": ""}):
            root = geodata_root()
        repo = Path(__file__).resolve().parents[1]
        server = [repo / "server" / "gameserver" / "data" / "geodata", repo / "server" / "dist" / "gameserver" / "data" / "geodata"]
        if not any(p.is_dir() for p in server):
            self.skipTest("нет geodata тестового сервера")
        self.assertIsNotNone(root)
        self.assertTrue(any(root.glob("*_conv.dat")))

    def test_gludio_respawn_to_gatekeeper_path_is_found_live_round3(self):
        from l2bot.geo.conv import configured_geomap
        from l2bot.geo.pathfind import find_path
        terrain = configured_geomap()
        if terrain is None:
            self.skipTest("нет geodata")
        path = find_path(terrain, (-15311, 124119, -3112), (-12736, 122816, -3114), 150)
        self.assertIsNotNone(path)
