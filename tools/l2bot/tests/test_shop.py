"""Юнит-тесты M8: план закупок, запас адены, снаряжение, стрелы."""

from __future__ import annotations

import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.learner import LearnController
from l2bot.ai.shopper import (
    ShopController, build_shop_plan, buy_needed, format_shop_ask, format_shop_limits,
    format_shop_report, is_shop_command, shop_mode,
)
from l2bot.commands.intents import Intent
from l2bot.commands.nlu import understand
from l2bot.config.loader import PartyConfig
from l2bot.data.shops import (
    ADENA_ID, ARROW_WOOD, BLESSED_SOE, HP_LESSER, MP_POTION, SOE_ID, SPS_D,
    arrows_for_level, item_data, item_name, nearest_product, nearest_sale_merchant, products_for_item,
)
from l2bot.world.state import Actor, BuyOffer, InventoryItem, SellOffer, ShopBuyList, ShopSellList, WorldState
from sim.fake_client import FakeClient
from sim.q409 import QUEST
from sim.acis_fixture import requires_acis_datapack


def _world(*, level=7, class_id=25, adena=100000, items=None, x=45800, y=52300) -> WorldState:
    w = WorldState()
    w.me = Actor(object_id=1, name="Heal", x=x, y=y, z=-2800, level=level, class_id=class_id, hp=200, max_hp=200, mp=100, max_mp=100)
    w.adena = adena
    oid = 10
    if adena:
        w.inventory[oid] = InventoryItem(oid, 57, adena)
        oid += 1
    for item_id, count in (items or {}).items():
        w.inventory[oid] = InventoryItem(oid, item_id, count)
        oid += 1
    return w


def _soe_config() -> PartyConfig:
    return PartyConfig(
        shop_buy_gear=False, shop_min_soe=3, shop_target_soe=3, shop_target_hp_potion=0,
        shop_target_mp_potion=0, shop_target_shots=0,
    )


def _sale_config(*, mode="ask", restock=False) -> PartyConfig:
    config = _soe_config()
    config.learn_skills = "off"
    config.shop_mode = mode
    config.shop_sell_ids = [1864, 1866]
    if not restock:
        config.shop_target_soe = 0
    return config


class ShopPlanTests(unittest.TestCase):
    @requires_acis_datapack
    def test_upcoming_book_reserve_limits_potions_to_minimum(self):
        cfg = PartyConfig(
            learn_skills="ask", shop_buy_gear=False, shop_min_hp_potion=2, shop_target_hp_potion=10,
            shop_target_soe=0, shop_target_mp_potion=0, shop_target_shots=0,
        )
        world = _world(level=6, class_id=25)
        product = nearest_product(HP_LESSER, world.me.x, world.me.y)
        world.adena = cfg.shop_adena_reserve + product.price * 3
        shop = ShopController(FakeClient(world), cfg)
        plan = shop.recompute()
        self.assertEqual([(need.item_id, need.want) for need in plan.needs], [(HP_LESSER, 2)])
        self.assertEqual(plan.book_reserve, product.price)
        self.assertIn("Spellbook", format_shop_limits(plan))
        self.assertIn("На книги отложено", format_shop_limits(plan))
        cfg.learn_skills = "off"
        self.assertEqual(shop.recompute().book_reserve, 0)

    @requires_acis_datapack
    def test_sale_window_waits_with_candidates_and_skips_keep_list(self):
        cfg = _sale_config()
        cfg.shop_sell_after_minutes = 1.0
        cfg.shop_keep_ids = [1866]
        shop = ShopController(FakeClient(_world(items={1864: 5, 1866: 8})), cfg)
        with patch("l2bot.ai.shopper.time.monotonic", return_value=100):
            self.assertFalse(shop.has_needs())
        with patch("l2bot.ai.shopper.time.monotonic", return_value=160):
            self.assertTrue(shop.wants_ask())
            self.assertEqual([sale.item_id for sale in shop.plan.sales], [1864])
            self.assertIn("всего 5 шт.", format_shop_ask(shop.plan))
            self.assertFalse(shop.wants_go())
            shop.note_ask()
            shop.accept_yes()
            self.assertEqual([sale.item_id for sale in shop.mission_plan().sales], [1864])

    @requires_acis_datapack
    def test_restock_when_below_min(self) -> None:
        cfg = PartyConfig()
        plan = build_shop_plan(_world(items={}), cfg, class_id=25, role="healer")
        ids = {n.item_id for n in plan.needs}
        self.assertIn(1060, ids)
        self.assertIn(2509, ids)  # spiritshot for mystic
        self.assertIn(736, ids)
        self.assertTrue(any("Lesser Healing" in n.name or "1060" in n.name for n in plan.needs) or 1060 in ids)

    @requires_acis_datapack
    def test_reserve_skips_expensive(self) -> None:
        cfg = PartyConfig()
        cfg.shop_adena_reserve = 10000
        cfg.shop_buy_gear = False
        # 10300 адены: запас 10000, бюджет 300 — хватит на 2 зелья (103) и не на 1000 SPS
        plan = build_shop_plan(_world(adena=10300, items={}), cfg, class_id=25, role="healer")
        self.assertTrue(plan.skipped_adena)
        # дешёвые шоты купятся частично, дорогие зелья/SoE — в skipped
        sps = [n for n in plan.needs if n.item_id == 2509]
        if sps:
            self.assertLess(sps[0].want, 200)
        self.assertTrue(any(n.item_id in (1060, 736, 2509) for n in plan.skipped_adena))
        self.assertLessEqual(sum(n.price * n.want for n in plan.needs), 300)

    @requires_acis_datapack
    def test_gear_for_mystic(self) -> None:
        cfg = PartyConfig()
        cfg.shop_buy_gear = True
        plan = build_shop_plan(_world(level=7, class_id=25, items={1060: 50, 2509: 2000, 736: 5}), cfg, class_id=25, role="healer")
        gear = [n for n in plan.needs if n.kind == "gear"]
        self.assertTrue(gear)
        self.assertEqual(gear[0].item_id, 7)

    @requires_acis_datapack
    def test_arrows_in_buylists(self) -> None:
        self.assertEqual(arrows_for_level(1)[0], ARROW_WOOD)
        self.assertTrue(products_for_item(17))
        self.assertTrue(products_for_item(1341))
        self.assertTrue(products_for_item(1342))
        self.assertEqual(item_name(17), "Wooden Arrow")
        ev = nearest_product(1060, 45800, 52300)
        self.assertIsNotNone(ev)
        self.assertEqual(ev.npc_id, 30150)

    @requires_acis_datapack
    def test_zero_target_skips_consumable(self) -> None:
        cfg = PartyConfig()
        cfg.shop_buy_gear = True
        cfg.shop_target_hp_potion = 0
        cfg.shop_min_hp_potion = 0
        cfg.shop_target_shots = 0
        cfg.shop_min_shots = 0
        cfg.shop_target_soe = 0
        cfg.shop_min_soe = 0
        plan = build_shop_plan(_world(level=7, class_id=25, items={}), cfg, class_id=25, role="healer")
        ids = {n.item_id for n in plan.needs}
        self.assertNotIn(1060, ids)
        self.assertNotIn(2509, ids)
        self.assertNotIn(736, ids)
        self.assertTrue(any(n.item_id == 7 and n.kind == "gear" for n in plan.needs))

    def test_ask_and_report(self) -> None:
        cfg = PartyConfig()
        plan = build_shop_plan(_world(items={}), cfg, class_id=25, role="healer")
        ask = format_shop_ask(plan)
        self.assertIn("Сходить в магазин", ask)
        report = format_shop_report(["Lesser Healing Potion x20"], ["Spiritshot: No Grade"], ["Apprentice's Rod"])
        self.assertIn("Купил", report)
        self.assertIn("Надел", report)
        self.assertIn("Не хватило", report)

    def test_command_and_mode(self) -> None:
        self.assertEqual(shop_mode("auto"), "auto")
        self.assertEqual(shop_mode(None), "ask")
        self.assertTrue(is_shop_command("закупись"))
        cmds = understand("закупись", source="party_chat")
        self.assertTrue(any(c.intent == Intent.SHOP for c in cmds))

    @requires_acis_datapack
    def test_weight_caps_combined_cart(self) -> None:
        world = _world()
        weight = item_data(SOE_ID).weight
        world.inventory_weight = 100
        world.inventory_weight_limit = world.inventory_weight + 2 * weight
        plan = build_shop_plan(world, _soe_config())
        self.assertEqual([(need.item_id, need.want) for need in plan.needs], [(SOE_ID, 2)])
        self.assertEqual([(need.item_id, need.want) for need in plan.skipped_capacity], [(SOE_ID, 1)])
        world.inventory_weight = world.inventory_weight_limit
        self.assertFalse(build_shop_plan(world, _soe_config()).needs)

    @requires_acis_datapack
    def test_full_inventory_allows_existing_stack_only(self) -> None:
        config = _soe_config()
        world = _world()
        world.inventory_slot_limit = len(world.inventory)
        self.assertFalse(build_shop_plan(world, config).needs)
        world = _world(items={SOE_ID: 1})
        world.inventory_slot_limit = len(world.inventory)
        self.assertEqual(build_shop_plan(world, config).needs[0].want, 2)

    @requires_acis_datapack
    def test_missing_consumables_are_reported_without_spending_the_reserve(self) -> None:
        config = _soe_config()
        config.shop_min_mp_potion = config.shop_target_mp_potion = 1
        config.shop_min_blessed_soe = config.shop_target_blessed_soe = 1
        config.shop_min_shots = config.shop_target_shots = 1
        d_grade_staff = 90  # Goat Head Staff in items/0000-0099.xml.
        world = _world(adena=config.shop_adena_reserve + 500, items={d_grade_staff: 1})
        world.equipped_oids = frozenset({world.item_object_id(d_grade_staff)})
        self.assertEqual(item_data(d_grade_staff).grade, "D")
        plan = build_shop_plan(world, config)
        self.assertTrue({MP_POTION, BLESSED_SOE, SPS_D}.isdisjoint(n.item_id for n in plan.needs))
        self.assertEqual(len(plan.unavailable), 3)
        self.assertIn("Mana Potion", format_shop_limits(plan))
        self.assertIn("Blessed SoE", format_shop_limits(plan))
        self.assertIn("D-соски", format_shop_limits(plan))
        self.assertLessEqual(sum(n.price * n.want for n in plan.needs), 500)
        self.assertEqual(world.adena, config.shop_adena_reserve + 500)

    @requires_acis_datapack
    def test_sale_allowlist_excludes_protected_reserved_and_equipped_items(self) -> None:
        world = _world(items={
            1864: 7, 1865: 3, 1866: 2, QUEST.mark_item_id: 1, HP_LESSER: 2, 58: 1, 2: 1,
        })
        world.equipped_oids = frozenset({world.item_object_id(58)})
        config = _soe_config()
        config.shop_sell_ids = [1864, QUEST.mark_item_id, HP_LESSER, ADENA_ID, 58, 2]
        config.shop_sell_categories = ["material", "armor"]
        config.shop_keep_ids = [1865]
        plan = build_shop_plan(world, config)
        self.assertEqual([(sale.item_id, sale.count) for sale in plan.sales], [(1864, 7), (1866, 2)])
        self.assertIn("К продаже отобраны", format_shop_ask(plan))
        self.assertFalse(build_shop_plan(world, _soe_config()).sales)


class ShopMissionTests(unittest.IsolatedAsyncioTestCase):
    async def test_walks_around_giran_shop_wall_when_direct_merchant_approach_fails(self):
        from l2bot.ai.learner import configured_geomap
        from l2bot.ai.shopper import _approach_merchant

        if configured_geomap() is None:
            self.skipTest("нет geodata")
        product = next(p for p in products_for_item(910) if p.npc_id == 30091)
        # Фактическая позиция на тротуаре после неудачного подхода к Ellie.
        client = FakeClient(_world(x=80688, y=149194))
        client.world.me.z = -3464
        npc = client.spawn(100, product.npc_id, product.x, product.y, product.z, attackable=False)
        original_distance = client.world.me.distance_to(npc)
        with patch("l2bot.ai.shopper.ensure_interact_range", AsyncMock(return_value=(False, original_distance))):
            self.assertIs(await _approach_merchant(client, product.merchant, lambda: False), npc)
        self.assertLess(client.world.me.distance_to(npc), 150)
        moves = [event for event in client.events if event[0] == "move"]
        self.assertGreater(len(moves), 1)

    @requires_acis_datapack
    async def test_capacity_opens_sale_before_timer_only_when_safe(self):
        world = _world(items={1864: 5})
        world.entered = True
        world.inventory_weight_limit = 100
        world.inventory_weight = 79
        client = FakeClient(world)
        cfg = _sale_config(mode="auto")
        cfg.shop_sell_after_minutes = 30
        cfg.shop_return_weight_percent = 80
        learner = LearnController(client, cfg)
        learner.shop = ShopController(client, cfg)
        learner._run_mission = AsyncMock()
        self.assertFalse(await learner.tick())
        world.inventory_weight = 80
        client.start_combat(40)
        self.assertFalse(await learner.tick())
        learner._run_mission.assert_not_awaited()
        self.assertIn("80%", learner.shop.plan.capacity_reason)
        client.end_combat()
        self.assertTrue(await learner.tick())
        learner._run_mission.assert_awaited_once_with(do_learn=False, do_shop=True)

    @requires_acis_datapack
    async def test_ask_needs_consent_and_a_safe_window(self):
        client = FakeClient(_world())
        client.world.entered = True
        config = _soe_config()
        config.learn_skills = "off"
        config.shop_mode = "ask"
        learner = LearnController(client, config)
        learner.shop = ShopController(client, config)
        learner._run_mission = AsyncMock()
        self.assertFalse(await learner.tick())
        self.assertTrue(any(event[0] == "say_party" and "Сходить в магазин?" in event[1] for event in client.events))
        learner.shop.accept_yes()
        client.start_combat(40)
        self.assertFalse(await learner.tick())
        learner._run_mission.assert_not_awaited()
        client.end_combat()
        self.assertTrue(await learner.tick())
        learner._run_mission.assert_awaited_once_with(do_learn=False, do_shop=True)

    @requires_acis_datapack
    async def test_rechecks_weight_and_live_price_before_sending_cart(self):
        world = _world(adena=20000)
        client = FakeClient(world)
        config = _soe_config()
        plan = build_shop_plan(world, config)
        self.assertEqual(plan.needs[0].want, 3)
        product = nearest_product(SOE_ID, world.me.x, world.me.y)
        npc = client.spawn(90, product.npc_id, product.x, product.y, product.z, attackable=False)
        world.me.x, world.me.y, world.me.z = npc.x + 90, npc.y, npc.z
        world.inventory_weight = 100
        world.inventory_weight_limit = world.inventory_weight + item_data(SOE_ID).weight
        price = (world.adena - config.shop_adena_reserve) // 2
        client.clear_buylist = lambda: None
        client.wait_buylist = AsyncMock(return_value=ShopBuyList(
            product.list_id, world.adena, [BuyOffer(SOE_ID, 99, price)],
        ))

        async def deliver(list_id, items):
            for item_id, count in items:
                client.put_item(91, item_id, count)
            world.adena -= price

        client.buy_items = AsyncMock(side_effect=deliver)
        with patch("l2bot.ai.shopper._walk_to", AsyncMock(return_value=True)):
            report = await buy_needed(client, plan, lambda: False)
        client.buy_items.assert_awaited_once_with(product.list_id, [(SOE_ID, 1)])
        self.assertIn("Купил", report)
        self.assertIn("Не помещается", report)
        self.assertGreaterEqual(world.adena, config.shop_adena_reserve)

    async def test_purchase_entry_point_sends_nothing_during_combat(self):
        client = FakeClient(_world())
        plan = build_shop_plan(client.world, _soe_config())
        client.start_combat(40)
        with patch("l2bot.ai.shopper._walk_to", AsyncMock()) as walk:
            report = await buy_needed(client, plan, lambda: False)
        walk.assert_not_awaited()
        self.assertIn("безопасного окна", report)
        self.assertEqual(client.events, [])

    @requires_acis_datapack
    async def test_sale_only_waits_for_yes_and_reuses_the_town_mission(self):
        client = FakeClient(_world(items={1864: 7}))
        client.world.entered = True
        config = _sale_config()
        learner = LearnController(client, config)
        learner.shop = ShopController(client, config)
        with patch("l2bot.ai.learner.run_learn_mission", AsyncMock(return_value="Продал Stem x7.")) as mission:
            self.assertFalse(await learner.tick())
            self.assertTrue(any("Stem x7" in event[1] for event in client.events if event[0] == "say_party"))
            mission.assert_not_awaited()
            client.put_item(client.world.item_object_id(1864), 1864, 10)
            client.put_item(92, 1866, 4)
            learner.shop.accept_yes()
            client.start_combat(40)
            self.assertFalse(await learner.tick())
            mission.assert_not_awaited()
            client.end_combat()
            self.assertTrue(await learner.tick())
        sent = mission.await_args.kwargs["shop_plan"]
        self.assertEqual([(sale.item_id, sale.count) for sale in sent.sales], [(1864, 7)])
        self.assertFalse(sent.needs)

    @requires_acis_datapack
    async def test_sale_modes_allow_only_auto_or_approved_sales(self):
        client = FakeClient(_world(items={1864: 7}))
        client.world.entered = True
        for mode in ("off", "auto"):
            with self.subTest(mode=mode):
                learner = LearnController(client, _sale_config(mode=mode))
                learner.shop = ShopController(client, learner.config)
                learner._run_mission = AsyncMock()
                self.assertEqual(await learner.tick(), mode == "auto")
                self.assertEqual(learner._run_mission.await_count, int(mode == "auto"))

    def shop_client(self, *, restock=False):
        world = _world(items={1864: 7, 1866: 2})
        world.entered = True
        client = FakeClient(world)
        product = nearest_product(SOE_ID, world.me.x, world.me.y)
        merchant = product.merchant if restock else nearest_sale_merchant(world.me.x, world.me.y)
        npc = client.spawn(90, merchant.npc_id, merchant.x, merchant.y, merchant.z, attackable=False)
        world.me.x, world.me.y, world.me.z = npc.x + 90, npc.y, npc.z
        client.on_action = lambda oid: client.page(oid, f'<a action="bypass -h npc_{oid}_Sell">Sell</a>')
        client.clear_sell_list = lambda: None
        client.wait_sell_list = AsyncMock(return_value=ShopSellList(
            0, world.adena, (SellOffer(world.item_object_id(1864), 1864, 7, 50),),
        ))

        async def settle(list_id, rows):
            for oid, item_id, count in rows:
                client.put_item(oid, item_id, world.inventory[oid].count - count)
            client.put_item(world.item_object_id(ADENA_ID), ADENA_ID, world.adena + sum(n for _, _, n in rows) * 50)

        client.sell_items = AsyncMock(side_effect=settle)
        return client, product

    @requires_acis_datapack
    async def test_sell_before_buy_uses_server_offers_and_frees_a_slot(self):
        client, product = self.shop_client()
        world = client.world
        config = _sale_config(mode="auto", restock=True)
        world.inventory_slot_limit = len(world.inventory)
        plan = build_shop_plan(world, config)
        self.assertFalse(plan.needs)
        sale_oid = world.item_object_id(1864)
        npc = client.spawn(93, product.npc_id, product.x, product.y, product.z, attackable=False)
        client.clear_buylist = lambda: None

        async def open_buylist(timeout=5):
            return ShopBuyList(product.list_id, world.adena, [BuyOffer(SOE_ID, 99, product.price)])

        async def walk_to_merchant(client, x, y, z, *args, **kwargs):
            await client.move_to(x + 90, y, z)
            return True

        client.wait_buylist = open_buylist
        async def deliver(list_id, items):
            client.sell_items.assert_awaited_once_with(0, [(sale_oid, 1864, 7)])
            client.put_item(94, SOE_ID, items[0][1])

        client.buy_items = AsyncMock(side_effect=deliver)
        with patch("l2bot.ai.shopper._walk_to", walk_to_merchant):
            report = await buy_needed(client, plan, lambda: False)
        self.assertIn("Продал Stem x7", report)
        self.assertIn("Остались в инвентаре Suede", report)
        self.assertIn("350 адены", report)
        client.buy_items.assert_awaited_once_with(product.list_id, [(SOE_ID, 3)])
        self.assertEqual(world.target_id, npc.object_id)
        self.assertEqual(world.item_count(1866), 2)

    @requires_acis_datapack
    async def test_sell_dialog_opens_on_second_click_standard_l2(self):
        client, _ = self.shop_client()
        plan = build_shop_plan(client.world, _sale_config(mode="auto"))
        clicks = []

        def on_action(oid):
            clicks.append(oid)
            if len(clicks) >= 2:  # первый клик только выбирает цель
                client.page(oid, f'<a action="bypass -h npc_{oid}_Sell">Sell</a>')

        client.on_action = on_action
        with patch("l2bot.ai.shopper._walk_to", AsyncMock(return_value=True)):
            report = await buy_needed(client, plan, lambda: False)
        self.assertNotIn("нет ссылки на продажу", report)
        client.sell_items.assert_awaited()

    @requires_acis_datapack
    async def test_combat_or_wrong_html_during_sell_dialog_stops_before_request(self):
        for interrupted in (True, False):
            with self.subTest(interrupted=interrupted):
                client, _ = self.shop_client()
                plan = build_shop_plan(client.world, _sale_config())
                if interrupted:
                    async def open_sell_list():
                        client.start_combat(40)
                        return ShopSellList(0, client.world.adena, ())
                    client.wait_sell_list = open_sell_list
                else:
                    client.on_action = lambda oid: client.page(oid, '<a action="bypass -h npc_99_Sell">Sell</a>')
                with patch("l2bot.ai.shopper._walk_to", AsyncMock(return_value=True)):
                    await buy_needed(client, plan, lambda: False)
                client.sell_items.assert_not_awaited()

    @requires_acis_datapack
    async def test_unconfirmed_sale_is_not_sent_again_with_stale_inventory(self):
        client, _ = self.shop_client()
        client.sell_items.side_effect = None
        plan = build_shop_plan(client.world, _sale_config(mode="auto"))
        with patch("l2bot.ai.shopper._walk_to", AsyncMock(return_value=True)), patch(
            "l2bot.ai.shopper.time", new=client,
        ), patch("l2bot.ai.shopper.asyncio", new=client):
            client.monotonic = client.clock
            report = await buy_needed(client, plan, lambda: False)
            await buy_needed(client, plan, lambda: False)
        self.assertIn("Не удалось подтвердить", report)
        self.assertNotIn("Продал", report)
        client.sell_items.assert_awaited_once()


if __name__ == "__main__":
    unittest.main()
