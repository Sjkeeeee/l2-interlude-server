import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.hunter import Hunter
from l2bot.ai.recovery import DeathRecovery
from l2bot.config.loader import HuntConfig
from l2bot.data.travel import town_at
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import RestartPoint
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class RecoveryTests(unittest.IsolatedAsyncioTestCase):
    def test_die_advertises_restart_choices_and_records_old_experience(self):
        client = GameClient(None)
        client.world = make_world()
        client.world.exp = 4000
        client.world.experience_revision = 3
        wire = PacketWriter().c(0x06).d(1).d(1).d(1).d(0).d(1).d(0).d(0)
        client._dispatch(0x06, wire.to_bytes())
        self.assertTrue(client.world.me.is_dead)
        self.assertEqual(client.world.restart_points, {RestartPoint.TOWN, RestartPoint.CLAN_HALL})
        self.assertEqual(client.world.death_experience, (4000, 3))

    async def test_late_teleport_is_handled_with_one_restart_request(self):
        world = make_world()
        world.mark_dead(world.me.object_id)
        client = FakeClient(world)
        client.clear_teleport = lambda: setattr(world, "last_teleport", None)
        client.request_restart_point = AsyncMock()
        client.wait_teleport = AsyncMock(return_value=None)

        async def appear():
            world.mark_revived(world.me.object_id)

        client.appearing = AsyncMock(side_effect=appear)
        recovery = DeathRecovery(client, client.clock, client.sleep)
        report = AsyncMock()
        self.assertIsNone(await recovery.attempt("castle", report))
        self.assertIsNone(await recovery.attempt("castle", report))
        world.last_teleport = (100, 100, -200)
        result = await recovery.attempt("castle", report)
        self.assertEqual(result.location, world.last_teleport)
        self.assertFalse(world.me.is_dead)
        client.request_restart_point.assert_awaited_once_with(RestartPoint.TOWN)
        client.appearing.assert_awaited_once()
        report.assert_awaited_once()

    async def test_hunter_revives_and_returns_to_last_hunting_position(self):
        world = make_world(x=1000, y=2000, z=-80)
        client = FakeClient(world)
        client.spawn(90, 20545, 1010, 2000, -80)
        world.exp = 4000
        world.experience_revision = 3
        world.restart_points = frozenset({RestartPoint.TOWN})
        town = town_at(-12787, 122779)
        client.wait_teleport = AsyncMock(return_value=(town.x, town.y, town.z))
        client.clear_teleport = lambda: None
        client.request_restart_point = AsyncMock()

        async def appear():
            world.sync_actor_position(world.me.object_id, town.x, town.y, town.z)
            world.mark_revived(world.me.object_id)
            world.experience_revision += 1
            world.exp = 3900

        client.appearing = AsyncMock(side_effect=appear)
        client.on_hit = lambda oid: world.mark_dead(world.me.object_id)
        settings = HuntConfig(pickup=False)
        combat = Combat(client, hunt=settings, clock=client.clock, sleep=client.sleep)
        hunter = Hunter(client, settings, combat=combat)

        async def return_to(client_arg, x, y, z, aborting):
            self.assertFalse(aborting())
            hunter.stop()
            return True, ""

        with patch("l2bot.ai.hunter.travel_to_point", AsyncMock(side_effect=return_to)) as travel:
            await hunter.run(max_seconds=5)
        self.assertFalse(world.me.is_dead)
        self.assertEqual(travel.await_args.args[1:4], (1000, 2000, -80))
        self.assertTrue(any(event[0] == "say_all" and "100 EXP" in event[1] for event in client.events))
