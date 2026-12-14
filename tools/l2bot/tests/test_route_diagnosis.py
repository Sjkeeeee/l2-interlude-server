"""Офлайн-регрессии маршрутов Q211/Q215 (геодата, без живого сервера)."""
from __future__ import annotations

import os
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
os.environ.setdefault("L2_DATAPACK", str(REPO / "server" / "acis" / "aCis_datapack" / "data"))

from l2bot.data.travel import overland_waypoints  # noqa: E402

CAVE_ENTRANCE = (9340, -112509, -2536)
MARTANKUS = (21171, -107730, -3038)
BEE_HIVE = (34475, 188095, -2976)
BARAHAM = (20966, 184679, -3288)
HATU_MID = (28264, 188063, -3544)
MITHRIL_GK = (171946, -173352, 3440)
SUCCUBUS = (176870, -185282, -3602)


def _terrain():
    from l2bot.geo.conv import configured_geomap

    terrain = configured_geomap()
    if terrain is None:
        return None
    return terrain


class CaveOfTrialsRouteTests(unittest.TestCase):
    # Круг 6: Codex исправил обратный A* (reverse/directed cells) и прошёл пещеру
    # живьём, поэтому ручная цепочка точек Grok снята — путь ищется напрямую.
    def test_no_manual_waypoints_inside_cave(self):
        self.assertEqual(overland_waypoints(*CAVE_ENTRANCE, *MARTANKUS), [])

    def test_no_waypoints_from_orc_village_surface(self):
        # до входа ведёт телепорт Tamil, а не пешая цепочка
        self.assertEqual(overland_waypoints(-45186, -112459, -236, *MARTANKUS), [])

    def test_gludin_bypass_still_present(self):
        pts = overland_waypoints(-80818, 149759, -3040, -92310, 154223, -3284)
        self.assertGreaterEqual(len(pts), 2)


class KnownRouteTests(unittest.TestCase):
    def test_bee_hive_and_hatu_mid_reach_baraham(self):
        terrain = _terrain()
        if terrain is None:
            self.skipTest("нет geodata")
        from l2bot.geo.pathfind import find_route

        for start, name in ((BEE_HIVE, "bee"), (HATU_MID, "hatu")):
            with self.subTest(start=name):
                path = find_route(terrain, start, BARAHAM, 300)
                self.assertIsNotNone(path, name)
                self.assertLess(abs(path[-1][2] - (-3352)), 80)

    def test_mithril_gatekeeper_drop_routes_to_succubus_queen(self):
        from itertools import pairwise

        from l2bot.ai.learner import MITHRIL_DESCENT_RADIUS, MITHRIL_MAX_STEP_DROP
        from l2bot.data.protected_areas import protected_area_at
        from l2bot.geo.pathfind import find_route

        terrain = _terrain()
        if terrain is None:
            self.skipTest("нет geodata")
        path = find_route(
            terrain, MITHRIL_GK, SUCCUBUS, MITHRIL_DESCENT_RADIUS,
            max_drop=MITHRIL_MAX_STEP_DROP, blocked_position=lambda point: protected_area_at(point) is not None,
        )
        self.assertIsNotNone(path)
        self.assertLess(abs(path[-1][2] - SUCCUBUS[2]), 200)
        self.assertLessEqual(max(a[2] - b[2] for a, b in pairwise((MITHRIL_GK, *path))), MITHRIL_MAX_STEP_DROP)


if __name__ == "__main__":
    unittest.main()
