import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock

from l2bot.ai.companion import Companion, Mode
from l2bot.commands.intents import Command, Intent
from l2bot.config.loader import PartyConfig, load_config
from l2bot.events import EventKind
from l2bot.plugins import PluginRuntime, load_rules
from l2bot.world.state import Actor
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class PluginTests(unittest.IsolatedAsyncioTestCase):
    async def test_configured_example_delivers_level_message_and_stop_discards_queue(self):
        world = make_world(level=20)
        world.in_party = True
        client = FakeClient(world)
        config = PartyConfig(
            plugins=("level_twenty",), default_mode="stay", quest_mode="off", learn_skills="off", shop_mode="off",
        )
        bot = Companion(client, config)
        world.event_bus.emit(EventKind.LEVEL_UP, level=19)
        world.event_bus.emit(EventKind.LEVEL_UP, level=20)
        await bot._tick()
        self.assertEqual(client.events, [("say_party", "Достиг 20-го уровня.")])

        world.event_bus.emit(EventKind.LEVEL_UP, level=20)
        bot.handle(Command(Intent.STOP))
        world.event_bus.emit(EventKind.LEVEL_UP, level=20)
        bot.handle(Command(Intent.STAY))
        await bot._tick()
        self.assertEqual(len(client.events), 1)

    async def test_only_eligible_leader_target_is_selected_and_send_errors_are_local(self):
        world = make_world()
        world.in_party = True
        client = FakeClient(world)
        bot = Companion(client, PartyConfig())
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "example.py").write_text(
                'on("quest_cond", world={"in_party": True}, select_target="leader_target")\n'
                'on("level_up", set_mode="stay")\n'
                'on("hp_low", say_party="Восстанавливаю здоровье.")\n',
                encoding="utf-8",
            )
            bot.plugins = PluginRuntime(world.event_bus, load_rules(("example",), root), bot._plugin_snapshot)
        world.players[21] = Actor(21)
        world.leader_target_id = 21
        world.event_bus.emit(EventKind.QUEST_COND)
        await bot._plugin_tick()
        self.assertEqual(client.events, [])
        mob = client.spawn(22, 20545, 90)  # Young Keltir, data/xml/npcs/20000-20999.xml
        world.leader_target_id = mob.object_id
        world.event_bus.emit(EventKind.QUEST_COND)
        await bot._plugin_tick()
        self.assertEqual(client.events, [("action", mob.object_id)])

        client.say_party = AsyncMock(side_effect=ConnectionError("closed"))
        world.event_bus.emit(EventKind.HP_LOW)
        world.event_bus.emit(EventKind.LEVEL_UP)
        with self.assertLogs("l2bot.companion", level="ERROR"):
            self.assertTrue(await bot._plugin_tick())
        self.assertTrue(await bot._plugin_tick())
        self.assertEqual(bot.mode, Mode.STAY)

    def test_rejects_python_execution_and_keeps_other_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "valid.py").write_text('on("level_up", say_party="Привет.")\n', encoding="utf-8")
            (root / "bad_import.py").write_text('import math\n', encoding="utf-8")
            (root / "bad_call.py").write_text('on("level_up", say_party=str(1))\n', encoding="utf-8")
            with self.assertLogs("l2bot.plugins", level="WARNING") as errors:
                rules = load_rules(("bad_import", "bad_call", "valid"), root)
            self.assertEqual(len(errors.records), 2)
            self.assertEqual([rule.action.value for rule in rules], ["Привет."])

    def test_config_plugin_names_are_relative_basenames(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bot.yaml"
            path.write_text("party: {plugins: [level_twenty]}\n", encoding="utf-8")
            self.assertEqual(load_config(path).party.plugins, ("level_twenty",))
            path.write_text("party: {plugins: ['../outside']}\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "party.plugins"):
                load_config(path)
