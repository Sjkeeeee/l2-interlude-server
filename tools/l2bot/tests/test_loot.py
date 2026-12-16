from __future__ import annotations

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from l2bot.ai.companion import Companion
from l2bot.ai.coordinator import Coordinator
from l2bot.config.loader import HuntConfig, PanelConfig, PartyConfig, load_config
from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig
from l2bot.data.loot import loot_rank
from l2bot.data.shops import HP_LESSER
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import GroundItem, InventoryItem, PartyLootRule
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class PartyLootTests(unittest.IsolatedAsyncioTestCase):
    @requires_acis_datapack
    async def test_full_inventory_still_accepts_existing_stack(self):
        bot = self.make_bot("Picker", party_pickup=False)
        world = bot.client.world
        world.in_party = False
        world.inventory[60] = InventoryItem(60, 57, 1)
        world.inventory_slot_limit = 1
        world.upsert_item(GroundItem(42, 1835, x=5))
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [("action", 41)])

    @requires_acis_datapack
    async def test_potion_first_then_pickup_with_restored_hp(self):
        bot = self.make_bot("Picker", party_pickup=False)
        world = bot.client.world
        world.in_party = False
        world.me.hp = 1
        world.inventory[60] = InventoryItem(60, HP_LESSER, 1)
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [("item", 60)])
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        world.me.hp = world.me.max_hp
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events[-1], ("action", 41))

    async def test_unconfirmed_pickup_does_not_repeat_and_can_move_on(self):
        bot = self.make_bot("Picker", party_pickup=False)
        world = bot.client.world
        world.in_party = False
        bot.quest.combat.clock = bot.client.clock
        world.upsert_item(GroundItem(42, 57, x=20))
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        await bot.client.sleep(1)
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [("action", 41)])
        await bot.client.sleep(5)
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        await bot.client.sleep(10)
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        self.assertIn(41, world.items)
        self.assertEqual(bot.client.events, [("action", 41), ("action", 42)])

    @requires_acis_datapack
    async def test_filter_honors_ignore_then_allows_quest_item_in_any_filter(self):
        bot = self.make_bot("Picker", party_pickup=False)
        world = bot.client.world
        world.in_party = False
        world.upsert_item(GroundItem(42, 1835, x=20))
        bot.hunt.loot_allow = ["type:soulshot"]
        bot.hunt.loot_ignore = ["Soulshot: No Grade", 1234, "adena"]
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        world.upsert_item(GroundItem(43, 1234, x=30))
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [("action", 43)])

    @requires_acis_datapack
    def test_loads_loot_selectors_and_prioritizes_required(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "bot.yaml"
            path.write_text('hunt:\n  loot_allow: ["Adena"]\n  loot_ignore: [57]\n  loot_required: ["type:adena"]\n', encoding="utf-8")
            config = load_config(path).hunt
        self.assertEqual(config.loot_allow, ["Adena"])
        self.assertEqual(loot_rank(57, config.loot_allow, config.loot_ignore, config.loot_required), 0)
        self.assertEqual(loot_rank(1835, ["type:soulshot"], [], []), 1)
        self.assertIsNone(loot_rank(57, [], ["type:adena"], []))

    def make_bot(self, name, *, party_pickup):
        client = FakeClient(make_world(name=name))
        client.world.in_party = True
        client.world.upsert_item(GroundItem(41, 57, x=10))
        return Companion(client, PartyConfig(), hunt=HuntConfig(party_pickup=party_pickup))

    @requires_acis_datapack
    async def test_party_pickup_right_after_kill_herbs_first_then_adena(self):
        # Раунд 3: лут ждал конца боевой стойки (~15 с), травы успевали исчезнуть; адена не бралась при loot_allow.
        import time as _t
        bot = self.make_bot("Picker", party_pickup=True)
        world = bot.client.world
        world.party_loot = PartyLootRule.RANDOM
        bot.hunt.loot_allow = ("type:potion",)
        world.upsert_item(GroundItem(43, 8600, x=40))  # Herb of Life — дальше адены
        dead = bot.client.spawn(70, 20004, 20)
        world.last_aggressors[dead.object_id] = _t.time()
        world.mark_dead(dead.object_id)  # моб убит, стойка ещё держится
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [("action", 43)])
        world.items.pop(43)
        bot.loot._next_pickup = 0.0
        self.assertTrue(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events[-1], ("action", 41))

    async def test_pickup_waits_while_live_mob_attacks(self):
        import time as _t
        bot = self.make_bot("Picker", party_pickup=True)
        world = bot.client.world
        world.party_loot = PartyLootRule.RANDOM
        mob = bot.client.spawn(70, 20004, 20)
        world.last_aggressors[mob.object_id] = _t.time()
        self.assertFalse(await bot.loot.tick(bot.quest.combat))

    @requires_acis_datapack
    def test_loot_rank_herb_first_adena_always(self):
        self.assertEqual(loot_rank(8600, (), (), ()), -1)
        self.assertEqual(loot_rank(57, ("type:potion",), (), ()), 1)
        self.assertIsNone(loot_rank(57, (), ("adena",), ()))

    async def test_pickup_disabled_in_party_and_unknown_rule_defers(self):
        bot = self.make_bot("Picker", party_pickup=False)
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        bot.hunt.party_pickup = True
        bot.hunt.pickup = False
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        bot.hunt.pickup = True
        bot.client.world.party_loot = 99
        self.assertFalse(await bot.loot.tick(bot.quest.combat))
        self.assertEqual(bot.client.events, [])

    async def test_two_bots_do_not_send_action_for_same_party_drop(self):
        first = self.make_bot("First", party_pickup=True)
        second = self.make_bot("Second", party_pickup=True)
        coordinator = Coordinator(PartySetup(".", "Lead", SpawnConfig(), FormationConfig(), PanelConfig()))
        for bot in (first, second):
            coordinator.register(bot)
            bot.client.world.party_loot = PartyLootRule.RANDOM_INCLUDING_SPOIL
        self.assertTrue(await first.loot.tick(first.quest.combat, lambda oid: coordinator.claim_loot(first, oid)))
        self.assertFalse(await second.loot.tick(second.quest.combat, lambda oid: coordinator.claim_loot(second, oid)))
        self.assertEqual(first.client.events, [("action", 41)])
        self.assertEqual(second.client.events, [])

    def test_party_packet_loot_rule(self):
        client = GameClient(None)
        client._dispatch(0x4E, PacketWriter().c(0x4E).d(50).d(4).d(0).to_bytes())
        self.assertEqual(client.world.party_loot_rule(), PartyLootRule.ROUND_ROBIN_INCLUDING_SPOIL)
