from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace
import time
import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat, HEAL, HP_POTIONS
from l2bot.ai.companion import Companion
from l2bot.ai.hunter import Hunter
from l2bot.ai.quester import QuestController, _do_kill, _fight_nearby
from l2bot.ai.zone_guide import ZoneGuide
from l2bot.config.loader import HuntConfig, PartyConfig, SkillSpec
from l2bot.data.combat_stats import item_reuse_seconds, npc_attack_reach, skill_combat_stats, weapon_attack_range
from l2bot.data.shops import MP_POTION
from l2bot.data.zones import load_zones
from sim.fake_client import FakeClient
from sim.q409 import QUEST, STEP, WIND_STRIKE, combat_client
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


# data/xml/npcs/20000-20999.xml
KELTIR = 20545
WOLF = 20120


class CombatTests(unittest.IsolatedAsyncioTestCase):
    def make_combat(self, **kwargs):
        client = combat_client(**kwargs)
        return client, Combat(client, clock=client.clock, sleep=client.sleep)

    @requires_acis_datapack
    async def test_kill_stays_on_one_lizard_kites_and_lands_first_hit(self):
        client, combat = self.make_combat()
        reach = int(npc_attack_reach(STEP.mob_ids[0]))
        mob = client.spawn(10, STEP.mob_ids[0], reach // 2)
        second = client.spawn(11, STEP.mob_ids[1], reach)
        client.spawn(12, STEP.mob_ids[2], reach, reach)
        client.spawn(13, next(iter(QUEST.npcs)), -1)
        stats = skill_combat_stats(WIND_STRIKE, 5)
        controller = QuestController(client, PartyConfig())
        controller.combat = combat
        distances = []

        def hit(oid):
            distances.append(client.world.me.distance_to(client.world.npcs[oid]))
            if len(distances) == 1:
                second.x = client.world.me.x
                second.y = client.world.me.y
            elif len(distances) == 2:
                mob.is_dead = True
                client.put_item(80, STEP.drop_items[0].id)

        client.on_hit = hit
        ok, note = await _do_kill(controller, QUEST, STEP, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(client.events[0][0], "move")
        self.assertEqual([e[2] for e in client.events if e[0] == "skill"], [mob.object_id] * 2)
        self.assertTrue(all(distance <= stats.cast_range for distance in distances))
        self.assertEqual(client.first_hit, {mob.object_id: client.world.me.object_id})

    @requires_acis_datapack
    async def test_quest_kiting_at_the_edge_cannot_pull_the_party_beyond_the_hunt_area(self):
        client = FakeClient(make_world(x=1000))
        combat = Combat(client, hunt=HuntConfig(radius=1000), clock=client.clock, sleep=client.sleep)
        mob = client.spawn(20, 20087, 965)
        with combat.limit_kiting((0, 0, 0)):
            await combat._kite(mob, (mob,))
            self.assertLessEqual(client.world.me.distance_to((0, 0, 0)), combat.hunt.radius)

        client.world.sync_actor_position(client.world.me.object_id, 1000, 0, 0)
        await client.sleep(5)
        self.assertTrue(await combat._kite(mob, (mob,)))
        self.assertGreater(client.world.me.x, 1000)

    async def test_engaging_after_rest_stands_before_the_first_combat_action(self):
        world = make_world()
        world.sitting = True
        client = FakeClient(world)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        mob = client.spawn(20, 20087, 35)
        await combat.engage(mob, ())
        self.assertFalse(world.sitting)
        self.assertEqual(client.events, [("stand",)])

    @requires_acis_datapack
    async def test_kite_yields_to_spell_when_retreat_step_is_blocked(self):
        client, combat = self.make_combat()
        client.world.me.class_id = 29
        mob = client.spawn(10, 27116, 30)  # Lava Salamander
        other = client.spawn(11, 27116, 60)
        client.move_to = AsyncMock()
        with combat.allow_quest_targets([mob.npc_id]):
            combat.pick([mob, other])
            await combat.engage(mob, [WIND_STRIKE], threats=[mob, other], single_target=True)
            await client.sleep(0.2)
            await combat.engage(mob, [WIND_STRIKE], threats=[mob, other], single_target=True)
            self.assertNotIn(("skill", WIND_STRIKE, mob.object_id), client.events)
            await client.sleep(0.6)
            await combat.engage(mob, [WIND_STRIKE], threats=[mob, other], single_target=True)

        client.move_to.assert_awaited_once()
        self.assertIn(("skill", WIND_STRIKE, mob.object_id), client.events)

    async def test_approaches_only_until_in_cast_range(self):
        client, combat = self.make_combat()
        stats = skill_combat_stats(WIND_STRIKE, 5)
        mob = client.spawn(10, KELTIR, 2 * stats.cast_range)
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertEqual([e[0] for e in client.events], ["move"])
        distance = client.world.me.distance_to(mob)
        self.assertLessEqual(distance, stats.cast_range)
        self.assertGreater(distance, npc_attack_reach(mob.npc_id))
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertIn(("skill", WIND_STRIKE, mob.object_id), client.events)

    async def test_heal_uses_confirmed_self_target_and_restores_living_enemy(self):
        client, combat = self.make_combat(hp=50)
        mob = client.spawn(10, KELTIR, 1)
        combat.pick([mob])
        client.world.target_id = mob.object_id
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertEqual(client.events, [("action", 1), ("skill", HEAL, 1), ("action", 10)])
        self.assertEqual(combat.target_id, mob.object_id)
        self.assertEqual(client.world.target_id, mob.object_id)

    async def test_self_heal_holds_target_until_server_cast_finishes_live_q226(self):
        client, combat = self.make_combat(hp=50)
        enemy = client.spawn(10, KELTIR, 1)
        world = client.world
        me = world.me.object_id
        world.target_id = enemy.object_id
        use_skill = client.use_skill
        selections = []
        client.on_action = lambda oid: selections.append((oid, client.now))

        async def cast(skill, **kwargs):
            await use_skill(skill, **kwargs)
            if skill == HEAL:
                world.record_cast(me, me, HEAL, hit_time_ms=7176, reuse_ms=12200)
                # Auto-spiritshot events can arrive before the combat loop reads the cast.
                world.record_cast(me, me, 2156)

        client.use_skill = cast
        with patch("l2bot.world.state.time.monotonic", side_effect=client.clock):
            await combat.engage(enemy, [WIND_STRIKE], threats=[enemy])
        self.assertEqual([oid for oid, _ in selections], [me, enemy.object_id])
        self.assertGreaterEqual(selections[-1][1], 7.176)
        self.assertAlmostEqual(combat._skill_ready[HEAL], 12.2)
        self.assertEqual(world.target_id, enemy.object_id)

    async def test_server_reuse_survives_target_death_before_cast_is_polled(self):
        client, combat = self.make_combat()
        first = client.spawn(10, KELTIR, 300)
        second = client.spawn(11, WOLF, 350)
        world = client.world
        me = world.me.object_id
        use_skill = client.use_skill

        async def cast(skill, **kwargs):
            await use_skill(skill, **kwargs)
            world.record_cast(me, world.target_id, skill, hit_time_ms=4018, reuse_ms=7320)

        client.use_skill = cast
        client.on_hit = lambda oid: client.die(oid) if oid == first.object_id else None
        with patch("l2bot.world.state.time.monotonic", side_effect=client.clock):
            await combat.engage(first, [WIND_STRIKE])
            self.assertFalse(combat.casting)
            await client.sleep(6.1)
            await combat.engage(second, [WIND_STRIKE])
            self.assertNotIn(("skill", WIND_STRIKE, second.object_id), client.events)
            await client.sleep(1.3)
            await combat.engage(second, [WIND_STRIKE])
        self.assertIn(("skill", WIND_STRIKE, second.object_id), client.events)

    async def test_low_hp_heal_has_priority_over_kite_live_q215(self):
        client, combat = self.make_combat(hp=45)
        client.world.me.class_id = 29
        mob = client.spawn(10, 27116, 30)  # Lava Salamander
        other = client.spawn(11, 27116, 60)
        with combat.allow_quest_targets([mob.npc_id]), patch.object(combat, "_kite", AsyncMock(return_value=True)) as kite:
            combat.pick([mob, other])
            client.world.target_id = mob.object_id
            await combat.engage(mob, [WIND_STRIKE], threats=[mob, other], single_target=True)

        kite.assert_not_awaited()
        self.assertIn(("skill", HEAL, client.world.me.object_id), client.events)
        self.assertEqual(client.world.target_id, mob.object_id)

    async def test_heal_never_casts_when_self_selection_is_rejected(self):
        client, combat = self.make_combat(hp=50)
        mob = client.spawn(10, KELTIR, 1)
        client.reject_targets.add(client.world.me.object_id)
        client.world.target_id = mob.object_id
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertNotIn(HEAL, [e[1] for e in client.events if e[0] == "skill"])
        self.assertEqual(client.world.target_id, mob.object_id)

    async def test_heal_never_reselects_a_dead_enemy(self):
        client, combat = self.make_combat(hp=50)
        mob = client.spawn(10, KELTIR, 1)
        combat.pick([mob])
        client.on_sleep = lambda: client.die(mob.object_id)
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertNotIn(("action", mob.object_id), client.events)
        self.assertEqual(client.world.target_id, 0)

    @requires_acis_datapack
    async def test_potion_threshold_stock_and_reuse(self):
        client, combat = self.make_combat(hp=70)
        combat.hunt.potion_hp_percent = 70
        potion = HP_POTIONS[0]
        client.put_item(80, potion, 2)
        self.assertFalse(await combat.sip_potion())
        client.world.me.hp -= 1
        self.assertTrue(await combat.sip_potion())
        self.assertFalse(await combat.sip_potion())
        await client.sleep(item_reuse_seconds(potion))
        self.assertTrue(await combat.sip_potion())
        client.world.remove_inventory(80)
        await client.sleep(item_reuse_seconds(potion))
        self.assertFalse(await combat.sip_potion())
        self.assertEqual(client.events, [("item", 80), ("item", 80)])

    async def test_potion_threshold_by_role(self):
        from l2bot.ai.combat import Combat as _Combat
        client = FakeClient(make_world(class_id=1))  # Warrior — боец ближнего боя
        self.assertEqual(_Combat(client).potion_threshold(), 65)
        client = FakeClient(make_world(class_id=29))  # Elven Oracle — лекарь
        self.assertEqual(_Combat(client, role="healer").potion_threshold(), 45)

    async def test_losing_fight_escapes_and_remembers_mob_live_oracle(self):
        # Живой баг: оракул 19 ур. долго «кайтил» моба, тратил MP на хил и погибал.
        client, combat = self.make_combat(hp=60)
        from l2bot.world.state import Actor
        mob = client.spawn(10, STEP.mob_ids[0], 60)
        mob.max_hp, mob.hp = 1000, 900
        combat._losing(mob)  # старт оценки
        await client.sleep(5)
        client.world.me.hp = client.world.me.max_hp * 30 // 100
        mob.hp = 850
        client.world.me.mp = 0  # Heal недоступен
        client.world.last_aggressors[mob.object_id] = time.time()
        self.assertTrue(await combat.maybe_escape(mob))
        self.assertIn(int(STEP.mob_ids[0]) % 1_000_000, combat.dangerous_templates())
        self.assertTrue(any(event[0] == "move" for event in client.events), client.events)

    async def test_solo_escape_keeps_damage_history_when_switching_group_targets(self):
        client = FakeClient(make_world(class_id=22))
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        warrior = client.spawn(10, 20580, 60)
        lord = client.spawn(11, 20763, 120)
        client.start_combat(warrior.object_id)
        client.start_combat(lord.object_id)
        self.assertFalse(await combat.maybe_escape(warrior))

        await client.sleep(2.0)
        client.world.me.hp = client.world.me.max_hp // 2
        self.assertFalse(await combat.maybe_escape(lord))

        await client.sleep(2.0)
        client.world.me.hp = client.world.me.max_hp // 4
        self.assertTrue(await combat.maybe_escape(warrior))
        self.assertTrue(any(event[0] == "move" for event in client.events), client.events)

    async def test_caster_assesses_escape_earlier_live_q409(self):
        # Живой прогон раунда 3: оракул с 50% HP погиб за 8 с, порог 40% не успел сработать.
        client, combat = self.make_combat(hp=90)
        self.assertGreaterEqual(combat.escape_threshold(), 55, combat.profile.role)
        mob = client.spawn(10, STEP.mob_ids[0], 60)
        mob.max_hp, mob.hp = 1000, 950
        combat._losing(mob)
        await client.sleep(10)
        client.world.me.hp = client.world.me.max_hp * 50 // 100
        mob.hp = 800
        client.world.me.mp = 0  # Heal недоступен
        client.world.last_aggressors[mob.object_id] = time.time()
        self.assertTrue(await combat.maybe_escape(mob))

    @requires_acis_datapack
    async def test_cannot_outrun_melee_mob_fights_on_live_q409(self):
        # Раунд 3: оракул бежал от Vuku Orc Fighter той же скорости и погиб в спину.
        client, combat = self.make_combat(hp=90)
        client.world.me.run_speed = 100
        mob = client.spawn(10, 20017, 60)  # Vuku Orc Fighter, runSpd 108.9
        mob.max_hp, mob.hp = 1000, 950
        combat._losing(mob)
        await client.sleep(10)
        client.world.me.hp = client.world.me.max_hp * 40 // 100
        mob.hp = 900
        client.world.me.mp = 0  # Heal недоступен
        client.world.last_aggressors[mob.object_id] = time.time()
        self.assertFalse(combat.can_outrun(mob))
        self.assertFalse(await combat.maybe_escape(mob))
        self.assertFalse(any(e[0] == "move" for e in client.events))
        client.put_item(500, 1538)  # Blessed SoE — мгновенный
        self.assertTrue(await combat.maybe_escape(mob))
        self.assertIn(("item", 500), client.events)

    async def test_losing_oracle_heals_itself_instead_of_running_live_round4(self):
        # Круг 4: оракул на 41% HP против Vuku (40%) побежал, 20 с без каста и погиб; Heal был доступен.
        client, combat = self.make_combat(hp=90)
        mob = client.spawn(10, STEP.mob_ids[0], 60)
        mob.max_hp, mob.hp = 1000, 950
        combat._losing(mob)
        await client.sleep(10)
        client.world.me.hp = client.world.me.max_hp * 40 // 100
        mob.hp = 800
        client.world.last_aggressors[mob.object_id] = time.time()
        self.assertTrue(combat._losing(mob))
        self.assertFalse(await combat.maybe_escape(mob))
        self.assertFalse(any(e[0] == "move" for e in client.events))

    @requires_acis_datapack
    def test_outrun_needs_clear_margin_live_round4(self):
        client, combat = self.make_combat()
        mob = client.spawn(10, 20017, 60)  # 108.9
        client.world.me.run_speed = 142  # Elven Mystic + Wind Walk
        self.assertFalse(combat.can_outrun(mob))
        client.world.me.run_speed = 160
        self.assertTrue(combat.can_outrun(mob))

    async def test_winning_fight_does_not_escape(self):
        client, combat = self.make_combat(hp=60)
        mob = client.spawn(10, STEP.mob_ids[0], 60)
        mob.max_hp, mob.hp = 1000, 900
        combat._losing(mob)
        await client.sleep(5)
        client.world.me.hp = client.world.me.max_hp * 35 // 100
        mob.hp = 100
        self.assertFalse(await combat.maybe_escape(mob))
        self.assertFalse(combat.dangerous_templates())

    async def test_no_cast_below_learned_skill_cost(self):
        cost = skill_combat_stats(WIND_STRIKE, 5).mp
        for mp in (0, cost - 1):
            with self.subTest(mp=mp):
                client, combat = self.make_combat(mp=mp)
                mob = client.spawn(10, KELTIR, 1)
                await combat.engage(mob, [WIND_STRIKE])
                self.assertEqual(client.events, [("action", 10), ("attack", 10)])

    async def test_mana_reserve_changes_attack_instead_of_spending_support_mp(self):
        stats = skill_combat_stats(WIND_STRIKE, 5)
        for policy, event in (("reserve", "attack"), ("nuke", "skill")):
            with self.subTest(policy=policy):
                client = combat_client(mp=stats.mp + 5)
                mob = client.spawn(10, KELTIR, stats.cast_range // 2)
                combat = Combat(
                    client, hunt=HuntConfig(mana_policy=policy, mana_reserve_percent=20),
                    clock=client.clock, sleep=client.sleep,
                )
                await combat.engage(mob, [WIND_STRIKE])
                self.assertEqual([row[0] for row in client.events], ["action", event])

    @requires_acis_datapack
    async def test_mana_potion_requires_inventory_and_uses_xml_reuse(self):
        client, combat = self.make_combat(mp=4)
        mob = client.spawn(10, KELTIR, 80)
        client.put_item(70, MP_POTION, 2)
        client.consume_items = True
        self.assertFalse(await combat.sip_mana_potion())
        client.start_combat(mob.object_id)
        await combat.engage(mob, [WIND_STRIKE])
        self.assertEqual(client.events, [("item", 70)])
        self.assertFalse(await combat.sip_mana_potion())
        reuse = item_reuse_seconds(MP_POTION)
        self.assertGreater(reuse, 0)
        await client.sleep(reuse)
        self.assertTrue(await combat.sip_mana_potion())
        await client.sleep(reuse)
        await combat.engage(mob, [WIND_STRIKE])
        self.assertEqual(client.events[-1], ("attack", mob.object_id))

    async def test_mana_rest_waits_when_party_member_is_in_combat(self):
        from l2bot.world.state import PartyMember

        client, combat = self.make_combat(mp=5)
        client.world.in_party = True
        client.world.party[5] = PartyMember(5, "Leader")
        client.world.mark_combat(5)
        self.assertFalse(await combat.regenerate(HuntConfig()))
        client.end_combat()
        self.assertTrue(await combat.regenerate(HuntConfig()))
        self.assertEqual(client.events, [("sit",)])

    async def test_rests_to_stand_threshold_before_travel_live_oracle_langk(self):
        # Живой баг: после воскрешения ~1/3 HP, поход в зону агро-мобов и смерть за секунды.
        client, combat = self.make_combat(hp=34)
        self.assertFalse(await combat.regenerate(HuntConfig()))
        self.assertTrue(await combat.regenerate(HuntConfig(), before_travel=True))
        self.assertEqual(client.events, [("sit",)])

    async def test_caster_rests_before_next_pull_live_round4_oracle(self):
        # Круг 3: оракул с порогом «сесть» 20% начинал следующего моба с ~25% HP и погибал.
        client, combat = self.make_combat(hp=45)
        self.assertFalse(await combat.regenerate(HuntConfig(sit_hp_percent=20, stand_hp_percent=50)))
        self.assertTrue(await combat.regenerate(HuntConfig(sit_hp_percent=20, stand_hp_percent=50), before_pull=True))
        self.assertEqual(client.events, [("sit",)])
        client.world.sitting = True
        client.world.me.hp = client.world.me.max_hp * 60 // 100
        self.assertTrue(await combat.regenerate(HuntConfig(sit_hp_percent=20, stand_hp_percent=50), before_pull=True))
        self.assertEqual(client.events, [("sit",)])  # 60% — ещё сидим до 85%
        client.world.me.hp = client.world.me.max_hp
        await combat.regenerate(HuntConfig(sit_hp_percent=20, stand_hp_percent=50), before_pull=True)
        self.assertEqual(client.events[-1], ("stand",))

    async def test_melee_keeps_configured_pull_threshold(self):
        client, combat = self.make_combat(hp=45)
        client.world.me.class_id = 1  # Warrior
        self.assertFalse(await combat.regenerate(HuntConfig(sit_hp_percent=20), before_pull=True))

    @requires_acis_datapack
    async def test_assist_uses_leader_target_but_skips_players_raid_and_servitors(self):
        from l2bot.world.state import Actor

        client = FakeClient(make_world(level=40))
        companion = Companion(client, PartyConfig())
        companion.quest.combat = Combat(client, clock=client.clock, sleep=client.sleep)
        raid = client.spawn(10, 25001, 40)
        guard = client.spawn(11, 25002, 40)
        pet = client.spawn(12, 12077, 40)
        summon = client.spawn(13, 14001, 40)
        friendly = client.spawn(14, 20004, 40, attackable=False)
        player = Actor(15, x=40)
        client.world.players[player.object_id] = player
        expected = client.spawn(16, 20004, 80)
        client.spawn(17, 20005, 40)

        for actor in (raid, guard, pet, summon, friendly, player):
            client.world.leader_target_id = actor.object_id
            await companion._assist()
        self.assertEqual(client.events, [])
        client.world.leader_target_id = expected.object_id
        await companion._assist()
        self.assertEqual(client.events, [("action", expected.object_id), ("attack", expected.object_id)])

    async def test_party_healer_does_not_nuke_leader_target_unless_configured(self):
        from l2bot.presets.loader import apply_preset

        for support_nuke, explicit, mana_policy, expect_events in (
            (False, False, "auto", False), (True, False, "auto", True),
            (False, True, "auto", True), (False, False, "nuke", True),
        ):
            with self.subTest(support_nuke=support_nuke, explicit=explicit, mana_policy=mana_policy):
                client = FakeClient(make_world(level=40, class_id=29))
                client.learn(1177)
                client.world.in_party = True
                party = PartyConfig(support_nuke=support_nuke)
                hunt = HuntConfig(mana_policy=mana_policy)
                self.assertIsNotNone(apply_preset(party, hunt, "elven_oracle", Path(__file__).resolve().parents[1]))
                self.assertIn(1177, {skill.id for skill in hunt.skills})
                if explicit:
                    hunt = HuntConfig(skills=list(hunt.skills))
                    apply_preset(party, hunt, "elven_oracle", Path(__file__).resolve().parents[1])
                companion = Companion(client, party, hunt=hunt)
                companion.quest.combat = Combat(client, role="healer", clock=client.clock, sleep=client.sleep)
                mob = client.spawn(16, 20004, 80)
                client.world.leader_target_id = mob.object_id
                await companion._assist()
                self.assertEqual(bool(client.events), expect_events, client.events)

    @requires_acis_datapack
    async def test_weak_priority_and_clan_pull_both_respect_candidate_range(self):
        client = FakeClient(make_world(level=40))
        combat = Combat(client, role="mage", clock=client.clock, sleep=client.sleep)
        near = client.spawn(10, 20004, 70)
        friend = client.spawn(11, 20005, 75)
        alone = client.spawn(12, 20002, 145)
        far = client.spawn(13, 20002, 500)
        near.hp, near.max_hp = 10, 100
        far.hp, far.max_hp = 1, 100
        self.assertEqual(combat.find(300), alone)
        combat.target_id = 0
        client.start_combat(friend.object_id)
        self.assertEqual(combat.find(300), near)

    @requires_acis_datapack
    async def test_ranged_role_backs_out_of_melee_before_casting(self):
        client, combat = self.make_combat()
        reach = npc_attack_reach(KELTIR)
        mob = client.spawn(10, KELTIR, round(reach / 2))
        await combat.engage(mob, [WIND_STRIKE], threats=[mob])
        self.assertEqual([row[0] for row in client.events], ["move"])
        self.assertGreater(client.world.me.distance_to(mob), reach)
        self.assertLessEqual(client.world.me.distance_to(mob), skill_combat_stats(WIND_STRIKE, 5).cast_range)

    @requires_acis_datapack
    async def test_ordinary_attack_uses_xml_bow_or_melee_range(self):
        for name, weapon_id in (("sword", 1), ("bow", 13)):
            with self.subTest(weapon=name):
                client = FakeClient(make_world(level=40))
                client.world.right_hand_item_id = weapon_id
                combat = Combat(client, clock=client.clock, sleep=client.sleep)
                attack_range = weapon_attack_range(weapon_id)
                mob = client.spawn(10, KELTIR, 2 * attack_range)
                await combat.engage(mob, [])
                self.assertEqual([event[0] for event in client.events], ["move"])
                self.assertLessEqual(client.world.me.distance_to(mob), attack_range)
                await combat.engage(mob, [])
                self.assertEqual(client.events[-1], ("attack", mob.object_id))

    async def test_plain_attack_counts_collision_radii_live_cruma(self):
        # Живой прогон TestDD у Крумы: моб в 53 при мече (attack_range 40), бот минуту «подходил» и не бил.
        from l2bot.data.combat_stats import PLAYER_COLLISION_RADIUS, npc_collision_radius
        client = FakeClient(make_world(level=40))
        client.world.right_hand_item_id = 1
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        slack = PLAYER_COLLISION_RADIUS + npc_collision_radius(KELTIR)
        mob = client.spawn(10, KELTIR, weapon_attack_range(1) + slack - 2)
        await combat.engage(mob, [])
        self.assertEqual(client.events[-1], ("attack", mob.object_id))
        self.assertNotIn("move", [e[0] for e in client.events])

    @requires_acis_datapack
    async def test_quest_fight_nearby_uses_fighter_skills_live_cruma(self):
        # Живой прогон TestDD: _fight_nearby передавал только магические HUNT_SKILLS — у бойца n=0 навыков.
        client = FakeClient(make_world(level=39, class_id=1))
        client.world.right_hand_item_id = 1
        client.learn(3, 9)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        mob = client.spawn(10, KELTIR, 30)
        seen = []

        async def fake_engage(target, skills=None, **kwargs):
            seen.append([s.id if hasattr(s, "id") else s for s in skills])
            target.is_dead = True

        combat.engage = fake_engage
        await _fight_nearby(combat, [KELTIR], timeout=1.0)
        self.assertTrue(seen)
        self.assertIn(3, seen[0])

    @requires_acis_datapack
    async def test_weapon_restricted_skills_skip_wrong_weapon_live_warrior(self):
        # Живой прогон: Warrior с мечом пытался кастовать Power Shot (только лук, castRange 700) и не бил.
        self.assertFalse(skill_combat_stats(56, 9).allows_weapon("SWORD"))
        self.assertTrue(skill_combat_stats(3, 9).allows_weapon("SWORD"))
        client = FakeClient(make_world(level=20))
        client.world.right_hand_item_id = 69  # Bastard Sword
        client.learn(56, 9)
        client.learn(3, 9)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        mob = client.spawn(10, KELTIR, 90)
        for _ in range(3):
            await combat.engage(mob, [SkillSpec(56), SkillSpec(3)])
        self.assertNotIn(56, [e[1] for e in client.events if e[0] == "skill"])
        self.assertTrue(any(e[0] in {"move", "attack", "skill"} for e in client.events))

    async def test_melee_skill_counts_collision_radii_live_warrior(self):
        # Живой прогон: боец стоял в 43–78 от медведя и не бил Power Strike (castRange 40).
        from l2bot.data.combat_stats import PLAYER_COLLISION_RADIUS, npc_collision_radius
        client = FakeClient(make_world(level=20))
        client.world.right_hand_item_id = 69
        client.learn(3, 9)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        dist = int(40 + PLAYER_COLLISION_RADIUS + npc_collision_radius(KELTIR)) - 1
        self.assertGreater(dist, 40)
        mob = client.spawn(10, KELTIR, dist)
        await combat.engage(mob, [SkillSpec(3)])
        self.assertIn(("skill", 3, mob.object_id), client.events)

    async def test_melee_fighter_does_not_kite_on_low_hp_live_warrior(self):
        client = FakeClient(make_world(level=20, class_id=1, hp=20))
        client.world.right_hand_item_id = 69
        client.learn(3, 9)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        self.assertEqual(combat.profile.distance, "melee")
        mob = client.spawn(10, KELTIR, 30)
        combat._kite = AsyncMock(return_value=True)
        combat.sip_potion = AsyncMock(return_value=False)
        combat._self_heal = AsyncMock(return_value=False)
        await combat.engage(mob, [SkillSpec(3)], threats=[mob])
        combat._kite.assert_not_awaited()
        self.assertTrue(any(e[0] in {"skill", "attack"} for e in client.events))

    async def test_action_fail_releases_cast_and_defers_failed_target(self):
        client, combat = self.make_combat()
        stats = skill_combat_stats(WIND_STRIKE, 5)
        failed = client.spawn(10, KELTIR, stats.cast_range // 2)
        next_mob = client.spawn(11, WOLF, stats.cast_range // 2 + 10)
        normal_skill = client.use_skill

        async def reject(*args, **kwargs):
            client.world.last_action_fail += 1

        client.use_skill = reject
        await combat.engage(failed, [WIND_STRIKE])
        self.assertFalse(combat.casting)
        self.assertEqual(combat.find(stats.cast_range), next_mob)
        await client.sleep(0.4)
        client.use_skill = normal_skill
        await combat.engage(next_mob, [WIND_STRIKE])
        self.assertEqual(client.events[-1], ("skill", WIND_STRIKE, next_mob.object_id))

    async def test_dead_target_releases_confirmed_cast_but_keeps_its_reuse(self):
        client, combat = self.make_combat()
        stats = skill_combat_stats(WIND_STRIKE, 5)
        first = client.spawn(10, KELTIR, stats.cast_range // 2)
        second = client.spawn(11, WOLF, stats.cast_range // 2 + 10)
        await combat.engage(first, [WIND_STRIKE])
        self.assertTrue(combat.casting)
        client.die(first.object_id)
        self.assertEqual(combat.find(stats.cast_range), second)
        self.assertFalse(combat.casting)
        self.assertGreater(combat._skill_ready[WIND_STRIKE], client.now)

    async def test_unacknowledged_cast_times_out_and_switches_target(self):
        client, combat = self.make_combat()
        stats = skill_combat_stats(WIND_STRIKE, 5)
        first = client.spawn(10, KELTIR, stats.cast_range // 2)
        second = client.spawn(11, WOLF, stats.cast_range // 2 + 10)
        client.use_skill = AsyncMock()
        await combat.engage(first, [WIND_STRIKE])
        self.assertTrue(combat.casting)
        await client.sleep(1.6)
        self.assertEqual(combat.pick([first, second]), second)
        self.assertFalse(combat.casting)

    async def test_quest_weapon_step_still_uses_skills_live_q401(self):
        # Живой Q401 cond 5: с мечом 1142 бот бил без навыков (n=0) и 7 раз погиб от пауков.
        import dataclasses
        client, combat = self.make_combat()
        client.world.right_hand_item_id = 1142
        client.world.inventory.clear()
        client.put_item(900, 1142)
        client.world.equipped_oids = {900}
        step = dataclasses.replace(STEP, prerequisites={"equipped_item_id": 1142})
        client.spawn(10, STEP.mob_ids[0], 60)
        seen = []

        async def fake_engage(target, skills=None, **kwargs):
            seen.append(tuple(skills))
            client.die(target.object_id)
            client.die(client.world.me.object_id)

        combat.engage = fake_engage
        controller = QuestController(client, PartyConfig())
        controller.combat = combat
        await _do_kill(controller, QUEST, step, lambda: False)
        self.assertTrue(seen)
        self.assertTrue(seen[0])

    async def test_pick_switches_from_far_locked_target_to_attacker_live_q401(self):
        # Живой Q401: бот 30 с шёл к пауку в 3000, пока другой паук убивал его.
        client, combat = self.make_combat()
        far = client.spawn(10, KELTIR, 3000)
        near = client.spawn(11, KELTIR, 60)
        combat.target_id = far.object_id
        self.assertEqual(combat.pick([far, near]), far)
        client.start_combat(near.object_id)
        self.assertEqual(combat.pick([far, near]), near)

    async def test_solo_companion_defends_while_quest_waits_live_q401(self):
        client, combat = self.make_combat()
        bot = Companion(client, PartyConfig())
        bot.quest.combat = combat
        mob = client.spawn(11, KELTIR, 60)
        client.start_combat(mob.object_id)
        seen = []

        async def fake_engage(target, skills=None, **kwargs):
            seen.append(target.object_id)

        combat.engage = fake_engage
        self.assertTrue(await bot._defend_self())
        self.assertEqual(seen, [mob.object_id])

    async def test_auto_quest_wait_defends_against_attacker_live_q215(self):
        for in_party in (False, True):
            with self.subTest(in_party=in_party):
                client, combat = self.make_combat()
                client.world.me.class_id = 29
                client.world.me.level = 40
                client.world.in_party = in_party
                if in_party:
                    client.world.party_leader_id = client.world.me.object_id
                    client.world.me.hp = client.world.me.max_hp // 3
                client.set_cond(215, 2)
                bot = Companion(client, PartyConfig(
                    quest_mode="auto", quest_prefer="elven_elder", learn_skills="off", shop_mode="off",
                ))
                bot.quest.combat = combat
                bot.quest._run_mission = AsyncMock()
                bot.learn.tick = AsyncMock()
                combat.engage = AsyncMock()
                attacker = client.spawn(11, 20542, 1320)  # Longbowman seen from a drifted position.
                client.spawn(12, 20542, 100)
                client.world.sitting = True

                with patch("time.time", return_value=time.time()):
                    client.start_combat(attacker.object_id)
                    self.assertTrue(bot.quest.wants_go())
                    await bot._tick()

                self.assertIn(("stand",), client.events)
                combat.engage.assert_awaited_once()
                self.assertEqual(combat.engage.await_args.args[0], attacker)
                self.assertEqual(combat.engage.await_args.kwargs["threats"], [attacker])
                bot.quest._run_mission.assert_not_awaited()
                bot.learn.tick.assert_not_awaited()

    async def test_sitting_solo_stands_and_fights_attacker_live_q401(self):
        # Живой Q401: сидя на отдыхе (мало MP) воин минуту получал удары паука и погиб.
        client, combat = self.make_combat()
        bot = Companion(client, PartyConfig())
        bot.quest.combat = combat
        client.world.sitting = True
        mob = client.spawn(11, KELTIR, 60)
        seen = []

        async def fake_engage(target, skills=None, **kwargs):
            seen.append(target.object_id)

        combat.engage = fake_engage
        with patch("time.time", return_value=time.time()):
            client.start_combat(mob.object_id)
            await bot._tick()
        self.assertIn(("stand",), client.events)
        self.assertEqual(seen, [mob.object_id])

    async def test_death_exits_quest_step(self):
        client, combat = self.make_combat()
        client.spawn(10, STEP.mob_ids[0], 1)
        client.on_hit = lambda oid: client.die(client.world.me.object_id)
        controller = QuestController(client, PartyConfig())
        controller.combat = combat
        ok, note = await _do_kill(controller, QUEST, STEP, lambda: False)
        self.assertFalse(ok)
        self.assertIn("смерть", note)

    async def test_active_quest_fight_keeps_learning_and_shopping_paused(self):
        for mode in ("ask", "auto"):
            with self.subTest(mode=mode):
                client, _ = self.make_combat()
                config = PartyConfig(quest_mode=mode, learn_skills=mode, shop_mode=mode)
                companion = Companion(client, config)
                companion.quest.busy = True
                client.world.mark_combat(client.world.me.object_id, stance=True)
                companion.learn.tick = AsyncMock()
                companion.shop.tick = AsyncMock()
                await companion._tick()
                companion.learn.tick.assert_not_awaited()
                companion.shop.tick.assert_not_awaited()

    async def test_hunter_respects_configured_regen_thresholds(self):
        config = HuntConfig(
            pickup=False, sit_hp_percent=35, sit_mp_percent=25, stand_hp_percent=85, stand_mp_percent=65
        )
        client = FakeClient(make_world(hp=100, mp=config.sit_mp_percent))
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        hunter = Hunter(client, config, combat=combat)

        def recover():
            client.world.me.mp = config.stand_mp_percent
            client.world.me.hp = config.stand_hp_percent if client.now > 1 else config.stand_hp_percent - 1

        client.on_sleep = recover
        await hunter.run(max_seconds=2)
        self.assertEqual(client.events, [("sit",), ("stand",)])
        self.assertFalse(client.world.sitting)

    async def test_regeneration_stands_under_attack(self):
        client, combat = self.make_combat(hp=20)
        config = HuntConfig()
        self.assertTrue(await combat.regenerate(config))
        mob = client.spawn(10, KELTIR, 1)
        client.start_combat(mob.object_id)
        self.assertTrue(await combat.regenerate(config))
        self.assertFalse(await combat.regenerate(config))
        self.assertEqual(client.events, [("sit",), ("stand",)])

    async def test_hunter_ignores_unlearned_skill_and_targets_within_radius_only(self):
        client = FakeClient(make_world())
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        config = HuntConfig(radius=100, pickup=False, skills=[SkillSpec(WIND_STRIKE)])
        out_of_range = client.spawn(10, KELTIR, config.radius + 1)
        hunter = Hunter(client, config, combat=combat)
        await hunter.run(max_seconds=1)
        self.assertFalse(client.events)
        in_range = client.spawn(11, WOLF, config.radius)
        client.on_hit = client.die
        await hunter.run(max_seconds=1)
        self.assertEqual(client.events, [("action", in_range.object_id), ("attack", in_range.object_id)])
        self.assertFalse(out_of_range.is_dead)

    async def test_zone_only_attacks_allowed_targets_in_radius(self):
        zone = load_zones()["elven_village_outskirts"]
        point = zone.hunting_points[0]
        client = FakeClient(make_world(x=point.x, y=point.y, z=point.z, level=zone.level_min))
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        config = HuntConfig(radius=100)
        guide = ZoneGuide(client, PartyConfig(), hunt=config, combat=combat)
        guide.zone = zone
        allowed = min(zone.target_ids(max_level=zone.level_min + 2))
        client.spawn(10, min(zone.danger_ids), point.x + 1, point.y, point.z)
        client.spawn(11, allowed, point.x + config.radius + 1, point.y, point.z)
        live = client.spawn(12, allowed, point.x + config.radius, point.y, point.z)
        await guide.solo_tick()
        self.assertEqual(client.events, [("action", live.object_id), ("attack", live.object_id)])

class GhostTargetTests(unittest.IsolatedAsyncioTestCase):
    async def test_unselectable_ghost_mob_is_dropped_live_cruma(self):
        # Живой прогон раунда 3: TestDD у Cruma минуту слал атаку в моба, которого уже нет на сервере
        # (ActionFailed без MyTargetSelected), пока его бил другой моб.
        client = FakeClient(make_world(class_id=1, level=39))
        combat = Combat(client, hunt=HuntConfig(), clock=client.clock, sleep=client.sleep)
        ghost = client.spawn(901, 20545, 30)
        client.reject_targets.add(ghost.object_id)
        for _ in range(4):
            await combat.engage(ghost, ())
            await client.sleep(2.5)
        self.assertNotIn(ghost.object_id, client.world.npcs)
        self.assertNotIn(("attack", ghost.object_id), client.events)



class QuestTravelRestTests(unittest.IsolatedAsyncioTestCase):
    async def test_rests_to_80_before_long_quest_trip_live_round4_q211(self):
        from l2bot.ai import quester

        client = combat_client(hp=45)
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller = SimpleNamespace(combat=combat, client=client)
        me = client.world.me
        orig = client.sleep

        async def regen_sleep(seconds):
            me.hp = min(me.max_hp, me.hp + me.max_hp // 20)
            await orig(seconds)

        combat.sleep = regen_sleep
        await quester._rest_before_travel(controller, lambda: False)
        self.assertGreaterEqual(client.world.hp_percent(), 80)
        self.assertIn(("sit",), client.events)
        self.assertFalse(client.world.sitting)


class AutoShotTests(unittest.IsolatedAsyncioTestCase):
    async def test_enables_spiritshots_once_live_round5_oracle(self):
        client = combat_client()
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        sent = []

        async def auto_shot(item_id, on=True):
            sent.append((item_id, on))

        client.auto_shot = auto_shot
        client.world.item_count = lambda item_id: 400 if item_id == 2509 else 0
        await combat.ensure_shots()
        await combat.ensure_shots()
        self.assertEqual(sent, [(2509, True)])


class QuestTravelFightTests(unittest.IsolatedAsyncioTestCase):
    async def test_fights_on_the_way_do_not_count_as_failed_tries_live_round5_q211(self):
        from unittest.mock import patch

        from l2bot.ai import quester

        client = combat_client()
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller = SimpleNamespace(combat=combat, client=client, protected_mob_ids={27113}, interrupted=False)
        calls = []

        async def travel(c, x, y, z, abort, **kw):
            calls.append(kw["avoid_aggro"])
            if len(calls) <= 5:  # 5 раз по дороге напали; on_attacked ставит interrupted (= внешний aborting)
                controller.interrupted = True
                abort()
                return False, "Нет подходящего доступного телепорта."
            return True, ""

        rest = AsyncMock()

        with patch("l2bot.ai.quester.travel_to_point", travel), \
                patch("l2bot.ai.quester._fight_nearby", AsyncMock(return_value=True)), \
                patch("l2bot.ai.quester._rest_before_travel", rest):
            ok, note = await quester._travel_for_quest(controller, 21000, 184700, -3290,
                                                       lambda: controller.interrupted, stop_at=400)
        self.assertTrue(ok, note)
        self.assertEqual(calls, [True] * 6)


    async def test_route_waits_for_combat_window_before_attempting_gatekeeper(self):
        from l2bot.ai import quester

        client = combat_client()
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller = SimpleNamespace(combat=combat, client=client, interrupted=False)
        last_hit = client.clock()
        client.world.in_combat = lambda oid, window: client.clock() - last_hit < window

        async def travel(client, x, y, z, abort, **kwargs):
            self.assertFalse(abort())
            return True, ""

        with patch.object(quester, "travel_to_point", AsyncMock(side_effect=travel)) as go:
            ok, note = await quester._travel_for_quest(controller, 1000, 0, 0, lambda: False, stop_at=400)

        self.assertTrue(ok, note)
        go.assert_awaited_once()


    async def test_quest_travel_stops_the_previous_route_after_server_arrival(self):
        from l2bot.ai import quester

        client = combat_client()
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        controller = SimpleNamespace(combat=combat, client=client, interrupted=False)
        destination = (1000, 0, 0)

        async def travel(client, x, y, z, abort, **kwargs):
            self.assertFalse(abort())
            client.world.sync_actor_position(client.world.me.object_id, *destination)
            self.assertTrue(abort())
            return False, "Переход отложен."

        with patch.object(quester, "travel_to_point", AsyncMock(side_effect=travel)) as go:
            result = await quester._travel_for_quest(controller, *destination, lambda: False, stop_at=220)
        self.assertEqual(result, (True, ""))
        go.assert_awaited_once()


class GeoChaseTests(unittest.IsolatedAsyncioTestCase):
    async def test_far_target_uses_geo_walk_and_defers_unreachable_live_round5_q211(self):
        from unittest.mock import patch

        client = combat_client()
        client._send = AsyncMock()
        combat = Combat(client, clock=client.clock, sleep=client.sleep)
        mob = client.spawn(50, STEP.mob_ids[0], 2700)
        walk = AsyncMock(return_value=False)
        with patch("l2bot.geo.conv.configured_geomap", return_value=object()), \
                patch("l2bot.ai.learner._walk_to", walk):
            for _ in range(3):
                await combat._close_to_range(mob, client.world.me.distance_to(mob), 40)
        self.assertEqual(walk.await_count, 3)
        self.assertIn(50, combat._blocked_targets())
