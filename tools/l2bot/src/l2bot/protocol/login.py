"""Клиент логин-сервера Interlude: Init → AuthGameGuard → auth → server list → play."""

from __future__ import annotations

import asyncio
import json
import logging
import os
import tempfile
import time
from dataclasses import dataclass, field

from l2bot.protocol import opcodes as op
from l2bot.protocol.profiles import get_profile, require_loopback
from l2bot.protocol.buffer import PacketReader, PacketWriter
from l2bot.protocol.login_crypt import (
    STATIC_BLOWFISH_KEY,
    decrypt_init,
    decrypt_login,
    encrypt_login,
)
from l2bot.protocol.rsa_login import encrypt_credentials, unscramble_modulus
from l2bot.protocol.transport import frame, read_packet

LOGGER = logging.getLogger("l2bot.login")


@dataclass
class GameServerEntry:
    server_id: int
    ip: str
    port: int
    online: bool
    current: int
    maximum: int


@dataclass
class LoginSession:
    account: str
    login_ok1: int
    login_ok2: int
    play_ok1: int
    play_ok2: int
    game_host: str
    game_port: int
    server_id: int
    server: str = "acis"


# aCis login (IPv4Filter, работает всегда, независимо от EnableFloodProtection):
# три подключения с одного IP, каждое меньше чем через 1 с после предыдущего,
# блокируют IP. Блок снимается, только когда 5 минут не было ни одной попытки:
# каждая попытка во время блока продлевает его.
LOGIN_SPACING = 1.5
LOGIN_BLOCK_WAIT = 305.0
LOGIN_RESPONSE_TIMEOUT = 15.0


class LoginBlocked(ConnectionError):
    """Login-сервер принял TCP и сразу закрыл его без Init (фильтр флуда по IP)."""


class LoginResponseTimeout(TimeoutError):
    """Login-сервер не прислал полный ответ до истечения тайм-аута."""


class _LoginAttemptLock(asyncio.Lock):
    def __init__(self, pacer: _LoginPacer) -> None:
        super().__init__()
        self.pacer = pacer

    def release(self) -> None:
        try:
            if self.locked():
                self.pacer._release_slot()
        finally:
            super().release()


class _LoginPacer:
    """Интервал между подключениями к login-серверу, общий для всех ботов на этом ПК.

    Внутри процесса — asyncio.Lock; между процессами (несколько start-*.bat сразу) —
    маленький файл состояния во временной папке с lock-файлом рядом.
    Время — настенное (time.time), чтобы его понимали все процессы.
    """

    LOCK_STALE = 10.0

    def __init__(self, path: str | None = None) -> None:
        self.lock: asyncio.Lock | None = None
        self.loop = None
        self.last = 0.0
        self.blocked_until = 0.0
        self.path = path or os.path.join(tempfile.gettempdir(), "l2bot-login-pacer.json")
        self._slot_file_locked = False

    def _lock(self) -> asyncio.Lock:
        loop = asyncio.get_running_loop()
        if self.lock is None or self.loop is not loop:
            self.lock = _LoginAttemptLock(self)
            self.loop = loop
        return self.lock

    # --- файл, общий для процессов ---
    def _file_lock(self) -> bool:
        lock_path = self.path + ".lock"
        try:
            fd = os.open(lock_path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
            os.close(fd)
            return True
        except FileExistsError:
            try:
                if time.time() - os.path.getmtime(lock_path) > self.LOCK_STALE:
                    os.remove(lock_path)
            except OSError:
                pass
            return False
        except OSError:
            return True  # нет доступа к временной папке — живём только внутри процесса

    def _file_unlock(self) -> None:
        try:
            os.remove(self.path + ".lock")
        except OSError:
            pass

    def _read(self) -> tuple[float, float]:
        try:
            with open(self.path, encoding="utf-8") as fh:
                data = json.load(fh)
            return float(data.get("last", 0.0)), float(data.get("blocked_until", 0.0))
        except (OSError, ValueError, TypeError, AttributeError):
            return 0.0, 0.0

    def _write(self) -> None:
        try:
            with open(self.path, "w", encoding="utf-8") as fh:
                json.dump({"last": self.last, "blocked_until": self.blocked_until}, fh)
        except OSError:
            pass

    async def _claim_slot(self) -> None:
        warned = False
        while True:
            while not self._file_lock():
                await asyncio.sleep(0.05)
            try:
                last, blocked = self._read()
                self.last = max(self.last, last)
                self.blocked_until = max(self.blocked_until, blocked)
                now = time.time()
                wait = max(self.last + LOGIN_SPACING - now, self.blocked_until - now, 0.0)
                if wait <= 0:
                    self.last = now
                    self._write()
                    self._slot_file_locked = True
                    return
            finally:
                if not self._slot_file_locked:
                    self._file_unlock()
            if wait > LOGIN_SPACING and not warned:
                LOGGER.warning("login_wait_block", extra={"seconds": int(wait)})
                warned = True
            await asyncio.sleep(min(wait, 5.0))

    def _release_slot(self) -> None:
        if not self._slot_file_locked:
            return
        try:
            # Интервал считается от завершения начального ответа сервера, включая задержку открытия TCP.
            self.last = max(self.last, time.time())
            self._write()
        finally:
            self._slot_file_locked = False
            self._file_unlock()

    async def acquire(self) -> asyncio.Lock:
        lock = self._lock()
        await lock.acquire()
        try:
            await self._claim_slot()
        except BaseException:
            lock.release()
            raise
        return lock

    def mark_blocked(self) -> None:
        self.blocked_until = time.time() + LOGIN_BLOCK_WAIT
        if self._slot_file_locked:
            self._write()
            return
        locked = False
        for _ in range(40):
            if self._file_lock():
                locked = True
                break
            time.sleep(0.05)
        try:
            _, blocked = self._read()
            self.blocked_until = max(self.blocked_until, blocked)
            self._write()
        finally:
            if locked:
                self._file_unlock()


LOGIN_PACER = _LoginPacer()


class LoginClient:
    def __init__(self, host: str, port: int, account: str, password: str, *, server: str = "acis") -> None:
        self.host = host
        self.port = port
        self.account = account.lower()
        self.password = password
        self.profile = get_profile(server)
        self.session_id = 0
        self.blowfish_key = STATIC_BLOWFISH_KEY
        self._reader: asyncio.StreamReader | None = None
        self._writer: asyncio.StreamWriter | None = None

    async def connect_and_play(self, preferred_id: int | None = None) -> LoginSession:
        self.host = require_loopback(self.host)
        if not self.account or not self.password:
            raise ValueError("Заполните локальные учётные данные в незакоммиченном конфиге")
        try:
            init = await self._connect_and_read_init()
            session_id, modulus, bf_key = self._parse_init(init)
            self.session_id = session_id
            self.blowfish_key = bf_key
            LOGGER.info("init_ok", extra={"session": session_id & 0xFFFFFFFF})

            # AuthGameGuard — штатный пакет логин-протокола aCis (opcode 0x07).
            # Сервер сверяет только sessionId; четыре DWORD — поле протокола, нули допустимы.
            await self._send(PacketWriter().c(op.C_AUTH_GAMEGUARD).d(session_id).d(0).d(0).d(0).d(0).to_bytes())
            gg = PacketReader(await self._recv("GGAuth"))
            if gg.c() != op.S_GG_AUTH:
                raise ConnectionError(f"expected GGAuth, got 0x{gg.data[0]:02x}")
            LOGGER.info("gg_auth_ok")

            block = encrypt_credentials(modulus, self.account, self.password)
            await self._send(self.profile.auth_login(block, session_id))
            auth = PacketReader(await self._recv("LoginOk"))
            opcode = auth.c()
            if opcode == op.S_LOGIN_FAIL:
                raise ConnectionError(f"login failed, reason={auth.d()}")
            if opcode == op.S_ACCOUNT_KICKED:
                raise ConnectionError(f"account kicked, reason={auth.d()}")
            if opcode != op.S_LOGIN_OK:
                raise ConnectionError(f"expected LoginOk, got 0x{opcode:02x}")
            login_ok1, login_ok2 = auth.du(), auth.du()
            LOGGER.info("login_ok", extra={"account": self.account})

            await self._send(self.profile.server_list(login_ok1, login_ok2))
            sl = PacketReader(await self._recv("ServerList"))
            if sl.c() != op.S_SERVER_LIST:
                raise ConnectionError("expected ServerList")
            servers = self._parse_server_list(sl)
            if not servers:
                raise ConnectionError("server list is empty")
            chosen = self._pick_server(servers, preferred_id)
            LOGGER.info(
                "server_chosen",
                extra={"server_id": chosen.server_id, "ip": chosen.ip, "port": chosen.port, "online": chosen.online},
            )

            await self._send(
                PacketWriter().c(op.C_REQUEST_SERVER_LOGIN).d(login_ok1).d(login_ok2).c(chosen.server_id).to_bytes()
            )
            play = PacketReader(await self._recv("PlayOk"))
            poc = play.c()
            if poc == op.S_PLAY_FAIL:
                raise ConnectionError(f"play failed, reason={play.d()}")
            if poc != op.S_PLAY_OK:
                raise ConnectionError(f"expected PlayOk, got 0x{poc:02x}")
            play_ok1, play_ok2 = play.du(), play.du()
            LOGGER.info("play_ok", extra={"server_id": chosen.server_id})
            return LoginSession(
                account=self.account,
                login_ok1=login_ok1,
                login_ok2=login_ok2,
                play_ok1=play_ok1,
                play_ok2=play_ok2,
                game_host=self.host,  # Только QA на том же ПК, без подключения к объявленному внешнему адресу.
                game_port=chosen.port,
                server_id=chosen.server_id,
                server=self.profile.name,
            )
        finally:
            await self.close()

    async def _connect_and_read_init(self) -> bytes:
        lock = await LOGIN_PACER.acquire()
        try:
            self._reader, self._writer = await asyncio.open_connection(self.host, self.port)
            LOGGER.info("connected", extra={"host": self.host, "port": self.port})
            try:
                return await self._read_response("Init")
            except asyncio.IncompleteReadError as exc:
                LOGIN_PACER.mark_blocked()
                LOGGER.warning("login_blocked", extra={"wait": int(LOGIN_BLOCK_WAIT)})
                raise LoginBlocked(
                    "Login-сервер сразу закрыл соединение: IP временно заблокирован фильтром флуда. "
                    f"Повтор через {int(LOGIN_BLOCK_WAIT)} с без попыток входа."
                ) from exc
        finally:
            lock.release()

    def _parse_init(self, cipher: bytes) -> tuple[int, bytes, bytes]:
        plain = decrypt_init(cipher)
        r = PacketReader(plain)
        if r.c() != op.S_INIT:
            raise ConnectionError("Init opcode mismatch after decrypt")
        session_id = r.du()
        protocol = r.du()
        scrambled = r.raw(128)
        r.raw(16)  # UNKNOWN_GG
        blowfish = r.raw(16)
        modulus = unscramble_modulus(scrambled)
        LOGGER.debug("init_parse", extra={"protocol": f"0x{protocol:08x}", "bf_key_len": len(blowfish)})
        return session_id, modulus, blowfish

    def _parse_server_list(self, r: PacketReader) -> list[GameServerEntry]:
        count = r.c()
        r.c()  # last server
        servers: list[GameServerEntry] = []
        for _ in range(count):
            sid = r.c()
            ip = ".".join(str(r.c()) for _ in range(4))
            port = r.d()
            r.c()  # age
            r.c()  # pvp
            current = r.h()
            maximum = r.h()
            online = r.c() == 1
            r.d()  # bits
            r.c()  # brackets
            servers.append(GameServerEntry(sid, ip, port, online, current, maximum))
        return servers

    @staticmethod
    def _pick_server(servers: list[GameServerEntry], preferred_id: int | None) -> GameServerEntry:
        if preferred_id is not None:
            for s in servers:
                if s.server_id == preferred_id:
                    return s
        for s in servers:
            if s.online:
                return s
        return servers[0]

    async def _send(self, payload: bytes) -> None:
        assert self._writer is not None
        self._writer.write(frame(encrypt_login(self.blowfish_key, payload)))
        await self._writer.drain()

    async def _read_response(self, stage: str) -> bytes:
        assert self._reader is not None
        try:
            async with asyncio.timeout(LOGIN_RESPONSE_TIMEOUT):
                return await read_packet(self._reader)
        except TimeoutError as exc:
            raise LoginResponseTimeout(
                f"login response timed out at {stage} ({LOGIN_RESPONSE_TIMEOUT:g} s)"
            ) from exc

    async def _recv(self, stage: str) -> bytes:
        return decrypt_login(self.blowfish_key, await self._read_response(stage))

    async def close(self) -> None:
        if self._writer is not None:
            self._writer.close()
            try:
                await self._writer.wait_closed()
            except Exception:
                pass
            self._writer = None
