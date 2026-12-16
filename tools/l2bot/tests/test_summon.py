import unittest
from unittest.mock import AsyncMock

from l2bot.ai.combat import Combat
from l2bot.ai.roles import combat_profile
from l2bot.config.loader import HuntConfig, PetConfig
from l2bot.data.combat_stats import skill_combat_stats
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient
from l2bot.world.state import InventoryItem, PetKind, PetState
from sim.fake_client import FakeClient
from sim.world_factory import make_world
from sim.acis_fixture import requires_acis_datapack


class SummonTests(unittest.IsolatedAsyncioTestCase):
    async def test_own_pet_packets_and_regular_actions(self):
        game = GameClient(None)
        who = 900
        info = (PacketWriter().c(0xB1).d(2).d(who).d(1012077).d(0).d(10).d(20).d(30)
                .b(bytes(92)).b(bytes([1, 1, 0, 0, 0])).s("Wolf").s("Owner").b(bytes(12))
                .d(18).d(70).d(60).d(100).d(25).d(30))
        game._dispatch(0xB1, info.to_bytes())
        pet = game.world.pet
        self.assertEqual((pet.object_id, pet.kind, pet.npc_id, pet.name, pet.fed, pet.max_fed),
                         (who, PetKind.PET, 12077, "Wolf", 18, 70))
        row = PacketWriter().h(1).d(401).d(2515).d(2).b(bytes(14)).to_bytes()
        game._dispatch(0xB2, PacketWriter().c(0xB2).h(1).b(row).to_bytes())
        self.assertEqual(pet.inventory[401], InventoryItem(401, 2515, 2))
        game._dispatch(0xB3, PacketWriter().c(0xB3).h(1).h(3).b(row).to_bytes())
        self.assertFalse(pet.inventory)
        status = PacketWriter().c(0xB5).d(2).d(who).d(11).d(21).d(31).s("Owner").d(41).d(70).d(61).d(100).d(25).d(30)
        game._dispatch(0xB5, status.to_bytes())
        self.assertEqual((pet.x, pet.y, pet.z, pet.fed, pet.hp), (11, 21, 31, 41, 61))
        game.world.clear_region()
        self.assertIs(game.world.pet, pet)
        game._dispatch(0xB6, PacketWriter().c(0xB6).d(2).d(who).to_bytes())
        self.assertIsNone(game.world.pet)
        game._send = AsyncMock()
        await game.pet_action(16)
        await game.give_pet_item(400, 1)
        await game.use_pet_item(401)
        self.assertEqual([call.args[0] for call in game._send.await_args_list], [
            PacketWriter().c(0x45).d(16).d(0).c(0).to_bytes(),
            PacketWriter().c(0x8B).d(400).d(1).to_bytes(),
            PacketWriter().c(0x8A).d(401).to_bytes(),
        ])

    @requires_acis_datapack
    async def test_item_pet_is_fed_from_its_inventory_and_attacks_the_same_target_once(self):
        client = FakeClient(make_world())
        world = client.world
        client.put_item(400, 2375)
        client.put_item(401, 2515, 2)
        client.give_pet_item = AsyncMock()
        client.use_pet_item = AsyncMock()
        client.pet_action = AsyncMock()
        config = HuntConfig(pet=PetConfig(enabled=True, auto_summon=True, summon_item_id=2375, food_item_id=2515))
        combat = Combat(client, hunt=config, clock=client.clock, sleep=client.sleep)
        self.assertTrue(await combat.pet_tick())
        self.assertEqual(client.events, [("item", 400)])
        world.pet = PetState(900, PetKind.PET, hp=50, max_hp=50, fed=3, max_fed=90)
        self.assertTrue(await combat.pet_tick())
        client.give_pet_item.assert_awaited_once_with(401, 1)
        await client.sleep(3)
        world.pet.inventory[402] = InventoryItem(402, 2515, 1)
        self.assertTrue(await combat.pet_tick())
        client.use_pet_item.assert_awaited_once_with(402)
        mob = client.spawn(901, 20545, 20)
        await combat.engage(mob, (), use_pet=True)
        await combat.engage(mob, (), use_pet=True)
        client.pet_action.assert_awaited_once_with(16)
        self.assertEqual(world.target_id, mob.object_id)
        combat.pet.request(summon=False)
        self.assertTrue(await combat.pet_tick())
        client.pet_action.assert_awaited_with(19)
        world.pet = None
        await client.sleep(30)
        self.assertFalse(await combat.pet_tick())

    async def test_summoner_picks_learned_preset_skill_and_waits_for_servitor(self):
        skill_id = combat_profile(14).summons[0]
        stats = skill_combat_stats(skill_id, 1)
        client = FakeClient(make_world(class_id=14, level=40, mp=1000, max_mp=1000))
        client.learn(skill_id)
        if stats.item_count:
            client.put_item(400, stats.item_id, stats.item_count)
        config = HuntConfig(pet=PetConfig(enabled=True, auto_summon=True))
        combat = Combat(client, hunt=config, clock=client.clock, sleep=client.sleep)
        self.assertTrue(await combat.pet_tick())
        self.assertTrue(await combat.pet_tick())
        self.assertEqual(client.events, [("skill", skill_id, 0)])


    async def test_automatic_summon_can_use_another_learned_servitor_after_the_first_is_lost(self):
        from l2bot.ai.summon import PetController

        primary, alternative = 1226, 1227
        client = FakeClient(make_world(class_id=26, level=40, mp=1000, max_mp=1000))
        required_crystals = {}
        for skill_id in (primary, alternative):
            client.learn(skill_id)
            stats = skill_combat_stats(skill_id, 1)
            required_crystals[stats.item_id] = required_crystals.get(stats.item_id, 0) + stats.item_count
        for item_id, count in required_crystals.items():
            client.put_item(item_id, item_id, count)
        config = PetConfig(enabled=True, auto_summon=True)
        pets = PetController(client, client.clock)
        self.assertTrue(await pets.maintain(config, (primary, alternative), busy=False))
        self.assertEqual(client.events, [("skill", primary, 0)])
        client.world.pet = PetState(900, PetKind.SERVITOR, hp=100, max_hp=100)
        await pets.maintain(config, (primary, alternative), busy=False)
        client.world.pet = None
        await client.sleep(skill_combat_stats(primary, 1).hit_seconds + 4.0)
        config.summon_skill_id = primary
        self.assertFalse(await pets.maintain(config, (primary, alternative), busy=False))
        config.summon_skill_id = 0
        self.assertTrue(await pets.maintain(config, (primary, alternative), busy=False))
        self.assertEqual(client.events, [("skill", primary, 0), ("skill", alternative, 0)])


class PetDismissRetryTests(unittest.IsolatedAsyncioTestCase):
    async def test_dismiss_is_retried_while_server_refuses_after_battle_live_wolf(self):
        # Живой прогон: «отзови питомца» сразу после боя — сервер отказал
        # (PET_CANNOT_SENT_BACK_DURING_BATTLE), одна попытка — волк остался.
        from l2bot.ai.summon import PetController
        from l2bot.protocol import opcodes as op

        client = FakeClient(make_world())
        client.pet_action = AsyncMock()
        now = [0.0]
        pets = PetController(client, lambda: now[0])
        config = PetConfig(enabled=True)
        client.world.pet = PetState(900, PetKind.PET, hp=50, max_hp=50, fed=50, max_fed=90)
        pets.request(summon=False)
        self.assertTrue(await pets.maintain(config, (), busy=False))
        now[0] = 1.0
        self.assertFalse(await pets.maintain(config, (), busy=False))
        now[0] = 3.5
        self.assertTrue(await pets.maintain(config, (), busy=False))
        self.assertEqual([c.args[0] for c in client.pet_action.await_args_list], [op.PET_DISMISS, op.PET_DISMISS])
        client.world.pet = None
        now[0] = 7.0
        self.assertFalse(await pets.maintain(config, (), busy=False))
        self.assertEqual(pets._order, "")


class DeadPetTests(unittest.IsolatedAsyncioTestCase):
    async def test_dead_pet_is_not_resummoned_and_is_revived_with_scroll_live_wolf(self):
        # Живой прогон run3-5: волк погиб, при входе сервер вернул тот же труп; призыв ошейником невозможен.
        from l2bot.ai.summon import PetController
        from l2bot.protocol import opcodes as op

        client = FakeClient(make_world())
        client.pet_action = AsyncMock()
        client.put_item(400, 2375)
        now = [0.0]
        pets = PetController(client, lambda: now[0])
        config = PetConfig(enabled=True, auto_summon=True, summon_item_id=2375)
        client.world.pet = PetState(900, PetKind.PET, hp=0, max_hp=50, fed=50, max_fed=90, dead=True)
        pets.request(summon=False)
        self.assertFalse(await pets.maintain(config, (), busy=False))
        self.assertEqual(pets._order, "")
        client.pet_action.assert_not_awaited()
        self.assertNotIn(("item", 400), client.events)
        said = [e for e in client.events if e[0] in ("say_all", "say_party")]
        self.assertIn("Питомец погиб", said[0][1])
        now[0] = 5.0
        self.assertFalse(await pets.maintain(config, (), busy=False))
        self.assertEqual(said, [e for e in client.events if e[0] in ("say_all", "say_party")])
        client.put_item(401, 6387)
        self.assertTrue(await pets.maintain(config, (), busy=False))
        self.assertEqual(client.events[-1], ("action", 900))
        client.world.target_id = 900
        now[0] = 7.0
        self.assertTrue(await pets.maintain(config, (), busy=False))
        self.assertEqual(client.events[-1], ("item", 401))
        now[0] = 10.0
        self.assertFalse(await pets.maintain(config, (), busy=False))
        client.world.pet.dead, client.world.pet.hp = False, 20
        now[0] = 30.0
        await pets.maintain(config, (), busy=False)
        self.assertNotIn(("item", 400), client.events)
        self.assertEqual(pets._dead_pet, 0)


if __name__ == "__main__":
    unittest.main()
