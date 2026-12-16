import unittest

from l2bot.ai.combat import Combat
from l2bot.ai.companion import Companion
from l2bot.ai.rotation import attack_choices
from l2bot.config.loader import HuntConfig, PartyConfig
from l2bot.data.combat_stats import skill_combat_stats
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor, PartyMember
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class PlayerSafetyTests(unittest.IsolatedAsyncioTestCase):
    async def test_companion_waits_while_leader_fights_another_player(self):
        world = make_world()
        client = FakeClient(world)
        bot = Companion(client, PartyConfig())
        world.upsert_party_member(PartyMember(44, "Leader", x=400))
        world.party_leader_id = 44
        world.players[45] = Actor(45, x=600)
        world.set_leader_target(45)
        world.mark_combat(44, stance=True)
        await bot._follow_leader_free()
        self.assertFalse(client.events)
        client.end_combat()
        await bot._follow_leader_free()
        self.assertTrue(any(event[0] == "move" for event in client.events))

    async def test_follow_does_not_pull_fighter_off_mob_live_dwarf(self):
        # Живой прогон гнома: follow каждую секунду уводил от моба, оглушения прерывались, гном погиб.
        world = make_world()
        client = FakeClient(world)
        bot = Companion(client, PartyConfig())
        world.upsert_party_member(PartyMember(44, "Leader", x=400))
        world.party_leader_id = 44
        world.mark_combat(world.me.object_id, stance=True)
        await bot._follow_leader_free()
        self.assertFalse([e for e in client.events if e[0] == "move"])
        world.players[44].x = 5000
        await bot._follow_leader_free()
        self.assertTrue(any(event[0] == "move" for event in client.events))

    def test_reads_flags_without_discarding_short_userinfo_and_updates_relations(self):
        game = GameClient(None)
        user = (PacketWriter().c(0x04).d(10).d(20).d(30).d(0).d(1).s("Hero")
                .d(0).d(0).d(10).d(20).q(5000).b(bytes(24)).d(100).d(70).d(100).d(65)
                .d(200).d(50).d(1000).d(0).b(bytes(2 * 17 * 4 + 68 + 40)).d(1).d(900))
        game._dispatch(0x04, user.to_bytes())
        self.assertEqual((game.world.me.pvp_flag, game.world.me.karma), (1, 900))
        char = PacketWriter().c(0x03).d(30).d(20).d(30).d(0).d(80).s("Other").b(bytes(108)).d(2).d(100)
        game._dispatch(0x03, char.to_bytes())
        self.assertEqual((game.world.players[80].pvp_flag, game.world.players[80].karma), (2, 100))
        game._dispatch(0xCE, PacketWriter().c(0xCE).d(80).d(0).d(0).d(0).d(1).to_bytes())
        self.assertEqual((game.world.players[80].pvp_flag, game.world.players[80].karma), (1, 0))
        game._dispatch(0x05, PacketWriter().c(0x05).d(80).d(1).d(20).c(0).to_bytes())
        self.assertIn(80, game.world.player_hits)

    async def test_nearby_player_never_becomes_mob_and_retreat_increases_distance(self):
        world = make_world()
        client = FakeClient(world)
        foreign = Actor(80, x=60, pvp_flag=1)
        world.players[80] = foreign
        world.npcs[80] = Actor(80, x=60, npc_id=20545, is_attackable=True)
        mob = client.spawn(90, 20545, 80)
        config = HuntConfig(radius=250)
        combat = Combat(client, hunt=config, clock=client.clock, sleep=client.sleep)
        self.assertEqual(combat.find(config.radius), mob)
        self.assertFalse(await combat.avoid_players())
        self.assertEqual(client.events, [])
        config.pvp_policy = "retreat"
        before = world.me.distance_to(foreign)
        self.assertTrue(await combat.avoid_players())
        self.assertGreater(world.me.distance_to(foreign), before)
        self.assertTrue(all(event[0] == "move" for event in client.events))

    @requires_acis_datapack
    def test_area_damage_is_skipped_near_an_unrelated_player(self):
        world = make_world(level=40)
        client = FakeClient(world)
        mob = client.spawn(90, 20545, 60)
        skill_id = 7  # Sonic Storm, data/xml/skills/0000-0099.xml
        client.learn(skill_id)
        stats = skill_combat_stats(skill_id, 1)
        client.put_item(100, stats.item_id, stats.item_count)
        radius = stats.radius
        world.players[80] = Actor(80, x=mob.x + radius)
        self.assertEqual(attack_choices(world, mob, [skill_id], (), {}, 0), [])
        world.upsert_party_member(PartyMember(80, "Ally", x=mob.x + radius))
        self.assertEqual([choice.spec.id for choice in attack_choices(world, mob, [skill_id], (), {}, 0)], [skill_id])
