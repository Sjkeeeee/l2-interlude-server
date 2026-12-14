"""Запуск одного или нескольких компаньонов в одном процессе."""

from __future__ import annotations

import asyncio
import logging
import multiprocessing
import time
from pathlib import Path

from l2bot.ai.companion import Companion, PartyConnectionLost
from l2bot.ai.coordinator import Coordinator
from l2bot.ai.party_ipc import PartyIpc
from l2bot.config.party_file import PartySetup, load_party_setup
from l2bot.panel.server import PanelServer, start_panel
from l2bot.protocol.game import GameClient
from l2bot.ai.enter import ensure_character
from l2bot.protocol.login import LoginBlocked, LoginClient
from l2bot.logutil import setup_logging

LOGGER = logging.getLogger("l2bot.party")


async def _publish_party_state(coordinator: Coordinator, companion: Companion) -> None:
    while True:
        coordinator.publish(companion)
        await asyncio.sleep(0.5)


async def _run_one(
    entry,
    *,
    coordinator: Coordinator,
    panel: PanelServer | None,
    max_seconds: float | None,
    delay: float = 0.0,
) -> int:
    if delay:
        await asyncio.sleep(delay)
    deadline = time.monotonic() + max_seconds if max_seconds is not None else None
    attempt = 0
    while True:
        remaining = None if deadline is None else deadline - time.monotonic()
        if remaining is not None and remaining <= 0:
            return 0
        try:
            return await _run_session(entry, coordinator=coordinator, panel=panel, max_seconds=remaining)
        except OSError as error:
            blocked = isinstance(error, LoginBlocked)
            if attempt == 2 or (attempt == 0 and not isinstance(error, (PartyConnectionLost, LoginBlocked))):
                raise
            # при блоке IP ждать будет общий LOGIN_PACER (5 мин без попыток)
            wait = 0.0 if blocked else 2.0 ** (attempt + 1)
            if deadline is not None:
                wait = min(wait, max(0.0, deadline - time.monotonic()))
            LOGGER.info("party_retry", extra={"char": entry.cfg.char_name, "delay": wait})
            await asyncio.sleep(wait)
            attempt += 1


async def _run_session(
    entry, *, coordinator: Coordinator, panel: PanelServer | None, max_seconds: float | None,
) -> int:
    cfg = entry.cfg
    login = LoginClient(cfg.login_host, cfg.login_port, cfg.account, cfg.password, server=cfg.server)
    session = await login.connect_and_play()
    game = GameClient(session, protocol=cfg.protocol, low_hp_percent=cfg.hunt.sit_hp_percent)
    from l2bot.geo.conv import configured_geomap
    game.terrain = configured_geomap()
    companion = None
    publisher = None
    try:
        if panel is not None:
            panel.mark("connecting")
        await game.connect()
        await ensure_character(game, cfg)
        companion = Companion(game, cfg.party, nlu=cfg.nlu, hunt=cfg.hunt, start_mode=cfg.start_mode)
        companion.char_name = game.world.me.name or cfg.char_name
        coordinator.register(companion)
        if coordinator.ipc is not None:
            publisher = asyncio.create_task(_publish_party_state(coordinator, companion), name="party-state")
        if panel is not None:
            panel.attach(companion, config_path=entry.config_path, name=companion.char_name)
        LOGGER.info("bot_entered", extra={"char": companion.char_name, "role": entry.role})
        await companion.run(max_seconds=max_seconds)
        return 0
    finally:
        try:
            if publisher is not None:
                publisher.cancel()
                await asyncio.gather(publisher, return_exceptions=True)
            if companion is not None:
                coordinator.unregister(companion.char_name, expected=companion)
                if panel is not None:
                    panel.detach(companion.char_name, companion)
        finally:
            await game.close()


async def run_party_setup(setup: PartySetup, *, max_seconds: float | None = None) -> int:
    coordinator = Coordinator(setup)
    panel: PanelServer | None = None
    # панель из общего party.yaml; BotConfig нужен start_panel
    if setup.panel.enabled and setup.bots:
        host_cfg = setup.bots[0].cfg
        host_cfg.panel = setup.panel
        panel = await start_panel(host_cfg, setup.path)
        if panel is not None:
            panel.attach_coordinator(coordinator)
    tasks = []
    for i, entry in enumerate(setup.bots):
        tasks.append(asyncio.create_task(
            _run_one(entry, coordinator=coordinator, panel=panel, max_seconds=max_seconds, delay=i * 1.2)
        ))
    try:
        results = await asyncio.gather(*tasks, return_exceptions=True)
    finally:
        if panel is not None:
            await panel.close()
    codes = []
    for r in results:
        if isinstance(r, Exception):
            LOGGER.exception("bot_failed", exc_info=r)
            codes.append(1)
        else:
            codes.append(int(r or 0))
    return 0 if all(c == 0 for c in codes) else 1


def _party_worker(setup: PartySetup, ipc: PartyIpc, index: int, max_seconds: float | None) -> None:
    log_path = Path(setup.log_file)
    setup_logging(setup.log_level, str(log_path.with_name(f"{log_path.stem}-{index + 1}{log_path.suffix}")))
    coordinator = Coordinator(setup, ipc=ipc)
    result = asyncio.run(_run_one(
        setup.bots[index], coordinator=coordinator, panel=None, max_seconds=max_seconds, delay=index * 1.2,
    ))
    raise SystemExit(result)


async def run_party_processes(setup: PartySetup, *, max_seconds: float | None = None) -> int:
    context = multiprocessing.get_context("spawn")
    with context.Manager() as manager:
        ipc = PartyIpc(manager)
        active = []
        try:
            for index in range(len(setup.bots)):
                process = context.Process(
                    target=_party_worker, args=(setup, ipc, index, max_seconds), name=f"l2bot-party-{index + 1}",
                )
                process.start()
                active.append(process)
            while any(process.is_alive() for process in active):
                await asyncio.sleep(0.25)
            return int(any(process.exitcode for process in active))
        finally:
            for process in active:
                if process.is_alive():
                    process.terminate()
            for process in active:
                process.join()
                process.close()


async def run_party_file(path: str | Path, *, max_seconds: float | None = None, processes: bool = False) -> int:
    setup = load_party_setup(path)
    if not processes:
        # Живой баг: в режиме одного процесса пати не писала ни лог, ни консоль.
        setup_logging(setup.log_level, setup.log_file)
    if processes:
        return await run_party_processes(setup, max_seconds=max_seconds)
    return await run_party_setup(setup, max_seconds=max_seconds)
