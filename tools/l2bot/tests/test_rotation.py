from __future__ import annotations

import unittest
from dataclasses import replace

from l2bot.ai.combat import Combat
from l2bot.ai.rotation import attack_choices
from l2bot.config.loader import SkillSpec
from sim.q409 import WIND_STRIKE, combat_client


class RotationTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.client = combat_client(mp=70)
        self.world = self.client.world
        self.target = self.client.spawn(10, 20545, 200)  # Young Keltir, data/xml/npcs/20000-20999.xml
        self.target.hp, self.target.max_hp = 60, 100
        self.other = self.client.spawn(11, 20120, 210)  # Wolf, same XML
        self.combat = Combat(self.client, clock=self.client.clock, sleep=self.client.sleep)

    def choices(self, *specs, threats=(), reuse=None, now=1):
        return attack_choices(self.world, self.target, specs, threats, reuse or {}, now)

    def test_rule_conditions_and_reuse(self):
        spec = SkillSpec(WIND_STRIKE, conditions={
            "target_hp_above": 50,
            "target_hp_below": 80,
            "self_mp_above": 50,
            "min_range": 150,
            "max_range": 300,
            "target_without_effect": WIND_STRIKE,
            "min_targets": 2,
        })
        self.assertTrue(self.choices(spec, threats=[self.other])[0].ready)
        self.assertFalse(self.choices(spec, threats=[self.other], reuse={WIND_STRIKE: 2})[0].ready)
        self.assertTrue(self.choices(spec, threats=[self.other], reuse={WIND_STRIKE: 2}, now=2)[0].ready)
        self.assertEqual(self.choices(spec, threats=[self.target]), [])
        for key, bound in [
            ("target_hp_above", 60), ("target_hp_below", 60), ("self_mp_above", 70),
            ("min_range", 201), ("max_range", 199),
        ]:
            with self.subTest(condition=key):
                changed = replace(spec, conditions={**spec.conditions, key: bound})
                self.assertEqual(self.choices(changed, threats=[self.other]), [])
        self.world.mark_buff(self.target.object_id, WIND_STRIKE, 2000, now=0)
        self.assertEqual(self.choices(spec, threats=[self.other]), [])
        self.assertTrue(self.choices(spec, threats=[self.other], now=2))
        self.assertEqual(self.choices(replace(spec, auto=False), threats=[self.other]), [])
        self.assertEqual(self.choices(replace(spec, min_char_level=self.world.me.level + 1), threats=[self.other]), [])

    async def test_engage_uses_priority_and_rechecks_mp_after_selecting_target(self):
        ice_bolt = 1184  # data/xml/skills/1100-1199.xml
        self.client.learn(ice_bolt)
        skills = [SkillSpec(WIND_STRIKE, priority=10), SkillSpec(ice_bolt, priority=100)]
        await self.combat.engage(self.target, skills)
        self.assertIn(("skill", ice_bolt, self.target.object_id), self.client.events)

        self.client.events.clear()
        self.world.target_id = 0
        await self.client.sleep(10)
        self.client.on_action = lambda oid: setattr(self.world.me, "mp", 0)
        await self.combat.engage(self.target, skills)
        self.assertEqual(self.client.events, [("action", self.target.object_id)])
