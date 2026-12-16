import unittest
from unittest.mock import AsyncMock

from l2bot.ai.combat import Combat
from l2bot.ai.zone_guide import travel_to_point
from l2bot.data.protected_areas import protected_area_at, protected_areas
from l2bot.protocol.game import GameClient
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class ProtectedAreaTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.arena = next(area for area in protected_areas() if area.kind == "arena")
        xs, ys = zip(*self.arena.vertices)
        y = (min(ys) + max(ys)) // 2
        z = (self.arena.min_z + self.arena.max_z) // 2
        self.inside = ((min(xs) + max(xs)) // 2, y, z)
        self.start = (min(xs) - 1, y, z)
        self.end = (max(xs) + 1, y, z)

    @requires_acis_datapack
    async def test_refuses_destination_in_arena_and_explains_it(self):
        client = FakeClient(make_world(x=self.start[0], y=self.start[1], z=self.start[2]))
        self.assertEqual(protected_area_at(self.inside), self.arena)
        ok, note = await travel_to_point(client, *self.inside, lambda: False)
        self.assertFalse(ok)
        self.assertIn(self.arena.label, note)
        self.assertEqual(client.events, [])

    @requires_acis_datapack
    async def test_move_checks_crossing_height_and_permits_exit(self):
        game = GameClient(None)
        game._send = AsyncMock()
        game.world.me.x, game.world.me.y, game.world.me.z = self.start
        await game.move_to(*self.end)
        game._send.assert_not_awaited()
        client = FakeClient(game.world)
        mob = client.spawn(44, 20545, *self.end)
        self.assertIsNone(game.world.combat_mob(mob.object_id))

        game.world.me.z = self.arena.max_z + 1
        await game.move_to(*self.end[:2], game.world.me.z)
        game._send.assert_awaited_once()

        game._send.reset_mock()
        game.world.me.x, game.world.me.y, game.world.me.z = self.inside
        await game.move_to(*self.end)
        game._send.assert_awaited_once()

    @requires_acis_datapack
    async def test_combat_pauses_and_notifies_once_per_entry(self):
        world = make_world(x=self.inside[0], y=self.inside[1], z=self.inside[2])
        client = FakeClient(world)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        mob = client.spawn(44, 20545, *self.inside)
        world.target_id = mob.object_id
        client.cancel_target = AsyncMock(wraps=client.cancel_target)
        self.assertTrue(await combat.pause_in_protected_area())
        self.assertTrue(await combat.pause_in_protected_area())
        client.cancel_target.assert_awaited_once()
        self.assertEqual([name for name, *_ in client.events], ["say_all"])
        world.me.x, world.me.y, world.me.z = self.end
        self.assertFalse(await combat.pause_in_protected_area())
