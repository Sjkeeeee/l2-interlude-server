from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, Mock, patch

from l2bot.ai.quester import _recover_q409_between_steps


class Q409RecoveryTests(unittest.IsolatedAsyncioTestCase):
    def controller(self, *, aggro=False, reasons=("мало HP",)):
        world = SimpleNamespace(
            me=SimpleNamespace(is_dead=False, object_id=1),
            in_combat=Mock(side_effect=lambda *a, **k: False), hp_percent=lambda: 45, mp_percent=lambda: 55,
        )
        return SimpleNamespace(
            client=SimpleNamespace(world=world),
            combat=SimpleNamespace(aggressors=Mock(return_value=aggro), sleep=AsyncMock()),
            safety=SimpleNamespace(reason=Mock(side_effect=reasons)),
        )

    async def test_recovers_only_then_rechecks_safety(self):
        controller = self.controller(reasons=("",))
        with patch("l2bot.ai.quester._rest_before_travel", new_callable=AsyncMock) as rest:
            self.assertEqual(await _recover_q409_between_steps(controller, lambda: False), "")
            self.assertGreaterEqual(rest.await_count, 1)
            self.assertFalse(rest.await_args.args[1]())

    async def test_never_rests_while_under_threat_or_cancelled(self):
        for aggro, cancelled in ((True, False), (False, True)):
            with self.subTest(aggro=aggro, cancelled=cancelled):
                controller = self.controller(aggro=aggro)
                with patch("l2bot.ai.quester._rest_before_travel", new_callable=AsyncMock) as rest:
                    self.assertEqual(await _recover_q409_between_steps(controller, lambda: cancelled), "мало HP")
                    rest.assert_not_awaited()

    async def test_insufficient_health_after_rest_still_blocks_progress(self):
        controller = self.controller()
        with patch("l2bot.ai.quester._rest_before_travel", new_callable=AsyncMock):
            self.assertEqual(await _recover_q409_between_steps(controller, lambda: False), "мало HP")

    async def test_waits_upright_for_recent_combat_to_clear(self):
        controller = self.controller(reasons=("",))
        calls = iter((True,))
        controller.client.world.in_combat.side_effect = lambda *a, **k: next(calls, False)
        with patch("l2bot.ai.quester._rest_before_travel", new_callable=AsyncMock) as rest:
            self.assertEqual(await _recover_q409_between_steps(controller, lambda: False), "")
            controller.combat.sleep.assert_awaited_once_with(1.0)
            self.assertGreaterEqual(rest.await_count, 1)
