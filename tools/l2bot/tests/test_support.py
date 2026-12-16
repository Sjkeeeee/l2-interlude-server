from __future__ import annotations

import unittest
import time
from unittest.mock import AsyncMock, patch

from l2bot.ai.companion import Companion
from l2bot.ai.support import healing_queue
from l2bot.config.loader import BuffSpec, HealSpec, PartyConfig
from l2bot.data.combat_stats import skill_combat_stats
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import PartyMember
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack

HEAL = 1011
GROUP_HEAL = 1219
SHIELD = 1040
CHANT_OF_SHIELDING = 1009
RESURRECTION = 1016
PURIFY = 1018
POISON = 1168


class SupportTests(unittest.IsolatedAsyncioTestCase):
    def make_companion(self, *, leader_hp=100, other_hp=100):
        client = FakeClient(make_world(level=40, mp=1000, max_mp=1000))
        client.learn(HEAL)
        client.learn(GROUP_HEAL)
        client.learn(SHIELD)
        world = client.world
        world.in_party = True
        world.party_leader_id = 5
        world.upsert_party_member(PartyMember(5, "Leader", hp=leader_hp, max_hp=100, x=100))
        world.upsert_party_member(PartyMember(6, "Member", hp=other_hp, max_hp=100, x=110))
        return Companion(client, PartyConfig(
            heals=[HealSpec(HEAL, priority=90), HealSpec(GROUP_HEAL, kind="party", priority=80)],
            buffs=[BuffSpec(SHIELD)],
        ))


    async def test_healer_uses_party_route_for_distant_wounded_leader(self):
        bot = self.make_companion(leader_hp=20)
        world = bot.client.world
        bot.client.terrain = object()
        bot.client.wait_skill_landed = AsyncMock(return_value=(HEAL, 5, 1))
        goal = (4000, 0, 0)
        world.upsert_party_member(PartyMember(5, "Leader", hp=20, max_hp=100, x=goal[0]))

        async def arrive(client, x, y, z, aborting, *, stop_at):
            self.assertFalse(aborting())
            client.world.sync_actor_position(client.world.me.object_id, x - stop_at, y, z)
            return True, ""

        with patch("l2bot.ai.companion.travel_to_point", AsyncMock(side_effect=arrive)) as travel:
            self.assertTrue(await bot._maybe_heal())
            self.assertTrue(bot._returning_to_party)
            self.assertFalse(any(event[0] in {"move", "skill"} for event in bot.client.events))
            self.assertTrue(await bot._regroup())
            self.assertTrue(await bot._maybe_heal())

        travel.assert_awaited_once()
        self.assertEqual(travel.await_args.args[1:4], goal)
        bot.client.wait_skill_landed.assert_awaited_once()
        self.assertEqual([event[1] for event in bot.client.events if event[0] == "skill"], [HEAL])

    async def test_blocked_party_approach_recovers_via_leader_route(self):
        for support_target in (None, 5, 6):
            with self.subTest(support_target=support_target):
                bot = self.make_companion(leader_hp=20)
                client = bot.client
                client.terrain = object()
                client.move_to = AsyncMock()  # A wall keeps the server position unchanged.
                goal = (1100, 0, 0)
                client.world.upsert_party_member(PartyMember(5, "Leader", hp=20, max_hp=100, x=goal[0]))
                client.world.upsert_party_member(PartyMember(6, "Member", x=goal[0] + 80))

                for second in range(100, 105):
                    with patch("l2bot.ai.companion.time.monotonic", return_value=second):
                        if support_target is None:
                            await bot._follow_leader_free()
                        else:
                            self.assertFalse(await bot._ensure_range(support_target, 400))

                self.assertEqual(client.move_to.await_count, 4)
                self.assertTrue(bot._returning_to_party)
                with patch("l2bot.ai.companion.travel_to_point", AsyncMock(return_value=(True, ""))) as travel:
                    self.assertTrue(await bot._regroup())
                travel.assert_awaited_once()
                self.assertEqual(travel.await_args.args[1:4], goal)
                self.assertFalse(travel.await_args.args[4]())

    async def test_regroup_follows_a_walking_leader_and_replans_after_teleport(self):
        bot = self.make_companion()
        world = bot.client.world
        world.upsert_party_member(PartyMember(5, "Leader", x=4000))
        bot._begin_regroup()

        async def travel(client, x, y, z, aborting, *, stop_at):
            self.assertEqual((x, y, z), (4000, 0, 0))
            self.assertFalse(aborting())
            world.upsert_party_member(PartyMember(5, "Leader", x=4800))
            self.assertFalse(aborting())
            world.upsert_party_member(PartyMember(5, "Leader", x=16000))
            self.assertTrue(aborting())
            world.upsert_party_member(PartyMember(5, "Leader", x=150))
            self.assertTrue(aborting())
            return False, ""

        with patch("l2bot.ai.companion.travel_to_point", AsyncMock(side_effect=travel)) as walk:
            self.assertTrue(await bot._regroup())
        walk.assert_awaited_once()

    def deliver_server_cast(self, world, caster, target, skill, hit_ms, reuse_ms):
        packet = (
            PacketWriter().c(0x48).d(caster).d(target).d(skill).d(1)
            .d(hit_ms).d(reuse_ms).d(0).d(0).d(0).to_bytes()
        )
        game = GameClient(None)
        game.world = world
        game._dispatch(0x48, packet)

    async def test_observed_cast_time_blocks_early_heal_and_reuse_live_q226(self):
        bot = self.make_companion(leader_hp=20)
        world = bot.client.world
        bot.client.learn(1204, 2)
        original_cast = bot.client.use_skill

        async def server_cast(skill_id, ctrl=False):
            await original_cast(skill_id, ctrl=ctrl)
            # Captured on this local aCis: XML 4/5 s became 5.741/7.176 s.
            hit, reuse = (5741, 7320) if skill_id == 1204 else (7176, 12200)
            self.deliver_server_cast(world, world.me.object_id, world.target_id, skill_id, hit, reuse)

        bot.client.use_skill = server_cast
        bot.client.wait_skill_landed = AsyncMock(side_effect=lambda *args, **kwargs: world.last_own_cast)
        with patch("l2bot.ai.companion.time.monotonic", return_value=100):
            self.assertTrue(await bot._cast_on(world.me.object_id, 1204, hit_time_ms=4000))
        with patch("l2bot.ai.companion.time.monotonic", return_value=104.6):
            self.assertFalse(await bot._support_tick())
            self.assertEqual([e[1] for e in bot.client.events if e[0] == "skill"], [1204])
        with patch("l2bot.ai.companion.time.monotonic", return_value=106.25):
            self.assertTrue(await bot._maybe_heal())
            self.assertAlmostEqual(bot._busy_until, 113.926)
        with patch("l2bot.ai.companion.time.monotonic", return_value=117):
            self.assertFalse(bot._is_ready(HEAL, 10000))
        with patch("l2bot.ai.companion.time.monotonic", return_value=118.46):
            self.assertTrue(bot._is_ready(HEAL, 10000))

    async def test_heal_reservation_covers_observed_cast_not_just_xml_time(self):
        from l2bot.ai.coordinator import Coordinator
        from l2bot.config.loader import PanelConfig
        from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig

        first = self.make_companion(leader_hp=20)
        second = self.make_companion(leader_hp=20)
        coord = Coordinator(PartySetup(".", "Leader", SpawnConfig(), FormationConfig(), PanelConfig()))
        for index, bot in enumerate((first, second), 1):
            bot.char_name = bot.client.world.me.name = f"Healer{index}"
            bot.client.world.me.object_id = index
            bot.config.role = "healer"
            coord.register(bot)

        async def confirmed(*args, **kwargs):
            world = first.client.world
            self.deliver_server_cast(world, world.me.object_id, 5, HEAL, 7176, 12200)
            return True

        first._cast_on = AsyncMock(side_effect=confirmed)
        second._cast_on = AsyncMock(return_value=True)
        with patch("l2bot.ai.companion.time.monotonic", return_value=100):
            self.assertTrue(await first._maybe_heal())
        with patch("l2bot.ai.companion.time.monotonic", return_value=105.6):
            self.assertFalse(await second._maybe_heal())
            second._cast_on.assert_not_awaited()
        with patch("l2bot.ai.companion.time.monotonic", return_value=107.7):
            self.assertTrue(await second._maybe_heal())
            second._cast_on.assert_awaited_once()

    def test_other_casters_do_not_block_own_support_and_legacy_calls_have_no_timing(self):
        bot = self.make_companion()
        world = bot.client.world
        with patch("l2bot.ai.companion.time.monotonic", return_value=100):
            self.deliver_server_cast(world, 99, 5, HEAL, 7176, 12200)
            self.assertEqual(world.own_cast_until, 0)
            self.assertEqual(world.own_reuse_until, {})
            self.assertTrue(bot._is_ready(HEAL, 10000))
            self.deliver_server_cast(world, world.me.object_id, 5, HEAL, 7176, 12200)
            self.assertEqual(world.own_cast_hit_time_ms, 7176)
            world.record_cast(world.me.object_id, 5, SHIELD)
            self.assertEqual(world.own_cast_hit_time_ms, 0)
            self.assertEqual(world.own_cast_until, 0)

    @requires_acis_datapack
    async def test_party_healer_uses_potion_under_attack_without_casting_a_nuke(self):
        bot = self.make_companion(leader_hp=20)
        world = bot.client.world
        world.me.class_id = 29
        world.me.hp = world.me.max_hp // 3
        world.mark_combat(world.me.object_id, stance=True)
        bot.client.put_item(80, 1061)  # Healing Potion, local XML.
        bot.client.consume_items = True
        bot._cast_on = AsyncMock(return_value=True)

        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot.client.events, [("item", 80)])
        bot._cast_on.assert_not_awaited()

        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot._cast_on.await_args.args, (5, HEAL))

    async def test_critical_leader_heal_precedes_forced_buff(self):
        bot = self.make_companion(leader_hp=20)
        bot._force_buff = True
        bot._cast_on = AsyncMock(return_value=True)
        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot._cast_on.await_args.args, (5, HEAL))
        self.assertTrue(bot._force_buff)

    async def test_attacked_healer_protects_self_before_a_less_wounded_leader(self):
        for under_attack, leader_hp, heal_self in ((True, 69, True), (False, 69, False), (True, 20, False)):
            with self.subTest(under_attack=under_attack, leader_hp=leader_hp):
                bot = self.make_companion(leader_hp=leader_hp)
                bot.config.heals = [HealSpec(HEAL)]
                world = bot.client.world
                world.me.hp = world.me.max_hp * 0.53
                if under_attack:
                    bot.client.spawn(10, 20233, 70)
                    bot.client.start_combat(10)
                bot._cast_on = AsyncMock(return_value=True)

                self.assertTrue(await bot._maybe_heal())
                target = world.me.object_id if heal_self else world.party_leader_id
                self.assertEqual(bot._cast_on.await_args.args, (target, HEAL))

    async def test_group_heal_uses_self_cast_and_covers_in_range_allies(self):
        bot = self.make_companion(leader_hp=50, other_hp=55)
        world = bot.client.world
        bot._cast_on = AsyncMock(return_value=True)
        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot._cast_on.await_args.args, (world.me.object_id, GROUP_HEAL))
        self.assertTrue(bot._cast_on.await_args.kwargs["party_wide"])

    def test_group_heal_needs_enough_mp_and_two_allies_in_range(self):
        bot = self.make_companion(leader_hp=50, other_hp=60)
        world = bot.client.world
        world.players[6].x = skill_combat_stats(GROUP_HEAL, 1).radius + 10
        actions = healing_queue(world, bot.config, world.party_leader(), lambda *_: True)
        self.assertTrue(actions)
        self.assertEqual({action.spec.id for action in actions}, {HEAL})
        world.me.mp = 0
        self.assertEqual(healing_queue(world, bot.config, world.party_leader(), lambda *_: True), [])

    async def test_rollover_refreshes_buff_inside_window_once(self):
        bot = self.make_companion()
        bot._cast_on = AsyncMock(return_value=True)
        bot.config.buff_refresh_seconds = 8
        world = bot.client.world
        for oid in (world.me.object_id, 5, 6):
            world.mark_buff(oid, SHIELD, 10000)
        self.assertFalse(await bot._maybe_buff())
        world.mark_buff(5, SHIELD, 7000, now=time.monotonic())
        self.assertTrue(await bot._maybe_buff())
        self.assertEqual(bot._cast_on.await_args.args, (5, SHIELD))
        self.assertFalse(await bot._maybe_buff())
        bot._cast_on.assert_awaited_once()

    async def test_short_buff_does_not_immediately_refresh(self):
        bot = self.make_companion()
        bot.config.buff_refresh_seconds = 8
        bot.config.buffs = [BuffSpec(SHIELD, duration_ms=4000)]
        for oid in (bot.client.world.me.object_id, 5, 6):
            bot.client.world.mark_buff(oid, SHIELD, 3000)
        bot._cast_on = AsyncMock()
        self.assertFalse(await bot._maybe_buff())
        bot._cast_on.assert_not_awaited()

    async def test_heal_thresholds_follow_target_role_and_skill_limit(self):
        bot = self.make_companion(leader_hp=40, other_hp=40)
        world = bot.client.world
        world.me.hp = 40
        bot.config.heal_leader_hp_percent = 35
        bot.config.heal_self_hp_percent = 30
        bot.config.heal_party_hp_percent = 70
        bot.config.heals = [HealSpec(HEAL, hp_threshold_percent=35)]
        bot._cast_on = AsyncMock(return_value=True)
        self.assertFalse(await bot._maybe_heal())
        bot.config.heals[0].hp_threshold_percent = 70
        self.assertTrue(await bot._maybe_heal())
        self.assertEqual(bot._cast_on.await_args.args, (6, HEAL))

        world.party[6].hp = 90
        bot._skill_next.clear()
        self.assertFalse(await bot._maybe_heal())
        bot._cast_on.assert_awaited_once()

    @requires_acis_datapack
    async def test_resurrection_is_blocked_in_combat_and_requires_approval_for_disabled_skill(self):
        bot = self.make_companion()
        world = bot.client.world
        world.mark_dead(5)
        bot.client.learn(RESURRECTION)
        bot.config.heals = [HealSpec(RESURRECTION, kind="resurrect", auto=False)]
        bot.config.auto_buff = False
        bot._cast_on = AsyncMock(return_value=True)
        self.assertFalse(await bot._support_tick())
        world.mark_combat(6, stance=True)
        bot._force_heal = True
        self.assertFalse(await bot._support_tick())
        bot.client.end_combat()
        bot._force_heal = True
        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot._cast_on.await_args.args, (5, RESURRECTION))
        bot._cast_on.assert_awaited_once()

    @requires_acis_datapack
    async def test_cure_uses_observed_debuff_type_and_negate_level(self):
        bot = self.make_companion()
        world = bot.client.world
        bot.client.learn(PURIFY)
        bot.config.heals = [HealSpec(PURIFY, kind="cure")]
        bot.config.auto_buff = False
        bot._cast_on = AsyncMock(return_value=True)
        world.replace_party_effects(5, {POISON: (7, 20)})
        self.assertFalse(await bot._support_tick())
        world.replace_party_effects(5, {POISON: (1, 20)})
        self.assertTrue(await bot._support_tick())
        self.assertEqual(bot._cast_on.await_args.args, (5, PURIFY))
        world.replace_party_effects(5, {SHIELD: (1, 20)})
        bot._skill_next.clear()
        self.assertFalse(await bot._support_tick())
        bot._cast_on.assert_awaited_once()

    def test_party_spelled_uses_only_player_entries_and_replaces_the_snapshot(self):
        client = GameClient(None)
        world = client.world
        world.me.object_id = 1
        world.upsert_party_member(PartyMember(5, "Leader"))
        packet = PacketWriter().c(0xEE).d(0).d(5).d(1).d(POISON).h(2).d(20).to_bytes()
        client._dispatch(0xEE, packet)
        self.assertEqual(world.active_effects(5), {POISON: 2})
        client._dispatch(0xEE, PacketWriter().c(0xEE).d(2).d(5).d(0).to_bytes())
        self.assertEqual(world.active_effects(5), {POISON: 2})
        client._dispatch(0xEE, PacketWriter().c(0xEE).d(0).d(5).d(0).to_bytes())
        self.assertEqual(world.active_effects(5), {})

    @requires_acis_datapack
    async def test_weaker_buff_is_skipped_even_when_forced(self):
        bot = self.make_companion()
        world = bot.client.world
        bot.config.buffs[0].on_self = False
        world.replace_party_effects(5, {CHANT_OF_SHIELDING: (3, 100)})
        world.replace_party_effects(6, {SHIELD: (3, 100)})
        bot._cast_on = AsyncMock(return_value=True)
        self.assertFalse(await bot._maybe_buff(force=True))
        world.replace_party_effects(6, {})
        self.assertTrue(await bot._maybe_buff(force=True))
        self.assertEqual(bot._cast_on.await_args.args, (6, SHIELD))

    @requires_acis_datapack
    async def test_group_buff_does_not_overwrite_other_recipient(self):
        bot = self.make_companion()
        bot.client.learn(CHANT_OF_SHIELDING)
        bot.config.buffs = [BuffSpec(CHANT_OF_SHIELDING, target="PARTY", on_party=False, on_leader=False)]
        world = bot.client.world
        world.replace_party_effects(5, {SHIELD: (3, 100)})
        bot._cast_on = AsyncMock(return_value=True)
        self.assertFalse(await bot._maybe_buff(force=True))
        self.assertEqual(bot._cast_on.await_count, 0)
