import struct
import time
import unittest

from l2bot.ai.companion import Companion
from l2bot.commands.intents import Command, Intent
from l2bot.config.loader import PartyConfig
from l2bot.data.shops import ADENA_ID
from l2bot.events import EventBus, EventKind
from l2bot.protocol import opcodes as op
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor
from sim.fake_client import FakeClient
from sim.world_factory import make_world


def status_game(game, key, value):
    oid = game.world.me.object_id
    game._dispatch(op.S_STATUS_UPDATE, PacketWriter().c(op.S_STATUS_UPDATE).d(oid).d(1).d(key).d(value).to_bytes())


class EventTests(unittest.IsolatedAsyncioTestCase):
    def test_bad_subscriber_does_not_stop_delivery_and_payload_is_read_only(self):
        bus = EventBus()
        seen = []

        def broken(event):
            event.data["level"] = 900

        bus.subscribe(EventKind.LEVEL_UP, broken)
        bus.subscribe(EventKind.LEVEL_UP, seen.append)
        bus.subscribe(EventKind.LEVEL_UP, seen.append)
        with self.assertLogs("l2bot.events", level="ERROR"):
            bus.emit(EventKind.LEVEL_UP, level=20)
        self.assertEqual([event.data["level"] for event in seen], [20])

    def test_level_event_only_follows_system_message(self):
        game = GameClient(None)
        game.world.me.object_id = 1
        game.world.me.level = 19
        seen = []
        game.world.event_bus.subscribe(EventKind.LEVEL_UP, seen.append)
        message = PacketWriter().c(op.S_SYSTEM_MESSAGE).d(96).to_bytes()
        game._dispatch(op.S_SYSTEM_MESSAGE, message)
        status_game(game, 1, 20)
        status_game(game, 1, 21)
        game._dispatch(op.S_SYSTEM_MESSAGE, message)
        status_game(game, 1, 21)
        self.assertEqual([event.data["level"] for event in seen], [20, 21])

    def test_health_death_and_combat_transitions_are_deduplicated(self):
        game = GameClient(None, low_hp_percent=40)
        game.world.me = Actor(1, hp=100, max_hp=100)
        seen = []
        kinds = [EventKind.ENTER_COMBAT, EventKind.HP_LOW, EventKind.DEATH, EventKind.LEAVE_COMBAT]
        for kind in kinds:
            game.world.event_bus.subscribe(kind, seen.append)
        start = PacketWriter().c(op.S_AUTO_ATTACK_START).d(1).to_bytes()
        game._dispatch(op.S_AUTO_ATTACK_START, start)
        game._dispatch(op.S_AUTO_ATTACK_START, start)
        status_game(game, 9, 39)
        status_game(game, 9, 38)
        death = PacketWriter().c(op.S_DIE).d(1).to_bytes()
        game._dispatch(op.S_DIE, death)
        game._dispatch(op.S_DIE, death)
        self.assertEqual([event.kind for event in seen], kinds)

        game._dispatch(op.S_REVIVE, PacketWriter().c(op.S_REVIVE).d(1).to_bytes())
        game._dispatch(op.S_AUTO_ATTACK_START, start)
        game.world.last_combat_at[1] = time.time() - 30
        game.world.poll_combat_event()
        self.assertEqual(seen[-1].kind, EventKind.LEAVE_COMBAT)

    def test_inventory_delta_and_quest_cond_report_changes_only(self):
        game = GameClient(None)
        seen = []
        game.world.event_bus.subscribe(EventKind.ITEM_OBTAINED, seen.append)
        game.world.event_bus.subscribe(EventKind.QUEST_COND, seen.append)

        def row(count):
            return struct.pack("<HiiiHHHiHHii", 0, 8, ADENA_ID, count, 0, 0, 0, 0, 0, 0, 0, 0)

        inventory = struct.pack("<BHH", op.S_ITEM_LIST, 0, 1) + row(100)
        game._dispatch(op.S_ITEM_LIST, inventory)
        delta = struct.pack("<BHH", op.S_INVENTORY_UPDATE, 1, 2) + row(120)
        game._dispatch(op.S_INVENTORY_UPDATE, delta)
        game._dispatch(op.S_INVENTORY_UPDATE, delta)
        quest = struct.pack("<BHII", op.S_QUEST_LIST, 1, 409, 0x80000003)
        game._dispatch(op.S_QUEST_LIST, quest)
        game._dispatch(op.S_QUEST_LIST, quest)
        game._dispatch(op.S_QUEST_LIST, quest[:-1])
        self.assertEqual([event.kind for event in seen], [EventKind.ITEM_OBTAINED, EventKind.QUEST_COND])
        self.assertEqual(seen[0].data["count"], 20)
        self.assertEqual(seen[1].data["cond"], 2)
        self.assertEqual(game.world.quest_cond(409), 2)

    async def test_accepted_party_intent_and_nearby_arrival(self):
        world = make_world()
        client = FakeClient(world)
        bot = Companion(client, PartyConfig())
        seen = []
        world.event_bus.subscribe(EventKind.CHAT_COMMAND, seen.append)
        world.event_bus.subscribe(EventKind.PLAYER_NEARBY, seen.append)
        bot.handle(Command(Intent.FOLLOW))
        bot.handle(Command(Intent.STAY, source="panel"))
        world.players[33] = Actor(33, name="Tester", x=70)
        await bot.quest.combat.avoid_players()
        await bot.quest.combat.avoid_players()
        self.assertEqual([event.kind for event in seen], [EventKind.CHAT_COMMAND, EventKind.PLAYER_NEARBY])
        self.assertEqual(seen[0].data["intent"], "follow")
        self.assertEqual(seen[1].data["object_id"], 33)
