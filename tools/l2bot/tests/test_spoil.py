import unittest

from l2bot.ai.combat import Combat
from l2bot.ai.hunter import Hunter
from l2bot.config.loader import HuntConfig
from l2bot.data.combat_stats import SPOIL_SKILL_ID, SWEEP_SKILL_ID
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import Actor
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class SpoilTests(unittest.IsolatedAsyncioTestCase):
    async def test_hunt_finishes_spoil_then_kill_then_sweep_on_last_target(self):
        world = make_world(class_id=55, level=40)
        client = FakeClient(world)
        mob = client.spawn(20, 20545, 10)
        client.learn(SPOIL_SKILL_ID)
        client.learn(SWEEP_SKILL_ID)

        def hit(oid):
            event = client.events[-1]
            if event == ("skill", SPOIL_SKILL_ID, oid):
                world.confirmed_spoil.add(oid)
            elif event == ("attack", oid):
                world.mark_dead(oid, sweepable=True)

        client.on_hit = hit
        config = HuntConfig(pickup=False)
        combat = Combat(client, hunt=config, clock=client.clock, sleep=client.sleep)
        await Hunter(client, config, combat=combat).run(max_kills=1, max_seconds=10)
        actions = [event for event in client.events if event[0] in {"attack", "skill"}]
        self.assertEqual(actions, [("skill", SPOIL_SKILL_ID, 20), ("attack", 20), ("skill", SWEEP_SKILL_ID, 20)])
        self.assertTrue(mob.is_dead)

    @requires_acis_datapack
    async def test_spoil_comes_before_stun_at_melee_reach_live_dwarf(self):
        # Живой прогон раунда 2: Scavenger в пати сначала бил Stun Attack, потом Spoil:
        # Stun проверял 40+радиусы столкновения, Spoil — «голые» 40.
        from l2bot.config.loader import SkillSpec
        world = make_world(class_id=54, level=25, mp=300, max_mp=300)
        world.right_hand_item_id = 5  # Mace
        client = FakeClient(world)
        client.learn(SPOIL_SKILL_ID)
        client.learn(SWEEP_SKILL_ID)
        client.learn(100)
        mob = client.spawn(20, 20545, 55)  # дальше 40, но в пределах 40+9+13
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        await combat.engage(mob, (SkillSpec(id=100, reuse_ms=13000),), spoil=True)
        casts = [e for e in client.events if e[0] == "skill"]
        self.assertEqual(casts[0][1], SPOIL_SKILL_ID, client.events)

    async def test_spoil_approaches_instead_of_stunning_from_afar(self):
        from l2bot.config.loader import SkillSpec
        world = make_world(class_id=54, level=25, mp=300, max_mp=300)
        world.right_hand_item_id = 5
        client = FakeClient(world)
        client.learn(SPOIL_SKILL_ID)
        client.learn(SWEEP_SKILL_ID)
        client.learn(100)
        mob = client.spawn(20, 20545, 200)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        await combat.engage(mob, (SkillSpec(id=100, reuse_ms=13000),), spoil=True)
        self.assertFalse([e for e in client.events if e[0] == "skill"])
        self.assertTrue([e for e in client.events if e[0] == "move"])

    async def test_missing_spoil_uses_normal_attack_and_skips_foreign_corpse(self):
        world = make_world(class_id=55, level=40)
        client = FakeClient(world)
        client.learn(SWEEP_SKILL_ID)
        mob = client.spawn(20, 20545, 10)
        client.spawn(21, 20545, 20)
        world.mark_dead(21, sweepable=True)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        self.assertFalse(await combat.sweep_corpse())
        await combat.engage(mob, (), spoil=True)
        self.assertEqual(client.events, [("action", 20), ("attack", 20)])

    def test_protocol_records_personal_spoil_and_sweepable_death(self):
        client = GameClient(None)
        world = client.world
        world.me = Actor(1)
        world.upsert_npc(Actor(20, npc_id=20545, is_attackable=True))
        world.record_cast(1, 20, SPOIL_SKILL_ID)
        client._dispatch(0x64, PacketWriter().c(0x64).d(612).d(0).to_bytes())
        client._dispatch(0x06, PacketWriter().c(0x06).d(20).d(1).d(0).d(0).d(0).d(1).d(0).to_bytes())
        self.assertEqual(world.confirmed_spoil & world.sweepable_corpses, {20})
        client._dispatch(0x12, PacketWriter().c(0x12).d(20).to_bytes())
        self.assertFalse(world.confirmed_spoil or world.sweepable_corpses)
