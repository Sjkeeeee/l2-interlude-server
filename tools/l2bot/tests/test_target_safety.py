import tempfile
import unittest
from pathlib import Path

from l2bot.ai.combat import Combat
from l2bot.ai.rotation import attack_choices
from l2bot.config.loader import HuntConfig, load_config
from l2bot.data.combat_stats import npc_combat_info, skill_combat_stats
from l2bot.data.quests import scripted_quest_mob_ids
from sim.fake_client import FakeClient
from sim.q409 import STEP
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class TargetSafetyTests(unittest.IsolatedAsyncioTestCase):
    @requires_acis_datapack
    async def test_nearest_and_direct_engage_respect_raid_toggle_and_quest_scope(self):
        client = FakeClient(make_world())
        raid = client.spawn(20, 25001, 60)  # data/xml/npcs/25000-25999.xml, Greyclaw Kutus
        guard = client.spawn(21, 25002, 70)
        quest = client.spawn(22, STEP.mob_ids[0], 50)
        regular = client.spawn(23, 20545, 100)  # data/xml/npcs/20000-20999.xml, Young Keltir
        without_title = min(i for i in scripted_quest_mob_ids() if not npc_combat_info(i).quest_only)
        unlabelled = client.spawn(24, without_title, 40)
        combat = Combat(client, hunt=HuntConfig(), clock=client.clock, sleep=client.sleep)

        self.assertIs(client.world.nearest_mob(150), regular)
        self.assertIsNone(combat.live(guard.object_id))
        self.assertIsNone(combat.live(unlabelled.object_id))
        await combat.engage(quest, ())
        await combat.engage(raid, ())
        self.assertEqual(client.events, [])

        combat.hunt.allow_raid_bosses = True
        self.assertIs(combat.find(150), raid)
        self.assertIsNone(combat.live(quest.object_id))
        with combat.assist_quest_target(quest.object_id):
            self.assertIs(combat.live(quest.object_id), quest)
            self.assertIsNone(combat.live(unlabelled.object_id))
        self.assertIsNone(combat.live(quest.object_id))

    @requires_acis_datapack
    def test_area_skill_respects_raid_and_scripted_bystanders(self):
        client = FakeClient(make_world(level=40))
        target = client.spawn(20, 20545, 60)
        skill = 7  # data/xml/skills/0000-0099.xml, Sonic Storm
        client.learn(skill)
        stats = skill_combat_stats(skill, 1)
        client.put_item(25, stats.item_id, stats.item_count)
        raid = client.spawn(21, 25001, target.x + stats.radius)
        self.assertEqual(attack_choices(client.world, target, [skill], (), {}, 0), [])
        self.assertTrue(attack_choices(client.world, target, [skill], (), {}, 0, allow_raids=True))
        client.die(raid.object_id)
        quest = client.spawn(22, STEP.mob_ids[0], target.x + stats.radius)
        self.assertEqual(attack_choices(client.world, target, [skill], (), {}, 0, allow_raids=True), [])
        quest.x += 1
        self.assertTrue(attack_choices(client.world, target, [skill], (), {}, 0))

    def test_raid_opt_in_requires_a_yaml_boolean(self):
        with tempfile.TemporaryDirectory() as folder:
            config = Path(folder) / "hunt.yaml"
            config.write_text("{}\n", encoding="utf-8")
            self.assertIs(load_config(config).hunt.allow_raid_bosses, False)
            config.write_text("hunt: {allow_raid_bosses: true}\n", encoding="utf-8")
            self.assertIs(load_config(config).hunt.allow_raid_bosses, True)
            config.write_text("hunt: {allow_raid_bosses: 'false'}\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "hunt.allow_raid_bosses"):
                load_config(config)
