import json
import logging
import os
from dataclasses import dataclass
from pathlib import Path
from time import monotonic
from urllib.parse import urlsplit

import aiohttp
import discord
from discord import app_commands
from discord.ext import tasks

from events import DeliveryState, deliver

LOGGER = logging.getLogger("l2dex.discord")
RANKS = {
    "level": ("Уровень", "ур."),
    "pvp": ("PvP", "PvP"),
    "pk": ("PK", "PK"),
    "clans": ("Кланы", "репутация"),
    "castles": ("Замки", "налог, %"),
    "heroes": ("Герои Олимпиады", "побед за периоды"),
}


@dataclass(frozen=True)
class Settings:
    site: str
    guild: int
    status_channel: int
    event_channel: int
    panel_events: Path | None
    account_events: Path | None
    state: Path

    @classmethod
    def load(cls):
        site = os.environ["L2DEX_SITE_URL"].rstrip("/")
        url = urlsplit(site)
        local = url.hostname in {"127.0.0.1", "::1"}
        if (not url.hostname or url.username is not None or url.query or url.fragment or url.path
                or not (url.scheme == "https" or (url.scheme == "http" and local))):
            raise ValueError("Укажите HTTPS-адрес сайта или локальный адрес стенда.")

        def number(key, default=None):
            value = os.environ.get(key) or default
            if value is None or not str(value).isdigit() or int(value) <= 0:
                raise ValueError(f"Укажите числовой ID в {key}.")
            return int(value)

        def path(key):
            value = os.environ.get(key, "")
            return Path(value) if value else None

        status_channel = number("DISCORD_STATUS_CHANNEL")
        return cls(site, number("DISCORD_GUILD_ID"), status_channel,
                   number("DISCORD_EVENT_CHANNEL", status_channel), path("L2DEX_PANEL_EVENTS"),
                   path("L2DEX_ACCOUNT_EVENTS") if os.environ.get("L2DEX_ANNOUNCE_ACCOUNTS") == "1" else None,
                   path("L2DEX_BOT_STATE") or Path("runtime/discord-state.sqlite3"))


class SiteClient:
    def __init__(self, base: str, session: aiohttp.ClientSession):
        self.base = base
        self.session = session

    async def get(self, path, params=None):
        async with self.session.get(self.base + path, params=params, allow_redirects=False) as response:
            if response.status != 200:
                raise ValueError("Сайт вернул ошибку.")
            size = 0
            chunks = []
            async for chunk in response.content.iter_chunked(8192):
                size += len(chunk)
                if size > 256 * 1024:
                    raise ValueError("Ответ сайта слишком большой.")
                chunks.append(chunk)
            return json.loads(b"".join(chunks))


def status_text(data: dict) -> str:
    def state(key):
        value = data.get(key)
        if value is True:
            return "доступен"
        if value is False:
            return "недоступен"
        return "нет данных"

    online = data.get("online")
    return (
        "**L2Dex · Interlude x1**\n"
        f"Сервер входа — {state('login')}\n"
        f"Игровой мир — {state('game')}\n"
        f"Игроков онлайн — {online if type(online) is int and online >= 0 else 'нет данных'}"
    )


def ranking_text(kind: str, rows: list) -> str:
    title, suffix = RANKS[kind]
    lines = [f"**{title} · L2Dex**"]
    for row in rows[:10]:
        if not isinstance(row, dict) or not isinstance(row.get("name"), str) or type(row.get("value")) is not int:
            raise ValueError("Неверная запись рейтинга.")
        name = safe_display(row["name"])
        detail = safe_display(str(row.get("detail") or "")) if kind in {"castles", "heroes"} else ""
        detail = f" · {detail}" if detail else ""
        lines.append(f"{len(lines)}. {name} — {row['value']} {suffix}{detail}")
    return "\n".join(lines if len(lines) > 1 else lines + ["Пока нет записей."])


def safe_display(text):
    return discord.utils.escape_mentions(discord.utils.escape_markdown(" ".join(text.split())[:35]))


class L2DexBot(discord.Client):
    def __init__(self, settings: Settings):
        super().__init__(intents=discord.Intents.none(), allowed_mentions=discord.AllowedMentions.none())
        self.settings = settings
        self.channel = self.get_partial_messageable(settings.status_channel, guild_id=settings.guild)
        self.notifications = self.get_partial_messageable(settings.event_channel, guild_id=settings.guild)
        self.state = DeliveryState(settings.state)
        self.tree = app_commands.CommandTree(self)
        self.last_status = None
        self.status_updated_at = 0.0
        self.session = None

    async def setup_hook(self):
        self.session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8))
        self.site = SiteClient(self.settings.site, self.session)
        guild = discord.Object(id=self.settings.guild)

        @self.tree.command(name="top", description="Показать рейтинг L2Dex", guild=guild)
        @app_commands.describe(рейтинг="Выберите список игроков или кланов")
        @app_commands.choices(рейтинг=[app_commands.Choice(name=label, value=key) for key, (label, _) in RANKS.items()])
        @app_commands.checks.cooldown(2, 15, key=lambda interaction: interaction.user.id)
        async def top(interaction: discord.Interaction, рейтинг: app_commands.Choice[str]):
            await interaction.response.defer(ephemeral=True, thinking=True)
            try:
                rows = await self.site.get("/api/top", {"type": рейтинг.value})
                if not isinstance(rows, list):
                    raise ValueError("Неверный формат рейтинга.")
                text = ranking_text(рейтинг.value, rows)
            except (aiohttp.ClientError, TimeoutError, KeyError, ValueError):
                text = "Рейтинг временно недоступен."
            await interaction.followup.send(text, ephemeral=True)

        @top.error
        async def top_error(interaction: discord.Interaction, error: app_commands.AppCommandError):
            if isinstance(error, app_commands.CommandOnCooldown):
                await interaction.response.send_message("Повторите запрос через несколько секунд.", ephemeral=True)
            else:
                LOGGER.warning("Команда /top завершилась ошибкой типа %s.", type(error).__name__)

        await self.tree.sync(guild=guild)
        self.publish_status.start()
        self.publish_events.start()

    @tasks.loop(seconds=60, reconnect=True)
    async def publish_status(self):
        try:
            result = await self.site.get("/api/status")
        except (aiohttp.ClientError, TimeoutError, ValueError):
            result = {}
        text = status_text(result if isinstance(result, dict) else {})
        if text == self.last_status and monotonic() - self.status_updated_at < 600:
            return
        try:
            message_id = self.state.status_message(self.settings.status_channel)
            if message_id is not None:
                try:
                    await self.channel.get_partial_message(message_id).edit(content=text)
                except discord.NotFound:
                    message_id = None
            if message_id is None:
                message = await self.channel.send(text)
                self.state.store_status_message(self.settings.status_channel, message.id)
            self.last_status = text
            self.status_updated_at = monotonic()
        except discord.HTTPException as error:
            LOGGER.warning("Не удалось обновить статус в Discord (HTTP %s).", error.status)

    @tasks.loop(seconds=20, reconnect=True)
    async def publish_events(self):
        for directory, kind in ((self.settings.panel_events, "restart"), (self.settings.account_events, "account_created")):
            if directory is None:
                continue
            try:
                await deliver(directory, kind, self.state, self.announce)
            except discord.HTTPException as error:
                LOGGER.warning("Discord не подтвердил отправку события (HTTP %s).", error.status)
            except OSError:
                LOGGER.warning("Каталог событий временно недоступен.")

    async def announce(self, text, event_id):
        await self.notifications.send(text, nonce=event_id.replace("-", "")[:24])

    @publish_status.before_loop
    @publish_events.before_loop
    async def wait_until_gateway_ready(self):
        await self.wait_until_ready()

    async def close(self):
        self.publish_events.cancel()
        self.publish_status.cancel()
        if self.session is not None:
            await self.session.close()
        await super().close()


if __name__ == "__main__":
    token = os.environ.get("DISCORD_TOKEN", "").strip()
    if not token:
        raise SystemExit("Задайте DISCORD_TOKEN в окружении.")
    try:
        settings = Settings.load()
    except (KeyError, ValueError) as error:
        raise SystemExit(f"Проверьте настройки бота. {error}") from None
    logging.basicConfig(level=logging.INFO)
    L2DexBot(settings).run(token)
