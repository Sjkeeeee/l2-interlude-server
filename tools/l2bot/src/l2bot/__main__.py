"""Точка входа: логин, выбор/создание персонажа, EnterWorld, фарм или компаньон."""

from __future__ import annotations

import argparse
import asyncio
import logging
import sys
from pathlib import Path

from l2bot.config.loader import load_config
from l2bot.logutil import setup_logging
from l2bot.protocol.game import GameClient
from l2bot.protocol.login import LoginBlocked, LoginClient
from l2bot.ai.hunter import Hunter
from l2bot.ai.combat import Combat
from l2bot.ai.companion import Companion
from l2bot.panel.server import start_panel
from l2bot.config.party_file import is_party_file
from l2bot.ai.party_run import run_party_file
from l2bot.ai.enter import ensure_character
from l2bot.presets.loader import apply_preset


async def login_with_retry(cfg, log, attempts: int = 3):
    """Вход с повтором при блоке IP фильтром aCis: паузу (5 мин без попыток) держит общий LOGIN_PACER."""
    for attempt in range(attempts):
        login = LoginClient(cfg.login_host, cfg.login_port, cfg.account, cfg.password, server=cfg.server)
        try:
            return await login.connect_and_play()
        except LoginBlocked:
            if attempt == attempts - 1:
                raise
            log.warning("login_retry", extra={"char": cfg.char_name, "attempt": attempt + 1})


async def run(
    config_path: str,
    *,
    mode: str,
    max_kills: int | None,
    max_seconds: float | None,
) -> int:
    cfg = load_config(config_path)
    setup_logging(cfg.log_level, cfg.log_file)
    log = logging.getLogger("l2bot")
    log.info(
        "start",
        extra={"config": config_path, "account": cfg.account, "char": cfg.char_name, "mode": mode},
    )

    if mode == "companion" and is_party_file(config_path):
        return await run_party_file(config_path, max_seconds=max_seconds)
    if cfg.party.preset:
        path = Path(config_path).resolve()
        apply_preset(cfg.party, cfg.hunt, cfg.party.preset, path, path.parent, path.parent.parent)

    panel = None
    game = None
    if mode == "companion":
        panel = await start_panel(cfg, config_path)
    session = await login_with_retry(cfg, log)
    game = GameClient(session, protocol=cfg.protocol, low_hp_percent=cfg.hunt.sit_hp_percent)
    from l2bot.geo.conv import configured_geomap
    game.terrain = configured_geomap()
    try:
        if panel is not None:
            panel.mark("connecting")
        await game.connect()
        try:
            await ensure_character(game, cfg)
        except Exception:
            log.exception("enter_failed", extra={"char": cfg.char_name})
            return 2
        if mode == "companion":
            companion = Companion(game, cfg.party, nlu=cfg.nlu, hunt=cfg.hunt, start_mode=cfg.start_mode)
            if panel is not None:
                panel.attach(companion)
            await companion.run(max_seconds=max_seconds)
        elif mode == "hunt":
            hunter = Hunter(game, cfg.hunt, combat=Combat(game, role=cfg.party.role, hunt=cfg.hunt), party=cfg.party)
            await hunter.run(max_kills=max_kills, max_seconds=max_seconds)
        return 0
    finally:
        if panel is not None:
            await panel.close()
        if game is not None:
            await game.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="L2 Interlude OOG-бот")
    parser.add_argument("-c", "--config", default="config/default.yaml")
    parser.add_argument(
        "--mode",
        choices=["hunt", "companion", "party", "idle"],
        default=None,
        help="hunt — соло-фарм; companion — один бот; party — несколько ботов; idle — только войти в мир",
    )
    parser.add_argument("--no-hunt", action="store_true", help="Только войти в мир (устарело, см. --mode idle)")
    parser.add_argument("--max-kills", type=int, default=None)
    parser.add_argument("--max-seconds", type=float, default=None)
    parser.add_argument("--party-processes", action="store_true", help="Отдельный локальный процесс на каждого бота пати")
    args = parser.parse_args(argv)
    path = Path(args.config)
    if not path.exists():
        print(f"Нет файла конфигурации: {path}", file=sys.stderr)
        return 2
    cfg = load_config(str(path))
    party_mode = args.mode == "party" or (args.mode is None and is_party_file(path))
    if args.party_processes and not party_mode:
        parser.error("--party-processes используется в режиме party")
    if party_mode:
        try:
            return asyncio.run(run_party_file(str(path), max_seconds=args.max_seconds, processes=args.party_processes))
        except KeyboardInterrupt:
            return 130
    if args.mode:
        mode = args.mode
    elif args.no_hunt:
        mode = "idle"
    elif cfg.party.enabled:
        mode = "companion"
    else:
        mode = "hunt"
    try:
        return asyncio.run(
            run(str(path), mode=mode, max_kills=args.max_kills, max_seconds=args.max_seconds)
        )
    except KeyboardInterrupt:
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
