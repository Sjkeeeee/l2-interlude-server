import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock

from l2bot.ai.companion import Companion, Mode
from l2bot.config.loader import BuffSpec, NluConfig, PartyConfig, load_config
from l2bot.macros import parse_macros
from l2bot.panel.snapshot import dispatch_text
from l2bot.protocol import opcodes as op
from l2bot.world.state import ChatLine, PartyMember
from sim.fake_client import FakeClient
from sim.world_factory import make_world


class MacroTests(unittest.IsolatedAsyncioTestCase):
    def setup_bot(self, steps):
        client = FakeClient(make_world(level=20, name="Companion"))
        config = PartyConfig(
            macros=parse_macros({"сбор": steps}), leader="Leader", default_mode="stay",
            quest_mode="off", learn_skills="off", shop_mode="off", auto_buff=False,
        )
        bot = Companion(client, config, NluConfig(enabled=True))
        client.world.upsert_party_member(PartyMember(8, "Leader", x=500))
        client.world.party_leader_id = 8
        return bot, client

    async def test_leader_chat_runs_buff_sit_stand_follow_in_order(self):
        bot, client = self.setup_bot(["баф", "сядь", "встань", "за мной"])
        wind_walk = 1204  # data/xml/skills/1200-1299.xml
        client.learn(wind_walk)
        bot.config.buffs = [BuffSpec(wind_walk, on_leader=False, on_party=False)]

        async def cast(target, skill, **kwargs):
            client.events.append(("buff", skill, target))
            return True

        bot._cast_on = AsyncMock(side_effect=cast)
        chat = client.world.chat
        chat.append(ChatLine(9, op.SAY_PARTY, "Other", "макрос сбор"))
        await bot._drain_chat()
        self.assertFalse(bot.macros.active)
        chat.append(ChatLine(8, op.SAY_PARTY, "Leader", "макрос сбор"))
        await bot._drain_chat()
        self.assertTrue(bot.macros.active)
        client.events.clear()
        for _ in range(7):
            await bot._tick()
        self.assertEqual([event[0] for event in client.events], ["buff", "sit", "stand", "move"])
        self.assertEqual(bot.mode, Mode.FOLLOW)
        self.assertFalse(bot.macros.active)

    async def test_panel_macro_waits_for_combat_and_stops_before_second_step(self):
        bot, client = self.setup_bot(["сядь", "встань"])
        result = await dispatch_text(bot, "макрос сбор")
        self.assertEqual(result["intents"], ["run_macro"])
        client.world.mark_combat(client.world.me.object_id, stance=True)
        await bot._tick()
        self.assertEqual(client.events, [])
        client.end_combat()
        await bot._tick()
        self.assertEqual(client.events, [("sit",)])
        await dispatch_text(bot, "stop")
        await bot._tick()
        self.assertFalse(bot.macros.active)
        self.assertEqual(client.events, [("sit",)])

    def test_yaml_parses_simple_commands_and_rejects_nested_macros(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "bot.yaml"
            path.write_text("party:\n  macros:\n    сбор: [баф, сядь, встань, за мной]\n", encoding="utf-8")
            config = load_config(path)
            self.assertEqual([step.value for step in config.party.macros["сбор"]], ["buff", "rest", "stand", "follow"])
            path.write_text("party:\n  macros:\n    сбор: [макрос сбор]\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "party.macros.сбор"):
                load_config(path)
