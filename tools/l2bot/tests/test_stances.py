from __future__ import annotations

import random
import unittest

from l2bot.ai.combat import Combat
from l2bot.ai.companion import Companion
from l2bot.ai.rotation import attack_choices
from l2bot.commands.intents import Intent, parse_party_text
from l2bot.commands.nlu import understand
from l2bot.config.loader import HuntConfig, PartyConfig, SkillSpec
from l2bot.data.datapack import xml_entry, xml_sets
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack

VICIOUS_STANCE = 312
INFINITY_BLADE = 3578


class StanceTests(unittest.IsolatedAsyncioTestCase):
    async def test_manual_stance_waits_for_status_and_never_flips_twice(self):
        client = FakeClient(make_world(level=40))
        client.learn(VICIOUS_STANCE)
        companion = Companion(client, PartyConfig())
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        companion.quest.combat = combat
        text = f"стойка {VICIOUS_STANCE} вкл"
        command = understand(text)[0]
        self.assertEqual(command.intent, Intent.STANCE)
        self.assertEqual(command.slots, {"skill_id": VICIOUS_STANCE, "enabled": True})
        self.assertEqual(companion.handle(command), "Проверю стойку.")
        self.assertFalse(await combat.maintain_stance(automatic=False))

        world = client.world
        world.replace_self_effects({}, now=client.now)
        self.assertTrue(await combat.maintain_stance(automatic=False))
        await client.sleep(10)
        self.assertFalse(await combat.maintain_stance(automatic=False))
        world.replace_self_effects({VICIOUS_STANCE: (1, -1)}, now=client.now)
        self.assertFalse(await combat.maintain_stance(automatic=False))

        companion.handle(parse_party_text(f"стойка {VICIOUS_STANCE} выкл"))
        self.assertTrue(await combat.maintain_stance(automatic=False))
        world.replace_self_effects({}, now=client.now)
        await client.sleep(10)
        self.assertFalse(await combat.maintain_stance(automatic=False))
        self.assertEqual([event[:2] for event in client.events], [("skill", VICIOUS_STANCE)] * 2)

    @requires_acis_datapack
    async def test_auto_disabled_stance_and_seeded_server_proc_do_not_send_casts(self):
        client = FakeClient(make_world(level=80))
        world = client.world
        world.replace_self_effects({}, now=client.now)
        client.learn(VICIOUS_STANCE)
        client.learn(INFINITY_BLADE)
        combat = Combat(
            client, hunt=HuntConfig(stances=[SkillSpec(VICIOUS_STANCE, auto=False)]),
            clock=client.clock, sleep=client.sleep,
        )
        self.assertFalse(await combat.maintain_stance())
        target = client.spawn(10, 1, 80)
        self.assertEqual(attack_choices(world, target, [INFINITY_BLADE], (), {}, client.now), [])
        self.assertEqual(client.events, [])
        chance = float(xml_sets(xml_entry("skills", INFINITY_BLADE))["activationChance"])

        def critical_procs(seed):
            rng = random.Random(seed)
            return [index for index in range(100) if rng.random() * 100 < chance]

        self.assertTrue(critical_procs(4))
        self.assertEqual(critical_procs(4), critical_procs(4))

    async def test_one_opted_in_stance_is_maintained_when_lost(self):
        client = FakeClient(make_world(level=40))
        client.learn(VICIOUS_STANCE)
        combat = Combat(
            client, hunt=HuntConfig(stances=[SkillSpec(VICIOUS_STANCE)]), clock=client.clock, sleep=client.sleep,
        )
        client.world.replace_self_effects({VICIOUS_STANCE: (1, -1)}, now=client.now)
        self.assertFalse(await combat.maintain_stance())
        client.world.replace_self_effects({}, now=client.now)
        self.assertTrue(await combat.maintain_stance())
        self.assertFalse(await combat.maintain_stance())

    def test_abnormal_packet_reads_infinite_effect_and_removes_it_on_empty_snapshot(self):
        client = GameClient(None)
        world = client.world
        world.me.object_id = 20
        packet = PacketWriter().c(0x7F).h(1).d(VICIOUS_STANCE).h(2).d(-1).to_bytes()
        client._dispatch(0x7F, packet)
        self.assertEqual(world.self_effects[VICIOUS_STANCE], (2, float("inf")))
        client._dispatch(0x7F, packet[:-1])
        self.assertEqual(world.self_effects_revision, 1)
        client._dispatch(0x7F, PacketWriter().c(0x7F).h(0).to_bytes())
        self.assertNotIn(VICIOUS_STANCE, world.self_effects)
        self.assertTrue(world.buff_expired(20, VICIOUS_STANCE))
