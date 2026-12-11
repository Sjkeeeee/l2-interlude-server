"""Регрессии, найденные живым прогоном на aCis."""

import unittest

from l2bot.world.state import Actor, WorldState


class StatusUpdateOrderTests(unittest.TestCase):
    def test_max_hp_before_cur_hp_does_not_kill_npc(self):
        # Player.setTarget в aCis: MAX_HP (10), затем CUR_HP (9).
        world = WorldState(me=Actor(1, x=0, y=0, z=0))
        mob = Actor(500, npc_id=1_027_032, x=10, y=0, z=0, is_npc=True, is_attackable=True)
        world.npcs[mob.object_id] = mob
        world.apply_status(500, 10, 220)
        self.assertFalse(mob.is_dead)
        world.apply_status(500, 9, 180)
        self.assertFalse(mob.is_dead)
        self.assertEqual(world.kills, 0)

    def test_cur_hp_zero_still_marks_npc_dead(self):
        world = WorldState(me=Actor(1, x=0, y=0, z=0))
        mob = Actor(500, npc_id=1_027_032, x=10, y=0, z=0, is_npc=True, is_attackable=True)
        world.npcs[mob.object_id] = mob
        world.apply_status(500, 10, 220)
        world.apply_status(500, 9, 0)
        self.assertTrue(mob.is_dead)


if __name__ == "__main__":
    unittest.main()


class GatekeeperWalkFallbackTests(unittest.IsolatedAsyncioTestCase):
    async def _take(self, dist):
        from types import SimpleNamespace
        from unittest.mock import AsyncMock, patch

        from l2bot.ai import learner

        world = WorldState(me=Actor(1, x=-80752 - dist, y=149776, z=-3044))
        client = SimpleNamespace(world=world)
        gk = SimpleNamespace(x=-80752, y=149776, z=-3044, npc_id=30320)
        route = SimpleNamespace(gatekeeper=gk, dest=SimpleNamespace())
        with patch("l2bot.ai.learner._walk_to", AsyncMock(return_value=False)), \
                patch("l2bot.ai.learner._wait_visible", AsyncMock(return_value=None)):
            return await learner._take_gatekeeper(client, route, lambda: False)

    async def test_blocked_walk_near_visible_gatekeeper_continues(self):
        # живой прогон Q409: геодата остановила в 197 от точки GK Глудина
        ok, note = await self._take(197)
        self.assertEqual(note, "Не вижу gatekeeper.")

    async def test_blocked_walk_far_from_gatekeeper_fails(self):
        ok, note = await self._take(2000)
        self.assertFalse(ok)
        self.assertEqual(note, "Не дошёл до gatekeeper.")


class OpenNpcHtmlTests(unittest.IsolatedAsyncioTestCase):
    async def test_second_click_opens_page(self):
        from l2bot.ai.approach import open_npc_html
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        client = FakeClient(make_world())
        npc = client.spawn(5, 30153, 10, 0, 0, attackable=False)
        clicks = []

        def on_action(oid):
            clicks.append(oid)
            if len(clicks) == 2:
                client.page(oid, '<a action="bypass -h npc_5_DepositP">Deposit</a>')

        client.on_action = on_action
        html = await open_npc_html(client, npc.object_id, first_timeout=0.05, retry_timeout=0.05)
        self.assertIn("DepositP", html or "")
        self.assertEqual(len(clicks), 2)

    async def test_selected_npc_answers_first_click_and_attempts_limit(self):
        from l2bot.ai.approach import open_npc_html
        from sim.fake_client import FakeClient
        from sim.world_factory import make_world

        client = FakeClient(make_world())
        npc = client.spawn(6, 30080, 10, 0, 0, attackable=False)
        clicks = []
        client.on_action = lambda oid: (clicks.append(oid), client.page(oid, "<html>hi</html>"))
        self.assertEqual(await open_npc_html(client, npc.object_id, first_timeout=0.05), "<html>hi</html>")
        self.assertEqual(len(clicks), 1)

        clicks.clear()
        client.on_action = lambda oid: clicks.append(oid)
        self.assertFalse(await open_npc_html(client, npc.object_id, first_timeout=0.01, retry_timeout=0.01, attempts=3))
        self.assertEqual(len(clicks), 3)

    async def test_all_npc_dialogs_use_two_click_helper(self):
        import inspect
        import l2bot.ai.learner as learner
        import l2bot.ai.quester as quester
        import l2bot.ai.shopper as shopper
        import l2bot.ai.warehouse as warehouse
        for mod in (learner, quester, shopper, warehouse):
            src = inspect.getsource(mod)
            self.assertIn("open_npc_html(", src, mod.__name__)
            self.assertNotIn("client.action(npc.object_id)", src, mod.__name__)
