"""Вход в мир: выбор персонажа или CharacterCreate (режим fresh)."""

from __future__ import annotations

import logging

from l2bot.config.loader import BotConfig
from l2bot.protocol.game import GameClient
from l2bot.protocol.login import LoginClient

LOGGER = logging.getLogger("l2bot")


async def connect_and_enter(cfg: BotConfig) -> GameClient:
    login = LoginClient(cfg.login_host, cfg.login_port, cfg.account, cfg.password, server=cfg.server)
    session = await login.connect_and_play()
    game = GameClient(session, protocol=cfg.protocol, low_hp_percent=cfg.hunt.sit_hp_percent)
    from l2bot.geo.conv import configured_geomap
    game.terrain = configured_geomap()
    try:
        await game.connect()
        await ensure_character(game, cfg)
        return game
    except BaseException:
        await game.close()
        raise


async def ensure_character(game: GameClient, cfg: BotConfig) -> None:
    """Выбрать существующего персонажа или создать его обычным CharacterCreate.

    SQL-подготовка уровня/скиллов/телепорта сюда не входит — только start_mode=test
    в скриптах prepare_*.py.
    """
    if not cfg.char_name.strip():
        raise ValueError("Укажите имя персонажа в локальном конфиге")
    chars = await game.wait_char_list()
    slot = next((c.slot for c in chars if c.name.lower() == cfg.char_name.lower()), None)
    if slot is None:
        LOGGER.info(
            "creating_character",
            extra={"char": cfg.char_name, "race": cfg.race, "class_id": cfg.class_id, "start_mode": cfg.start_mode},
        )
        ok = await game.create_character(
            cfg.char_name, cfg.race, cfg.sex, cfg.class_id, cfg.hair_style, cfg.hair_color, cfg.face
        )
        if not ok:
            raise RuntimeError(f"Не удалось создать персонажа {cfg.char_name}: {game.world.char_create_fail}")
        chars = await game.wait_char_list()
        slot = next((c.slot for c in chars if c.name.lower() == cfg.char_name.lower()), None)
        if slot is None:
            raise RuntimeError(f"Персонаж {cfg.char_name} не появился в списке после создания")
    await game.select_and_enter(slot)
