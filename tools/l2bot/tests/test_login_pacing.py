import asyncio
import os
import tempfile
import time
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import l2bot.protocol.login as login


class LoginPacingTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.saved = (login.LOGIN_SPACING, login.LOGIN_BLOCK_WAIT, login.LOGIN_PACER.path)
        self.tmp = tempfile.TemporaryDirectory()
        login.LOGIN_PACER.path = os.path.join(self.tmp.name, "pacer.json")
        login.LOGIN_PACER.last = 0.0
        login.LOGIN_PACER.blocked_until = 0.0
        self.accepted = []
        self.accepted_wall = []

        async def handle(reader, writer):
            self.accepted.append(time.monotonic())
            self.accepted_wall.append(time.time())
            writer.close()  # как IPv4Filter aCis: принял TCP и сразу закрыл без Init

        self.server = await asyncio.start_server(handle, "127.0.0.1", 0)
        self.port = self.server.sockets[0].getsockname()[1]

    async def asyncTearDown(self):
        login.LOGIN_SPACING, login.LOGIN_BLOCK_WAIT, login.LOGIN_PACER.path = self.saved
        self.tmp.cleanup()
        login.LOGIN_PACER.last = 0.0
        login.LOGIN_PACER.blocked_until = 0.0
        self.server.close()
        await self.server.wait_closed()

    async def test_closed_without_init_is_login_blocked_and_pauses_everyone(self):
        login.LOGIN_SPACING = 0.05
        login.LOGIN_BLOCK_WAIT = 0.4
        with self.assertRaises(login.LoginBlocked):
            await login.LoginClient("127.0.0.1", self.port, "a", "b").connect_and_play()
        retry_allowed_at = login.LOGIN_PACER.blocked_until
        with self.assertRaises(login.LoginBlocked):
            await login.LoginClient("127.0.0.1", self.port, "c", "d").connect_and_play()
        self.assertEqual(len(self.accepted_wall), 2)
        self.assertGreaterEqual(retry_allowed_at, self.accepted_wall[0] + login.LOGIN_BLOCK_WAIT)
        self.assertGreaterEqual(self.accepted_wall[1], retry_allowed_at)

    async def test_parallel_logins_are_spaced(self):
        login.LOGIN_SPACING = 0.2
        login.LOGIN_BLOCK_WAIT = 0.0

        async def one(i):
            try:
                await login.LoginClient("127.0.0.1", self.port, f"u{i}", "p").connect_and_play()
            except login.LoginBlocked:
                pass

        await asyncio.gather(*(one(i) for i in range(3)))
        gaps = [b - a for a, b in zip(self.accepted, self.accepted[1:])]
        self.assertEqual(len(self.accepted), 3)
        self.assertTrue(all(g >= 0.18 for g in gaps), gaps)

    async def test_delayed_tcp_open_does_not_compress_the_next_login_gap(self):
        login.LOGIN_SPACING = 0.2
        login.LOGIN_BLOCK_WAIT = 0.0
        open_connection = asyncio.open_connection
        attempts = 0

        async def delayed_connection(*args, **kwargs):
            nonlocal attempts
            attempts += 1
            if attempts == 1:
                await asyncio.sleep(0.12)
            return await open_connection(*args, **kwargs)

        async def one(i):
            with self.assertRaises(login.LoginBlocked):
                await login.LoginClient("127.0.0.1", self.port, f"u{i}", "p").connect_and_play()

        with patch.object(login.asyncio, "open_connection", delayed_connection):
            await asyncio.gather(*(one(i) for i in range(3)))
        gaps = [b - a for a, b in zip(self.accepted, self.accepted[1:])]
        self.assertEqual(len(self.accepted), 3)
        self.assertTrue(all(g >= 0.18 for g in gaps), gaps)

    async def test_separate_processes_share_spacing_and_block_via_file_live_flood(self):
        # Живой флуд-тест: 4 отдельных процесса сразу — IPv4Filter блокировал IP.
        login.LOGIN_SPACING = 0.2
        login.LOGIN_BLOCK_WAIT = 0.0
        other = login._LoginPacer(login.LOGIN_PACER.path)  # как второй процесс
        lock = await login.LOGIN_PACER.acquire()
        await asyncio.sleep(0.12)
        lock.release()
        next_login_at = login.LOGIN_PACER.last + login.LOGIN_SPACING
        lock = await other.acquire()
        try:
            self.assertGreaterEqual(other.last, next_login_at)
        finally:
            lock.release()

        login.LOGIN_BLOCK_WAIT = 0.4
        other.mark_blocked()
        lock = await login.LOGIN_PACER.acquire()
        try:
            self.assertEqual(login.LOGIN_PACER.blocked_until, other.blocked_until)
            self.assertGreaterEqual(login.LOGIN_PACER.last, other.blocked_until)
        finally:
            lock.release()

    async def test_cancelled_init_releases_shared_slot(self):
        login.LOGIN_SPACING = 0.05
        waiting = asyncio.Event()
        client = login.LoginClient("127.0.0.1", self.port, "a", "b")

        async def wait_for_init(reader):
            waiting.set()
            await asyncio.Future()

        with patch.object(login, "read_packet", wait_for_init):
            task = asyncio.create_task(client.connect_and_play())
            try:
                await asyncio.wait_for(waiting.wait(), 1.0)
                task.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await task
            finally:
                if not task.done():
                    task.cancel()
                await client.close()
        self.assertFalse(os.path.exists(login.LOGIN_PACER.path + ".lock"))
        other = login._LoginPacer(login.LOGIN_PACER.path)
        slot = await asyncio.wait_for(other.acquire(), 1.0)
        slot.release()

    async def test_single_bot_retries_after_block(self):
        import l2bot.__main__ as main
        session = object()
        calls = [login.LoginBlocked("blocked"), session]

        async def fake_connect(self, *a, **k):
            item = calls.pop(0)
            if isinstance(item, Exception):
                raise item
            return item

        cfg = SimpleNamespace(login_host="h", login_port=1, account="a", password="p", char_name="C", server="acis")
        with patch.object(login.LoginClient, "connect_and_play", fake_connect):
            got = await main.login_with_retry(cfg, main.logging.getLogger("t"))
        self.assertIs(got, session)


if __name__ == "__main__":
    unittest.main()
