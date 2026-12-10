"""Два независимых клиента симулятора через локальный IPC."""

from __future__ import annotations

import asyncio
import multiprocessing
from multiprocessing.managers import SyncManager
import unittest

from l2bot.ai.companion import Companion, Mode
from l2bot.ai.coordinator import Coordinator
from l2bot.ai.party_ipc import PartyIpc
from l2bot.config.loader import PanelConfig, PartyConfig
from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig
from l2bot.world.state import PartyMember
from sim.fake_client import FakeClient
from sim.world_factory import make_world


WORKER_STARTUP_TIMEOUT = 60


def _ipc_client(ipc, name):
    leader_oid, mob_oid = 900, 901
    client = FakeClient(make_world(name=name, object_id=1 if name == "Source" else 2))
    client.world.in_party = True
    client.world.party_leader_id = leader_oid
    client.spawn(mob_oid, 20004, 100)
    if client.world.combat_mob(mob_oid) is None:
        raise RuntimeError("The shared target is missing")
    bot = Companion(client, PartyConfig(leader="Lead", role="healer"))
    coordinator = Coordinator(
        PartySetup(".", "Lead", SpawnConfig(), FormationConfig(), PanelConfig(enabled=False)), ipc=ipc,
    )
    return coordinator, bot, leader_oid, mob_oid


def _own_target_and_heal(ipc, ready, acquired, finished, output):
    coordinator, bot, leader, target = _ipc_client(ipc, "Source")
    ready.wait(timeout=WORKER_STARTUP_TIMEOUT)
    bot.client.world.set_leader_target(target)
    coordinator.register(bot)
    output.put(("source", coordinator.may_heal(bot, leader, 15)))
    acquired.set()
    if not finished.wait(15):
        raise RuntimeError("Peer did not finish")


def _observe_target_and_try_heal(ipc, ready, acquired, finished, output):
    try:
        coordinator, bot, leader, _ = _ipc_client(ipc, "Peer")
        coordinator.register(bot)
        ready.wait(timeout=WORKER_STARTUP_TIMEOUT)
        if not acquired.wait(15):
            raise RuntimeError("Other worker did not publish")
        allowed_to_heal = coordinator.may_heal(bot, leader, 15)
        reply = asyncio.run(coordinator.handle_party_text("Lead", "Peer стой"))
        output.put((
            "peer", coordinator.assist_target(bot), allowed_to_heal,
            bot.mode is Mode.STAY, bool(reply),
        ))
    finally:
        finished.set()


class PartyIpcTests(unittest.TestCase):
    def test_current_bot_leader_position_requires_fresh_matching_party_presence(self):
        from threading import RLock
        from types import SimpleNamespace
        from unittest.mock import patch

        ipc = PartyIpc(SimpleNamespace(dict=dict, RLock=RLock))
        coordinator, leader, _, _ = _ipc_client(ipc, "Source")
        _, member, _, _ = _ipc_client(ipc, "Peer")
        source = leader.client.world
        observer = member.client.world
        observer.party_leader_id = source.party_leader_id = source.me.object_id
        source.upsert_party_member(PartyMember(observer.me.object_id, observer.me.name))
        observer.upsert_party_member(PartyMember(source.me.object_id, source.me.name, x=-80872, y=149760, z=-3040))
        destination = (-89764, 105379, -3584)
        source.sync_actor_position(source.me.object_id, *destination)
        with patch("l2bot.ai.party_ipc.time.monotonic", return_value=100):
            coordinator.register(leader)
            self.assertEqual(coordinator.bot_leader_position(member), destination)
            observer.party[source.me.object_id].name = "Different"
            self.assertIsNone(coordinator.bot_leader_position(member))
            observer.party[source.me.object_id].name = source.me.name
        with patch("l2bot.ai.party_ipc.time.monotonic", return_value=106):
            self.assertIsNone(coordinator.bot_leader_position(member))

    def test_registered_local_bot_is_addressable_after_presence_expires(self):
        from threading import RLock
        from types import SimpleNamespace
        from unittest.mock import patch

        ipc = PartyIpc(SimpleNamespace(dict=dict, RLock=RLock))
        coordinator, peer, _, _ = _ipc_client(ipc, "Peer")
        other, source, _, _ = _ipc_client(ipc, "Source")
        with patch("l2bot.ai.party_ipc.time.monotonic", return_value=100):
            coordinator.register(peer)
            other.register(source)
            self.assertEqual(coordinator.bot_names(), ["Peer", "Source"])
        with patch("l2bot.ai.party_ipc.time.monotonic", return_value=106):
            self.assertEqual(ipc.active(), [])
            self.assertEqual(coordinator.bot_names(), ["Peer"])
            reply = asyncio.run(coordinator.handle_party_text("Lead", "Peer стой"))
            self.assertTrue(reply)
            self.assertIs(peer.mode, Mode.STAY)

    def test_two_spawned_workers_share_assist_target_and_heal_reservation(self):
        context = multiprocessing.get_context("spawn")
        manager = SyncManager(address=("127.0.0.1", 0), ctx=context)
        with manager:
            ipc = PartyIpc(manager)
            ready = context.Barrier(3)
            acquired, finished = context.Event(), context.Event()
            output = context.Queue()
            workers = [
                context.Process(target=target, args=(ipc, ready, acquired, finished, output))
                for target in (_own_target_and_heal, _observe_target_and_try_heal)
            ]
            try:
                for process in workers:
                    process.start()
                # Keep the response deadline separate from Windows spawn and datapack loading.
                ready.wait(timeout=WORKER_STARTUP_TIMEOUT)
                result = {first: details for first, *details in (output.get(timeout=15), output.get(timeout=15))}
                self.assertEqual(result["source"], [True])
                self.assertEqual(result["peer"], [901, False, True, True])
                for process in workers:
                    process.join(timeout=10)
                    self.assertEqual(process.exitcode, 0)
            finally:
                finished.set()
                for process in workers:
                    if process.pid is not None:
                        if process.is_alive():
                            process.terminate()
                        process.join()
                    process.close()
                output.close()
                output.join_thread()
