"""Normal sit/stand timing for the localhost Mobius QA client."""

import unittest
from unittest.mock import AsyncMock, patch

from l2bot.protocol.game import GameClient, _MOBIUS_WAIT_ANIMATION
from l2bot.protocol.login import LoginSession


def client_for(profile):
    return GameClient(LoginSession("", 0, 0, 0, 0, "127.0.0.1", 7777, 1, profile))


class RestAnimationTest(unittest.IsolatedAsyncioTestCase):
    async def test_mobius_early_stand_waits_for_both_animations(self):
        client = client_for("mobius")
        client._send = AsyncMock()
        now = 100.0
        delays = []

        async def mocked_sleep(delay):
            nonlocal now
            self.assertTrue(client.world.sitting)
            delays.append(delay)
            now += delay

        with patch("l2bot.protocol.game.time.monotonic", lambda: now), patch(
            "l2bot.protocol.game.asyncio.sleep", mocked_sleep
        ):
            await client.sit()
            now += 1.0
            await client.stand()

        self.assertAlmostEqual(delays[0], _MOBIUS_WAIT_ANIMATION - 1.0)
        self.assertAlmostEqual(delays[1], _MOBIUS_WAIT_ANIMATION)
        self.assertFalse(client.world.sitting)
        self.assertIsNone(client._mobius_sitting_at)
        self.assertEqual(len(client._send.await_args_list), 2)
        self.assertEqual(client._send.await_args_list[0].args[0][1:], b"\0\0\0\0")
        self.assertEqual(client._send.await_args_list[1].args[0][1:], b"\1\0\0\0")

    async def test_acis_keeps_unpaused_sit_and_stand(self):
        client = client_for("acis")
        client._send = AsyncMock()
        with patch("l2bot.protocol.game.asyncio.sleep", new_callable=AsyncMock) as sleep:
            await client.sit()
            await client.stand()
        sleep.assert_not_awaited()
        self.assertFalse(client.world.sitting)

    async def test_mobius_stand_without_our_sit_has_no_animation_wait(self):
        client = client_for("mobius")
        client._send = AsyncMock()
        with patch("l2bot.protocol.game.asyncio.sleep", new_callable=AsyncMock) as sleep:
            await client.stand()
        sleep.assert_not_awaited()
        self.assertFalse(client.world.sitting)
