from __future__ import annotations

import asyncio
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch
import time

from l2bot.ai.companion import Companion, PartyConnectionLost
from l2bot.ai.coordinator import Coordinator
from l2bot.ai.party_run import _run_one
from l2bot.commands.intents import Command, Intent
from l2bot.config.loader import PanelConfig, PartyConfig
from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig
from l2bot.protocol import opcodes as op
from l2bot.world.state import Actor, PartyMember
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class PartyReconnectTests(unittest.IsolatedAsyncioTestCase):
    async def test_city_mission_rejoins_moved_leader_before_another_mission(self):
        world = make_world(name="Member", x=0, y=100, z=-50)
        world.upsert_party_member(PartyMember(8, "Leader", x=0, y=900, z=-50))
        world.party_leader_id = 8
        client = FakeClient(world)
        bot = Companion(client, PartyConfig(leader="Leader", auto_assist=True))
        bot.learn.tick = AsyncMock(return_value=True)
        bot.quest.wants_go = Mock(return_value=False)
        bot.quest.tick = AsyncMock(return_value=False)
        await bot._tick()
        world.players[8] = Actor(8, "Leader", x=1400, y=1600, z=-50)

        async def travel(client_arg, x, y, z, aborting, *, stop_at):
            self.assertFalse(aborting())
            world.me.x, world.me.y, world.me.z = x, y, z
            return True, ""

        with patch("l2bot.ai.companion.travel_to_point", AsyncMock(side_effect=travel)) as move:
            await bot._tick()
        self.assertEqual(move.await_args.args[1:4], (1400, 1600, -50))
        world.last_combat_at[8] = time.time()
        bot._support_tick = AsyncMock(return_value=False)
        bot._assist = AsyncMock()
        await bot._tick()
        bot._support_tick.assert_awaited_once()
        bot._assist.assert_awaited_once()
        bot.learn.tick.assert_awaited_once()

    async def test_follows_teleported_bot_leader_when_its_visible_position_is_stale(self):
        town = (-80872, 149760, -3040)  # Gludin position from the Q226 live run.
        destination = (-89764, 105379, -3584)  # Orc Barracks gatekeeper exit from the same run.
        follower = make_world(name="Member", x=town[0], y=town[1], z=town[2])
        source = make_world(object_id=8, name="Leader", x=town[0], y=town[1], z=town[2])
        follower.upsert_party_member(PartyMember(8, "Leader", x=town[0], y=town[1], z=town[2]))
        follower.players[8] = Actor(8, "Leader", x=town[0], y=town[1], z=town[2])
        source.upsert_party_member(PartyMember(follower.me.object_id, follower.me.name))
        source.party_leader_id = follower.party_leader_id = source.me.object_id
        leader = Companion(FakeClient(source), PartyConfig(leader="Leader"))
        member = Companion(FakeClient(follower), PartyConfig(
            leader="Leader", learn_skills="off", quest_mode="off", shop_mode="off",
        ))
        coord = Coordinator(PartySetup(".", "Leader", SpawnConfig(), FormationConfig(), PanelConfig()))
        coord.register(leader)
        coord.register(member)
        source.sync_actor_position(source.me.object_id, *destination)

        async def travel(client, x, y, z, aborting, *, stop_at):
            self.assertFalse(aborting())
            source.party_leader_id = follower.me.object_id
            self.assertTrue(aborting())
            source.party_leader_id = source.me.object_id
            client.world.sync_actor_position(client.world.me.object_id, x, y, z)
            return True, ""

        with patch("l2bot.ai.companion.travel_to_point", AsyncMock(side_effect=travel)) as move:
            await member._tick()
            move.assert_awaited_once()
            self.assertEqual(move.await_args.args[1:4], destination)
            follower.sync_actor_position(follower.me.object_id, *town)
            member.handle(Command(Intent.STAY))
            await member._tick()
            move.assert_awaited_once()

    async def test_disabled_learning_does_not_block_party_assist(self):
        world = make_world(name="Member")
        world.in_party = True
        bot = Companion(FakeClient(world), PartyConfig(
            default_mode="assist", learn_skills="off", quest_mode="off", shop_mode="off",
        ))
        bot.learn.plan = SimpleNamespace(ready=True)
        bot.learn.tick = AsyncMock(return_value=False)
        bot._assist = AsyncMock()

        await bot._tick()

        bot._assist.assert_awaited_once()

    async def test_accepts_configured_leader_again_after_leaving_party(self):
        client = FakeClient(make_world(name="Member"))
        client.answer_party = AsyncMock()
        bot = Companion(client, PartyConfig(leader="Leader"))
        world = client.world
        world.pending_invite_from = "Other"
        await bot._accept_invite()
        client.answer_party.assert_not_awaited()
        world.pending_invite_from = "Leader"
        await bot._accept_invite()
        self.assertEqual(world.pending_invite_from, "")
        world.clear_party()
        world.pending_invite_from = "Leader"
        await bot._accept_invite()
        self.assertEqual(client.answer_party.await_count, 2)
        bot.config.leader = ""
        world.pending_invite_from = "Other"
        await bot._accept_invite()
        self.assertEqual(client.answer_party.await_count, 3)

    async def test_invitation_is_answered_once_even_during_solo_travel(self):
        client = FakeClient(make_world(name="Member"))
        bot = Companion(client, PartyConfig(leader="Leader"))
        bot.zones.traveling = True
        client.world.pending_invite_from = "Leader"
        client.world.pending_invite_revision = 1

        async def send_answer(accept):
            await asyncio.sleep(0)

        client.answer_party = AsyncMock(side_effect=send_answer)
        packet_answer = bot._on_packet(op.S_ASK_JOIN_PARTY, b"")
        self.assertIsNotNone(packet_answer)
        await asyncio.gather(packet_answer, bot._accept_invite())
        client.answer_party.assert_awaited_once_with(True)
        self.assertEqual(client.world.pending_invite_from, "")

    async def test_leader_reinvites_only_known_party_bots_after_relog(self):
        world = make_world(name="Leader")
        client = FakeClient(world)
        client.invite_party = AsyncMock()
        leader = Companion(client, PartyConfig(leader="Leader"))
        peer = Companion(FakeClient(make_world(name="Member", object_id=2)), PartyConfig(leader="Leader"))
        coordinator = Coordinator(PartySetup(".", "Leader", SpawnConfig(), FormationConfig(), PanelConfig()))
        coordinator.register(leader)
        coordinator.register(peer)
        world.players[90] = Actor(90, "Other")
        await leader._invite_missing_party()
        client.invite_party.assert_awaited_once_with("Member", loot_rule=0)
        await leader._invite_missing_party()
        client.invite_party.assert_awaited_once()

        world.upsert_party_member(PartyMember(2, "Member"))
        world.party_leader_id = world.me.object_id
        await leader._invite_missing_party()
        client.invite_party.assert_awaited_once()
        world.party.pop(2)
        leader._party_invite_next = 0
        await leader._invite_missing_party()
        self.assertEqual(client.invite_party.await_count, 2)

    async def test_disconnected_game_session_is_retried_but_bad_initial_login_is_not(self):
        entry = SimpleNamespace(cfg=SimpleNamespace(char_name="Member"))
        client = FakeClient(make_world(name="Member"))
        client.connected = False
        bot = Companion(client, PartyConfig(leader="Leader"))
        with self.assertRaises(PartyConnectionLost):
            await bot.run()
        with (
            patch("l2bot.ai.party_run._run_session", new_callable=AsyncMock) as session,
            patch("l2bot.ai.party_run.asyncio.sleep", new_callable=AsyncMock),
        ):
            session.side_effect = [PartyConnectionLost(), 0]
            self.assertEqual(await _run_one(entry, coordinator=None, panel=None, max_seconds=None), 0)
            self.assertEqual(session.await_count, 2)
            session.reset_mock(side_effect=True)
            session.side_effect = ConnectionError("Invalid login")
            with self.assertRaises(ConnectionError):
                await _run_one(entry, coordinator=None, panel=None, max_seconds=None)
            session.assert_awaited_once()
            # блок IP фильтром login-сервера: повторяем, ожидание держит общий LOGIN_PACER
            from l2bot.protocol.login import LoginBlocked
            session.reset_mock(side_effect=True)
            session.side_effect = [LoginBlocked("ip"), LoginBlocked("ip"), 0]
            self.assertEqual(await _run_one(entry, coordinator=None, panel=None, max_seconds=None), 0)
            self.assertEqual(session.await_count, 3)


class PartyFileLoggingTests(unittest.IsolatedAsyncioTestCase):
    async def test_single_process_party_sets_up_logging_live_flood3(self):
        import l2bot.ai.party_run as party_run
        setup = SimpleNamespace(log_level="DEBUG", log_file="logs/party.log", bots=[])
        with patch.object(party_run, "load_party_setup", return_value=setup), \
                patch.object(party_run, "setup_logging") as logging_setup, \
                patch.object(party_run, "run_party_setup", AsyncMock(return_value=0)):
            self.assertEqual(await party_run.run_party_file("party.yaml"), 0)
        logging_setup.assert_called_once_with("DEBUG", "logs/party.log")
