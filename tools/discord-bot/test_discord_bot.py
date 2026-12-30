import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch
from uuid import uuid4

from discord import app_commands

from bot import L2DexBot, Settings, ranking_text, status_text
from events import DeliveryState, deliver, read_event


def make_event(folder, kind, **extra):
    identifier = str(uuid4())
    path = folder / (identifier + ".json")
    path.write_text(json.dumps({"id": identifier, "type": kind, "at": "2026-12-31T12:00:00Z", **extra}))
    return path


class EventsTest(unittest.IsolatedAsyncioTestCase):
    async def test_restart_deduplicated_after_restart(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            make_event(folder, "restart", component="game")
            make_event(folder, "restart", component="unknown")
            make_event(folder, "account_created")
            state_path = folder / "state.sqlite3"
            send = AsyncMock()
            self.assertEqual(await deliver(folder, "restart", DeliveryState(state_path), send), 1)
            self.assertEqual(await deliver(folder, "restart", DeliveryState(state_path), send), 0)
            self.assertEqual(send.await_count, 1)
            self.assertIn("Игровой сервер", send.call_args.args[0])

    async def test_retry_on_delivery_failure_and_notifications_have_no_personal_data(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            state = DeliveryState(folder / "state.sqlite3")
            event = make_event(folder, "account_created", login="private", email="fixture@example.org")
            send = AsyncMock(side_effect=[OSError("fixture"), None])
            with self.assertRaises(OSError):
                await deliver(folder, "account_created", state, send)
            self.assertFalse(state.delivered(event.stem))
            self.assertEqual(await deliver(folder, "account_created", state, send), 1)
            self.assertNotIn("private", send.call_args.args[0])
            self.assertNotIn("@", send.call_args.args[0])
            self.assertTrue(state.delivered(event.stem))
            event.write_bytes(b"x" * 4097)
            self.assertIsNone(read_event(event, "account_created"))

    def test_account_events_disabled_by_default(self):
        variables = {
            "L2DEX_SITE_URL": "https://l2dex.example.org", "DISCORD_GUILD_ID": "11", "DISCORD_STATUS_CHANNEL": "12",
            "L2DEX_ACCOUNT_EVENTS": "fixture"
        }
        with patch.dict(os.environ, variables, clear=True):
            self.assertIsNone(Settings.load().account_events)
            os.environ["L2DEX_ANNOUNCE_ACCOUNTS"] = "1"
            self.assertEqual(Settings.load().account_events, Path("fixture"))


class DiscordTest(unittest.IsolatedAsyncioTestCase):
    async def test_commands_and_single_status_message(self):
        with tempfile.TemporaryDirectory() as temp:
            settings = Settings("https://l2dex.example.org", 11, 12, 13, None, None, Path(temp) / "state")
            bot = L2DexBot(settings)
            try:
                with (
                    patch.object(bot.tree, "sync", new=AsyncMock()),
                    patch.object(bot.publish_status, "start"),
                    patch.object(bot.publish_events, "start"),
                ):
                    await bot.setup_hook()
                top = bot.tree.get_commands(guild=SimpleNamespace(id=settings.guild))[0]
                self.assertEqual(top.name, "top")
                self.assertEqual(len(top.parameters[0].choices), 6)
                bot.site.get = AsyncMock(return_value=[{"name": "@everyone", "value": 5, "detail": "11"}])
                interaction = SimpleNamespace(response=SimpleNamespace(defer=AsyncMock()),
                                              followup=SimpleNamespace(send=AsyncMock()))
                await top.callback(interaction, app_commands.Choice(name="PvP", value="pvp"))
                self.assertIn("5 PvP", interaction.followup.send.call_args.args[0])
                self.assertNotIn("@everyone", interaction.followup.send.call_args.args[0])

                message = SimpleNamespace(id=101, edit=AsyncMock())
                bot.channel = SimpleNamespace(send=AsyncMock(return_value=message),
                                              get_partial_message=Mock(return_value=message))
                bot.site.get.return_value = {"login": True, "game": True, "online": 23}
                await bot.publish_status.coro(bot)
                await bot.publish_status.coro(bot)
                bot.site.get.return_value["online"] = 28
                await bot.publish_status.coro(bot)
                self.assertEqual(bot.channel.send.await_count, 1)
                self.assertEqual(bot.state.status_message(12), 101)
                self.assertIn("28", message.edit.call_args.kwargs["content"])
            finally:
                await bot.close()

    def test_fallback_and_rank_format(self):
        self.assertIn("нет данных", status_text({"online": None}))
        self.assertIn("Пока нет записей", ranking_text("heroes", []))


if __name__ == "__main__":
    unittest.main()
