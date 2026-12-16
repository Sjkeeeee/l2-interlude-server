from __future__ import annotations

import asyncio
from types import SimpleNamespace
from unittest import IsolatedAsyncioTestCase, TestCase
from unittest.mock import AsyncMock, patch

from l2bot.ai.combat import Combat
from l2bot.ai.companion import Companion, Mode
from l2bot.ai.coordinator import Coordinator
from l2bot.ai.quester import _do_kill
from l2bot.commands.address import recipients, split_address, understand_directed
from l2bot.commands.intents import Command, Intent
from l2bot.config.loader import NluConfig, PartyConfig, BuffSpec, HealSpec
from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig
from l2bot.data.quests import load_quests
from l2bot.world.state import Actor, PartyMember, SkillKnown, WorldState
from sim.fake_client import FakeClient as SimClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class FakeClient:
    def __init__(self, name: str) -> None:
        self.world = WorldState()
        self.world.entered = True
        self.world.me = Actor(object_id=hash(name) % 100000 + 1, name=name, x=0, y=0, z=0, hp=100, max_hp=100)


class FakeCompanion:
    def __init__(self, name: str, role: str, buffs, heals=None) -> None:
        self.client = FakeClient(name)
        self.config = PartyConfig(role=role, leader="TestLead", buffs=list(buffs), heals=list(heals or []))
        self.nlu = NluConfig(enabled=True, ollama=False)
        self.mode = Mode.FOLLOW
        self.follow_mode = "free"
        self.char_name = name
        self.handled: list[Command] = []
        self.coordinator = None
        self._native_follow_active = False

    def handle(self, command: Command) -> str:
        self.handled.append(command)
        return Companion.handle(self, command)  # type: ignore[arg-type]


def _setup() -> Coordinator:
    ps = PartySetup(
        path=".",
        leader="TestLead",
        spawn=SpawnConfig(),
        formation=FormationConfig(spacing=80, behind=40),
        panel=None,  # type: ignore[arg-type]
        bots=[],
    )
    # panel is required; give a dummy
    from l2bot.config.loader import PanelConfig
    ps.panel = PanelConfig()
    return Coordinator(ps)


class AddressTests(TestCase):
    def test_split_all_name_role(self):
        names = ["TestHeal", "TestChant"]
        self.assertEqual(split_address("все за мной", names)[0], "all")
        self.assertEqual(split_address("все за мной", names)[1], "за мной")
        self.assertEqual(split_address("TestHeal стой", names)[:3], ("name", "стой", ("TestHeal",)))
        self.assertEqual(split_address("хилер бафни", names)[0], "role")
        self.assertEqual(split_address("хилер бафни", names)[3], "healer")
        self.assertEqual(split_address("за мной", names)[0], "all")

    def test_understand_and_recipients(self):
        bots = [("TestHeal", "healer"), ("TestChant", "buffer")]
        d = understand_directed("все за мной", ["TestHeal", "TestChant"])
        self.assertFalse(d.unknown)
        self.assertEqual([c.intent for c in d.commands], [Intent.FOLLOW])
        self.assertEqual(recipients(d, bots), ["TestHeal", "TestChant"])
        d = understand_directed("TestChant стой", ["TestHeal", "TestChant"])
        self.assertEqual(recipients(d, bots), ["TestChant"])
        d = understand_directed("бафер бафни", ["TestHeal", "TestChant"])
        self.assertEqual(recipients(d, bots), ["TestChant"])
        # без адреса «бафни» уходит баферам/хилерам, не «всем подряд»
        d = understand_directed("бафни", ["TestHeal", "TestChant"])
        self.assertEqual(set(recipients(d, bots)), {"TestHeal", "TestChant"})


class CoordinatorTests(TestCase):
    def setUp(self):
        self.coord = _setup()
        self.heal = FakeCompanion(
            "TestHeal", "healer",
            [BuffSpec(id=1204, priority=100), BuffSpec(id=1040, priority=90), BuffSpec(id=1068, priority=80)],
            [HealSpec(id=1011)],
        )
        self.chant = FakeCompanion(
            "TestChant", "buffer",
            [
                BuffSpec(id=1007, target="PARTY", priority=100),
                BuffSpec(id=1009, target="PARTY", priority=90),
                BuffSpec(id=1040, priority=10),  # тот же Shield — должен отойти хилеру
            ],
        )
        self.coord.register(self.heal)
        self.coord.register(self.chant)

    def test_buff_ownership_no_duplicates(self):
        self.assertTrue(self.coord.owns_buff(self.heal, 1204))
        self.assertFalse(self.coord.owns_buff(self.chant, 1204))
        self.assertTrue(self.coord.owns_buff(self.heal, 1040))
        self.assertFalse(self.coord.owns_buff(self.chant, 1040))
        self.assertTrue(self.coord.owns_buff(self.chant, 1007))
        self.assertFalse(self.coord.owns_buff(self.heal, 1007))

    def test_heal_lock_blocks_second_until_first_releases(self):
        self.assertTrue(self.coord.may_heal(self.heal, 42, 50.0))
        self.assertFalse(self.coord.may_heal(self.chant, 42, 50.0))
        self.assertFalse(self.coord.may_heal(self.chant, 42, 10.0, force=True))
        self.coord.release_heal(self.heal, 42)
        self.assertTrue(self.coord.may_heal(self.chant, 42, 10.0, force=False))

    def test_group_heal_reservation_is_atomic(self):
        self.assertTrue(self.coord.may_heal(self.heal, 42, 9.0))
        self.assertFalse(self.coord.reserve_heals(self.chant, {40: 9.0, 42: 9.0}, force=True))
        self.assertTrue(self.coord.may_heal(self.chant, 40, 9.0))

    def test_formation_offsets_differ(self):
        a = self.coord.offset_for(self.heal)
        b = self.coord.offset_for(self.chant)
        self.assertNotEqual(a, b)
        self.assertEqual(a[0] + b[0], 0)
        self.assertEqual(a[1], -40)

    def test_formation_rotates_slots_to_stay_behind_a_moving_leader(self):
        leader = PartyMember(9, "TestLead", x=1000, y=2000, z=50)
        for bot in (self.heal, self.chant):
            world = bot.client.world
            world.me.x, world.me.y, world.me.z = 850, 2000, 50
            world.upsert_party_member(leader)
            world.players[leader.object_id].movement_direction = (1, 0)
        targets = [self.coord.formation_target(bot, leader) for bot in (self.heal, self.chant)]
        self.assertEqual(set(targets), {(960, 1960, 50), (960, 2040, 50)})

    def test_formation_detours_around_leader_before_entering_slot(self):
        bot = self.heal
        world = bot.client.world
        leader = PartyMember(9, "TestLead", x=1000, y=2000)
        world.upsert_party_member(leader)
        world.players[leader.object_id].movement_direction = (1, 0)
        world.me.x, world.me.y = 1300, 2000
        turn = self.coord.formation_target(bot, leader)
        self.assertEqual(turn[0], world.me.x)
        self.assertNotEqual(turn[1], world.me.y)
        world.me.x, world.me.y, world.me.z = turn
        self.assertLess(self.coord.formation_target(bot, leader)[0], leader.x)

    def test_one_summary_reply(self):
        reply = asyncio.run(self.coord.handle_party_text("TestLead", "все стой"))
        self.assertIsNotNone(reply)
        self.assertTrue(reply.startswith("Все:") or "Стою" in reply or "жду" in reply.lower() or "Стоя" in reply)
        self.assertEqual(self.heal.mode, Mode.STAY)
        self.assertEqual(self.chant.mode, Mode.STAY)
        # повтор того же пакета (второй клиент) не диспатчится
        again = asyncio.run(self.coord.handle_party_text("TestLead", "все стой"))
        self.assertIsNone(again)

    def test_named_command(self):
        asyncio.run(self.coord.handle_party_text("TestLead", "TestHeal стой"))
        self.assertEqual(self.heal.mode, Mode.STAY)
        self.assertEqual(self.chant.mode, Mode.FOLLOW)

    def test_buff_owner_uses_skill_list_and_falls_back_on_death(self):
        skill_id = 1040
        for bot in (self.heal, self.chant):
            bot.client.world.me.mp = 100
            bot.client.world.me.level = 44
        self.chant.client.world.skills[skill_id] = SkillKnown(skill_id, 1)
        self.assertTrue(self.coord.owns_buff(self.chant, skill_id))
        self.heal.client.world.skills[skill_id] = SkillKnown(skill_id, 3)
        self.assertTrue(self.coord.owns_buff(self.heal, skill_id))
        self.heal.client.world.mark_dead(self.heal.client.world.me.object_id)
        self.assertTrue(self.coord.owns_buff(self.chant, skill_id))

    def test_buff_reservation_and_reply_owner_transfer_on_disconnect(self):
        skill_id, target = 1040, 42
        self.assertTrue(self.coord.may_buff(self.heal, skill_id, target))
        self.assertFalse(self.coord.may_buff(self.heal, skill_id, target))
        self.assertFalse(self.coord.may_buff(self.chant, skill_id, target, force=True))
        self.assertTrue(self.coord.may_heal(self.heal, target, 20))
        self.coord.unregister(self.heal.char_name)
        self.assertEqual(self.coord._reply_bot, self.chant.char_name)
        self.assertTrue(self.coord.may_buff(self.chant, skill_id, target))
        self.assertTrue(self.coord.may_heal(self.chant, target, 20))


class QuestAssistTests(IsolatedAsyncioTestCase):
    def make_party(self, roles):
        coordinator = _setup()
        bots = []
        for oid, role in enumerate(roles, 1):
            client = SimClient(make_world(object_id=oid, name=f"QuestBot{oid}", level=20))
            client.world.in_party = True
            bot = Companion(client, PartyConfig(
                role=role, quest_mode="ask", auto_assist=role == "fighter", auto_heal=role == "healer",
            ))
            bot.quest.combat = Combat(client, clock=client.clock, sleep=client.sleep)
            coordinator.register(bot)
            bots.append(bot)
        for bot in bots:
            for member in bots:
                if member is not bot:
                    actor = member.client.world.me
                    bot.client.world.party[actor.object_id] = PartyMember(
                        object_id=actor.object_id, name=actor.name, hp=actor.hp, max_hp=actor.max_hp,
                    )
        return coordinator, bots

    async def test_second_bot_assists_only_after_first_hit_and_does_not_switch_mob(self):
        coordinator, (owner, helper) = self.make_party(("quester", "fighter"))
        quest = load_quests()[409]
        step = next(step for step in quest.steps if step.id == "kill_lizards")
        mob_oid, second_oid = 100, 101
        for bot in (owner, helper):
            bot.client.spawn(mob_oid, step.mob_ids[0], 70)
            bot.client.spawn(second_oid, step.mob_ids[0], 100)
        owner.quest.busy = True
        owner.client.set_cond(quest.quest_id, step.cond_from)
        owner.quest._say = AsyncMock()
        helper.client.world.leader_target_id = second_oid
        hits = []

        def owner_hit(oid):
            hits.append((owner.char_name, oid))

        def helper_hit(oid):
            hits.append((helper.char_name, oid))
            owner.client.die(oid)
            helper.client.die(oid)
            owner.client.set_cond(quest.quest_id, step.cond_to)

        owner.client.on_hit = owner_hit
        helper.client.on_hit = helper_hit
        sleep = owner.quest.combat.sleep

        async def tick_helper(seconds):
            await sleep(seconds)
            if not await helper._assist_quest():
                await helper._assist()

        owner.quest.combat.sleep = tick_helper
        self.assertIsNone(coordinator.quest_assist(helper))
        ok, note = await _do_kill(owner.quest, quest, step, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(hits, [(owner.char_name, mob_oid), (helper.char_name, mob_oid)])
        owner.quest._say.assert_awaited_once()
        self.assertIsNone(helper.quest.combat.live(second_oid))
        self.assertIsNone(coordinator.quest_assist(helper))

    async def test_owner_only_quest_targets_stay_with_the_quester_in_party(self):
        cases = (
            (215, "gather_essence_of_flame"),
            (218, "pushkin_materials"),
            (218, "adonius_materials"),
            (218, "recover_spear_parts"),
            (218, "unicorn_of_eva"),
            (226, "defeat_tatoma"),
        )
        for quest_id, step_id in cases:
            with self.subTest(quest_id=quest_id, step=step_id):
                coordinator, (owner, helper) = self.make_party(("quester", "fighter"))
                quest = load_quests()[quest_id]
                step = next(step for step in quest.steps if step.id == step_id)
                target_id = 100
                for bot in (owner, helper):
                    bot.client.spawn(target_id, step.mob_ids[0], 70)
                owner.quest.busy = True
                owner.client.set_cond(quest.quest_id, step.cond_from)
                helper.mode = Mode.ASSIST
                helper.client.world.leader_target_id = target_id
                self.assertTrue(owner.quest.has_assist_peer())
                owner_hits = []
                assist_checks = []

                def owner_hit(oid):
                    owner_hits.append(oid)
                    if len(owner_hits) == 2:
                        owner.client.die(oid)
                        helper.client.die(oid)
                        for item in step.drop_items:
                            owner.client.put_item(item.id, item.id, item.count)
                        owner.client.set_cond(quest.quest_id, step.cond_to)

                def helper_hit(oid):
                    self.fail(f"Помощник атаковал цель Q{quest_id} {oid}")

                owner.client.on_hit = owner_hit
                helper.client.on_hit = helper_hit
                sleep = owner.quest.combat.sleep

                async def tick_helper(seconds):
                    await sleep(seconds)
                    if len(owner_hits) == 1:
                        assist_checks.append(coordinator.quest_assist(helper))
                        if not await helper._assist_quest():
                            await helper._assist()

                owner.quest.combat.sleep = tick_helper
                ok, note = await _do_kill(owner.quest, quest, step, lambda: False)
                self.assertTrue(ok, note)
                self.assertEqual(owner_hits, [target_id, target_id])
                self.assertTrue(assist_checks)
                self.assertTrue(all(assignment is None for assignment in assist_checks))

    async def test_q218_fighter_defends_against_a_second_attacker_of_the_same_kind(self):
        coordinator, (owner, helper) = self.make_party(("quester", "fighter"))
        quest = load_quests()[218]
        step = next(step for step in quest.steps if step.id == "pushkin_materials")
        ore, wyrm = step.drop_items
        owner.client.put_item(ore.id, ore.id, ore.count)
        owner.client.put_item(wyrm.id, wyrm.id, wyrm.count - 1)
        main, backup, idle = 100, 101, 102
        for bot in (owner, helper):
            bot.client.spawn(main, wyrm.from_mob_ids[0], 24)
            bot.client.spawn(backup, wyrm.from_mob_ids[0], 28)
            bot.client.spawn(idle, wyrm.from_mob_ids[0], 32)
        owner.quest.busy = True
        owner.client.set_cond(quest.quest_id, step.cond_from)
        helper.mode = Mode.ASSIST
        helper.client.world.leader_target_id = main
        owner_hits, helper_hits = [], []

        def owner_hit(oid):
            self.assertEqual(oid, main)
            owner_hits.append(oid)
            if helper_hits:
                owner.client.die(oid)
                owner.client.put_item(wyrm.id, wyrm.id, wyrm.count)
                owner.client.set_cond(quest.quest_id, step.cond_to)

        def helper_hit(oid):
            self.assertEqual(oid, backup)
            helper_hits.append(oid)
            owner.client.die(oid)
            helper.client.die(oid)

        owner.client.on_hit = owner_hit
        helper.client.on_hit = helper_hit
        sleep = owner.quest.combat.sleep

        async def tick_helper(seconds):
            await sleep(seconds)
            await helper._assist_quest()

        owner.quest.combat.sleep = tick_helper
        with patch("l2bot.ai.coordinator.time.time", return_value=100):
            for oid in (main, backup):
                self.report_party_attack(owner, oid, owner.client.world.me.object_id)
            self.assertEqual(await _do_kill(owner.quest, quest, step, lambda: False), (True, ""))
        self.assertEqual(owner_hits, [main, main])
        self.assertEqual(helper_hits, [backup])
        self.assertFalse(owner.client.world.npcs[idle].is_dead)
        self.assertIsNone(coordinator.quest_assist(helper))

    async def test_q218_fighter_takes_second_attacker_from_an_interchangeable_spear_source(self):
        coordinator, (owner, fighter) = self.make_party(("quester", "fighter"))
        quest = load_quests()[218]
        step = next(step for step in quest.steps if step.id == "recover_spear_parts")
        for part in step.drop_items[:-1]:
            owner.client.put_item(part.id, part.id)
        last_part = step.drop_items[-1].id
        main, other, idle = 100, 101, 102
        shaman, overlord = step.mob_ids
        for bot in (owner, fighter):
            bot.client.spawn(main, shaman, 24)
            bot.client.spawn(other, overlord, 28)
            bot.client.spawn(idle, overlord, 32)
        owner.client.set_cond(quest.quest_id, step.cond_from)
        owner.quest.busy = True
        fighter.mode = Mode.ASSIST
        fighter.client.world.leader_target_id = main
        owner_hits, fighter_hits = [], []

        def owner_hit(oid):
            owner_hits.append(oid)
            if oid == main and fighter_hits:
                owner.client.die(oid)
                owner.client.put_item(last_part, last_part)
                owner.client.set_cond(quest.quest_id, step.cond_to)

        def fighter_hit(oid):
            fighter_hits.append(oid)
            owner.client.die(oid)
            fighter.client.die(oid)

        owner.client.on_hit = owner_hit
        fighter.client.on_hit = fighter_hit
        sleep = owner.quest.combat.sleep

        async def tick_fighter(seconds):
            await sleep(seconds)
            if not fighter_hits:
                self.assertEqual(coordinator.quest_assist(fighter), (owner.client.world.me.object_id, other))
                self.assertTrue(await fighter._assist_quest())

        owner.quest.combat.sleep = tick_fighter
        with patch("l2bot.ai.coordinator.time.time", return_value=100):
            for oid in (main, other):
                self.report_party_attack(owner, oid, owner.client.world.me.object_id)
            self.assertEqual(await _do_kill(owner.quest, quest, step, lambda: False), (True, ""))
        self.assertEqual(owner_hits, [main, main])
        self.assertEqual(fighter_hits, [other])
        self.assertFalse(owner.client.world.npcs[idle].is_dead)
        self.assertIsNone(coordinator.quest_assist(fighter))

    async def test_q218_fighter_defends_healer_from_a_completed_material_source(self):
        coordinator, (owner, fighter, healer) = self.make_party(("quester", "fighter", "healer"))
        quest = load_quests()[218]
        step = next(step for step in quest.steps if step.id == "pushkin_materials")
        ore, talon = step.drop_items
        main, attacker, idle = 100, 101, 102
        for bot in (owner, fighter, healer):
            bot.client.world.party_leader_id = owner.client.world.me.object_id
            bot.client.spawn(main, talon.from_mob_ids[0], 25)
            bot.client.spawn(attacker, ore.from_mob_ids[0], 30)
            bot.client.spawn(idle, ore.from_mob_ids[0], 40)
        owner.quest.busy = True
        owner.client.set_cond(quest.quest_id, step.cond_from)
        owner.client.put_item(ore.id, ore.id, ore.count)
        owner.client.put_item(talon.id, talon.id, talon.count - 1)
        fighter.mode = Mode.ASSIST
        fighter.client.world.leader_target_id = main
        owner_hits, fighter_hits = [], []

        def owner_hit(oid):
            self.assertEqual(oid, main)
            owner_hits.append(oid)
            if len(owner_hits) == 1:
                self.report_party_attack(fighter, attacker, healer.client.world.me.object_id)
            if fighter_hits:
                owner.client.die(oid)
                owner.client.put_item(talon.id, talon.id, talon.count)
                owner.client.set_cond(quest.quest_id, step.cond_to)

        def fighter_hit(oid):
            self.assertEqual(oid, attacker)
            fighter_hits.append(oid)
            fighter.client.die(oid)
            owner.client.die(oid)

        owner.client.on_hit = owner_hit
        fighter.client.on_hit = fighter_hit
        sleep = owner.quest.combat.sleep

        async def tick_fighter(seconds):
            await sleep(seconds)
            if not owner.client.world.npcs[main].is_dead:
                self.assertTrue(coordinator.quest_controls_target(main))
            await fighter._assist_quest()

        owner.quest.combat.sleep = tick_fighter
        with patch("l2bot.ai.coordinator.time.time", return_value=100):
            self.assertEqual(await _do_kill(owner.quest, quest, step, lambda: False), (True, ""))
        self.assertEqual(owner_hits, [main, main])
        self.assertEqual(fighter_hits, [attacker])
        self.assertFalse(fighter.client.world.npcs[idle].is_dead)
        self.assertIsNone(coordinator.quest_assist(fighter))

    async def test_q226_fighter_defends_from_wizard_while_owner_keeps_lord(self):
        coordinator, (owner, helper) = self.make_party(("quester", "fighter"))
        quest = load_quests()[226]
        wave = next(step for step in quest.steps if step.id == "summon_wizards_and_lord")
        fight = next(step for step in quest.steps if step.id == "defeat_lizardman_lord")
        lord, wizard, idle = 100, 101, 102
        wizard_id = next(iter(set(wave.script_spawns) - set(fight.mob_ids)))
        for bot in (owner, helper):
            bot.client.world.party_leader_id = owner.client.world.me.object_id
            bot.client.spawn(lord, fight.mob_ids[0], 25)
            bot.client.spawn(wizard, wizard_id, 30)
            bot.client.spawn(idle, wizard_id, 33)
        owner.quest.busy = True
        owner.client.set_cond(quest.quest_id, fight.cond_from)
        helper.mode = Mode.ASSIST
        helper.client.world.leader_target_id = lord
        owner_hits = []
        helper_hits = []

        def helper_hit(oid):
            self.assertEqual(oid, wizard)
            helper_hits.append(oid)
            helper.client.die(oid)

        def owner_hit(oid):
            self.assertEqual(oid, lord)
            owner_hits.append(oid)
            if helper_hits:
                owner.client.die(oid)
                item = fight.drop_items[0]
                owner.client.put_item(item.id, item.id)
                owner.client.set_cond(quest.quest_id, fight.cond_to)

        helper.client.on_hit = helper_hit
        owner.client.on_hit = owner_hit
        sleep = owner.quest.combat.sleep

        async def tick_helper(seconds):
            await sleep(seconds)
            await helper._assist_quest()

        owner.quest.combat.sleep = tick_helper
        with patch("l2bot.ai.coordinator.time.time", return_value=100):
            self.report_party_attack(helper, wizard, owner.client.world.me.object_id)
            ok, note = await _do_kill(owner.quest, quest, fight, lambda: False)
        self.assertTrue(ok, note)
        self.assertEqual(helper_hits, [wizard])
        self.assertEqual(owner_hits, [lord, lord])
        self.assertIsNone(coordinator.quest_assist(helper))

    async def test_critical_quest_heal_uses_one_reservation(self):
        coordinator, (owner, healer, other) = self.make_party(("quester", "healer", "healer"))
        oid = owner.client.world.me.object_id
        target_id = 100
        quest = load_quests()[409]
        step = next(step for step in quest.steps if step.id == "kill_lizards")
        owner.client.spawn(target_id, step.mob_ids[0], 70)
        owner.quest.busy = True
        owner.quest.protected_mob_ids.update(step.mob_ids)
        owner.client.world.own_npc_hits.add(target_id)
        owner.quest.assist_target = target_id
        for bot in (healer, other):
            bot.client.world.party[oid].hp = 10
            bot.config.heals = [HealSpec(id=1011)]
            bot.client.learn(1011)
            bot._cast_on = AsyncMock(return_value=True)

        self.assertEqual(coordinator.quest_assist(healer), (oid, target_id))
        self.assertTrue(await healer._assist_quest())
        self.assertFalse(await other._assist_quest())
        healer._cast_on.assert_awaited_once()
        other._cast_on.assert_not_awaited()

    def report_party_attack(self, observer, attacker, target):
        from l2bot.protocol.buffer import PacketWriter
        from l2bot.protocol.game import GameClient
        from l2bot.protocol import opcodes as op

        packet = PacketWriter().c(op.S_ATTACK).d(attacker).d(target).d(20).c(0).to_bytes()
        game = GameClient(None)
        game.world = observer.client.world
        game._dispatch(op.S_ATTACK, packet)

    async def test_idle_leader_fighter_defends_healer_from_confirmed_attack_live_q226(self):
        coordinator, (owner, fighter, healer) = self.make_party(("quester", "fighter", "healer"))
        owner.quest.busy = True
        fighter.client.world.me.class_id = 2
        fighter.client.world.me.level = 39
        # Logical attack time must not expire during a cold XML/profile load.
        with patch("l2bot.ai.coordinator.time.time", return_value=100):
            for bot in (owner, fighter, healer):
                bot.client.world.party_leader_id = owner.client.world.me.object_id
                bot.client.spawn(100, 20495, 70)  # Turek Orc Warlord, local XML.
                self.report_party_attack(bot, 100, healer.client.world.me.object_id)
            healer.client.world.me.class_id = 29
            healer.client.learn(1177)
            healer.mode = fighter.mode = Mode.ASSIST
            self.assertEqual(coordinator.assist_target(fighter), 100)
            await healer._assist()
            self.assertFalse(any(e[0] in {"attack", "skill"} for e in healer.client.events))
            fighter.client.on_hit = fighter.client.die
            for _ in range(3):
                await fighter._assist()
                await fighter.client.sleep(1)
                if fighter.client.world.npcs[100].is_dead:
                    break
            self.assertEqual([e[1] for e in fighter.client.events if e[0] == "attack"], [100])

    async def test_fighter_defends_the_healer_while_the_leader_has_a_reserved_quest_target(self):
        for ipc in (False, True):
            with self.subTest(ipc=ipc):
                coordinator, (owner, fighter, healer) = self.make_party(("quester", "fighter", "healer"))
                if ipc:
                    coordinator.ipc = SimpleNamespace(active=lambda: [])
                owner_id = owner.client.world.me.object_id
                healer_id = healer.client.world.me.object_id
                owner.quest.busy = True
                owner.quest.protected_mob_ids.add(20087)
                fighter.client.world.me.class_id = 2
                fighter.mode = Mode.ASSIST
                for bot in (owner, fighter, healer):
                    world = bot.client.world
                    world.party_leader_id = owner_id
                    world.leader_target_id = 100
                    bot.client.spawn(100, 20087, 45)
                    bot.client.spawn(101, 21015, 60)
                fighter.client.on_hit = fighter.client.die

                with patch("l2bot.ai.coordinator.time.time", return_value=100):
                    self.report_party_attack(fighter, 100, owner_id)
                    self.report_party_attack(fighter, 101, healer_id)
                    self.assertIsNotNone(fighter.quest.combat.live(100))
                    self.assertTrue(coordinator.quest_controls_target(100))
                    self.assertEqual(coordinator.assist_target(fighter), 101)
                    await fighter._assist()

                self.assertEqual([e[1] for e in fighter.client.events if e[0] == "attack"], [101])
                self.assertFalse(fighter.client.world.npcs[100].is_dead)

    def test_valid_leader_target_precedes_defense_fallback(self):
        coordinator, (owner, fighter) = self.make_party(("quester", "fighter"))
        for bot in (owner, fighter):
            bot.client.world.party_leader_id = owner.client.world.me.object_id
            bot.client.spawn(100, 20495, 70)
            bot.client.spawn(101, 20497, 90)
        self.report_party_attack(fighter, 100, owner.client.world.me.object_id)
        fighter.client.world.leader_target_id = 101
        self.assertEqual(coordinator.assist_target(fighter), 101)
        fighter.client.world.leader_target_id = 0
        self.assertEqual(coordinator.assist_target(fighter), 100)

    @requires_acis_datapack
    def test_defense_fallback_filters_quest_raid_player_stale_dead_far_and_idle(self):
        import time
        coordinator, (owner, fighter) = self.make_party(("quester", "fighter"))
        world = fighter.client.world
        for bot in (owner, fighter):
            bot.client.world.party_leader_id = owner.client.world.me.object_id
            bot.client.spawn(100, 20495, 70)
        owner.quest.busy = True
        owner.quest.protected_mob_ids.add(20495)
        tatoma = next(s for s in load_quests()[226].steps if s.id == "defeat_tatoma").mob_ids[0]
        for oid, npc, x in (
            (101, 25372, 80), (102, tatoma, 90), (104, 20497, 100),
            (105, 20497, fighter.hunt.radius + 1000), (106, 20497, 120),
            (107, 20497, 130), (108, 20497, 150),
        ):
            fighter.client.spawn(oid, npc, x)
        world.players[103] = Actor(103, "Player", x=90)
        for oid in (100, 101, 102, 103, 104, 105, 106, 108):
            world.last_aggressors[oid] = time.time()
        world.last_aggressors[106] -= 20
        world.npcs[104].is_dead = True
        self.assertEqual(coordinator.assist_target(fighter), 108)
        world.npcs[108].is_dead = True
        self.assertEqual(coordinator.assist_target(fighter), 0)

    def test_defense_does_not_chase_archer_beyond_leader_combat_leash(self):
        coordinator, (owner, fighter) = self.make_party(("quester", "fighter"))
        world = fighter.client.world
        world.party_leader_id = owner.client.world.me.object_id
        world.party[world.party_leader_id].x = 100
        world.party[world.party_leader_id].y = 100
        world.me.x, world.me.y = 1600, 100
        fighter.client.spawn(100, 20496, 1620, 100)  # Confirmed archer beside the fighter, far from the leader.
        fighter.client.spawn(101, 20497, 1150, 100)
        self.report_party_attack(fighter, 100, world.me.object_id)
        self.report_party_attack(fighter, 101, world.me.object_id)
        fighter.quest.combat.target_id = 100
        self.assertEqual(coordinator.assist_target(fighter), 101)
        world.npcs[101].is_dead = True
        self.assertEqual(coordinator.assist_target(fighter), 0)
