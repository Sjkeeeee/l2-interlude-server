import asyncio
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import AsyncMock, Mock, patch

import l2bot.protocol.login as login
from l2bot.protocol import opcodes as op
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.transport import frame


class LoginResponseTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.pacer = login._LoginPacer(str(Path(self.tmp.name) / "pacing.json"))
        self.reader = asyncio.StreamReader()
        self.writer = Mock(wait_closed=AsyncMock())
        self.open_connection = AsyncMock(return_value=(self.reader, self.writer))
        self.client = login.LoginClient("127.0.0.1", 2106, "synthetic", "synthetic")
        self.enterContext(patch.object(login, "LOGIN_PACER", self.pacer))
        self.enterContext(patch.object(login, "LOGIN_RESPONSE_TIMEOUT", 0.02))
        self.enterContext(patch.object(login.asyncio, "open_connection", self.open_connection))
        self.enterContext(patch.object(self.client, "_parse_init", return_value=(17, b"modulus", b"key")))
        self.enterContext(patch.object(self.client, "_send", new_callable=AsyncMock))
        self.enterContext(patch.object(login, "decrypt_login", side_effect=lambda key, data: data))
        self.enterContext(patch.object(login, "encrypt_credentials", return_value=bytes(128)))

    def feed(self, *packets):
        self.reader.feed_data(b"".join(frame(packet) for packet in packets))

    def assert_closed_without_block(self):
        self.open_connection.assert_awaited_once()
        self.writer.close.assert_called_once()
        self.writer.wait_closed.assert_awaited_once()
        self.assertIsNone(self.client._writer)
        self.assertFalse(Path(self.pacer.path + ".lock").exists())
        self.assertEqual(self.pacer.blocked_until, 0.0)

    async def test_init_timeout_is_not_a_server_block(self):
        with self.assertRaisesRegex(login.LoginResponseTimeout, "Init"):
            await self.client.connect_and_play()
        self.assert_closed_without_block()

    async def test_gg_timeout_is_labelled_and_connection_is_closed(self):
        self.feed(b"init fixture")
        with self.assertRaisesRegex(login.LoginResponseTimeout, "GGAuth"):
            await self.client.connect_and_play()
        self.client._send.assert_awaited_once()
        self.assert_closed_without_block()

    async def test_auth_timeout_is_labelled(self):
        self.feed(b"init fixture", bytes([op.S_GG_AUTH]))
        with self.assertRaisesRegex(login.LoginResponseTimeout, "LoginOk"):
            await self.client.connect_and_play()
        self.assert_closed_without_block()

    async def test_explicit_login_denial_is_not_changed_to_timeout(self):
        denial = PacketWriter().c(op.S_LOGIN_FAIL).d(3).to_bytes()
        self.feed(b"init fixture", bytes([op.S_GG_AUTH]), denial)
        with self.assertRaisesRegex(ConnectionError, "login failed, reason=3"):
            await self.client.connect_and_play()
        self.assert_closed_without_block()

    async def test_cancel_before_init_closes_writer_without_clearing_cancel(self):
        waiting = asyncio.Event()

        async def stall(_reader):
            waiting.set()
            await asyncio.Future()

        with patch.object(login, "read_packet", stall):
            task = asyncio.create_task(self.client.connect_and_play())
            try:
                await asyncio.wait_for(waiting.wait(), 1)
            finally:
                task.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await task
        self.assert_closed_without_block()
