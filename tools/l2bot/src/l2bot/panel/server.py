"""Встроенная веб-панель: stdlib asyncio HTTP + Server-Sent Events, без внешних зависимостей."""

from __future__ import annotations

import asyncio
import json
import logging
import mimetypes
import secrets
import time
import webbrowser
from collections import deque
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, unquote, urlparse

from l2bot.commands.address import understand_directed_configured
from l2bot.config.loader import BotConfig
from l2bot.panel.settings import apply_party_settings, patch_yaml_file
from l2bot.panel.snapshot import build_snapshot, dispatch_text

LOGGER = logging.getLogger("l2bot.panel")
STATIC_DIR = Path(__file__).resolve().parent / "static"
MAX_BODY = 64 * 1024
HEADER_LIMIT = 16 * 1024
SSE_INTERVAL = 0.45
LOG_KEEP = 80
CHAT_KEEP = 60
ALL_BOTS = {"", "all", "*", "все"}

CONTENT_TYPES = {
    ".html": "text/html; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".js": "application/javascript; charset=utf-8",
    ".ico": "image/x-icon",
    ".png": "image/png",
    ".svg": "image/svg+xml",
    ".json": "application/json; charset=utf-8",
}


class RingLogHandler(logging.Handler):
    def __init__(self, buffer: deque) -> None:
        super().__init__(level=logging.INFO)
        self.buffer = buffer
        self.setFormatter(logging.Formatter("%(message)s"))

    def emit(self, record: logging.LogRecord) -> None:
        try:
            msg = self.format(record)
        except Exception:
            return
        stamp = time.strftime("%H:%M:%S", time.localtime(record.created))
        name = record.name.replace("l2bot.", "")
        self.buffer.append({"ts": stamp, "level": record.levelname, "logger": name, "msg": msg})


class PanelServer:
    def __init__(self, cfg: BotConfig, config_path: str | Path) -> None:
        self.cfg = cfg
        self.config_path = Path(config_path)
        self.companion = None
        self.companions: dict[str, object] = {}
        self.config_paths: dict[str, Path] = {}
        self.coordinator = None
        self.status = "starting"
        self.logs: deque = deque(maxlen=LOG_KEEP)
        self.panel_chat: deque = deque(maxlen=CHAT_KEEP)
        self._clients: list[tuple[asyncio.StreamReader, asyncio.StreamWriter]] = []
        self._server: asyncio.AbstractServer | None = None
        self._broadcaster: asyncio.Task | None = None
        self._command_lock = asyncio.Lock()
        self._handler: RingLogHandler | None = None
        self._url = ""
        token = (cfg.panel.token or "").strip()
        host = (cfg.panel.host or "127.0.0.1").strip() or "127.0.0.1"
        if host in {"0.0.0.0", "::", "*"} and not token:
            token = secrets.token_urlsafe(16)
            LOGGER.warning("panel_token_generated", extra={"reason": "non-localhost bind"})
        self.host = host
        self.port = int(cfg.panel.port)
        self.token = token

    @property
    def url(self) -> str:
        return self._url

    def attach(self, companion, config_path: str | Path | None = None, name: str = "") -> None:
        label = name or getattr(companion, "char_name", "") or (
            companion.client.world.me.name if companion is not None else ""
        ) or "bot"
        previous = self.companions.get(label)
        self.companions[label] = companion
        if config_path is not None:
            self.config_paths[label] = Path(config_path)
        if self.companion is previous:
            self.companion = companion
        self.status = "online"

    def detach(self, name: str, companion) -> None:
        if self.companions.get(name) is not companion:
            return
        del self.companions[name]
        self.config_paths.pop(name, None)
        if self.companion is companion:
            self.companion = next(iter(self.companions.values()), None)
            if self.companion is None:
                self.status = "waiting"

    def attach_coordinator(self, coordinator) -> None:
        self.coordinator = coordinator

    def mark(self, status: str) -> None:
        self.status = status

    def snapshot(self) -> dict[str, Any]:
        chat = self._merged_chat()
        if self.companions:
            bots = []
            for name, comp in self.companions.items():
                role = ""
                if comp is not None:
                    role = getattr(comp.config, "role", "") or ""
                snap = build_snapshot(comp, logs=list(self.logs), panel_chat=chat, status=self.status)
                snap["id"] = name
                snap["role"] = role
                bots.append(snap)
            primary = bots[0]
            out = dict(primary)
            out["bots"] = bots
            out["leader"] = ""
            if self.companion is not None:
                out["leader"] = getattr(self.companion.config, "leader", "") or ""
            if self.coordinator is not None:
                out["leader"] = self.coordinator.leader or out["leader"]
            out["chat"] = chat
            out["log"] = list(self.logs)
            out["ok"] = True
            return out
        snap = build_snapshot(
            self.companion,
            logs=list(self.logs),
            panel_chat=chat,
            status=self.status,
        )
        snap["bots"] = [dict(snap)] if self.companion is not None else []
        return snap

    def _merged_chat(self) -> list[dict[str, Any]]:
        rows: list[dict[str, Any]] = []
        if self.coordinator is not None:
            rows.extend(self.coordinator.chat_lines())
        sources = list(self.companions.values()) or ([self.companion] if self.companion is not None else [])
        seen = {(r.get("name"), r.get("text")) for r in rows}
        for comp in sources:
            if comp is None:
                continue
            for line in comp.client.world.chat[-40:]:
                key = (line.name, line.text)
                if key in seen:
                    continue
                seen.add(key)
                rows.append({
                    "name": line.name,
                    "text": line.text,
                    "type": line.say_type,
                    "party": line.say_type == 3,
                    "local": False,
                })
        rows.extend(self.panel_chat)
        return rows[-CHAT_KEEP:]

    async def start(self) -> str:
        self._install_log_handler()
        self._server = await asyncio.start_server(self._on_client, self.host, self.port)
        sockets = self._server.sockets or []
        port = sockets[0].getsockname()[1] if sockets else self.port
        self.port = port
        display_host = "127.0.0.1" if self.host in {"0.0.0.0", "::", "*"} else self.host
        self._url = f"http://{display_host}:{port}/"
        if self.token:
            self._url += f"?token={self.token}"
        LOGGER.info("Панель управления: %s", self._url)
        print(f"Панель управления: {self._url}", flush=True)
        self._broadcaster = asyncio.create_task(self._broadcast_loop())
        if self.cfg.panel.open_browser:
            try:
                webbrowser.open(self._url)
            except Exception:
                LOGGER.debug("panel_browser_failed", exc_info=True)
        self.status = "waiting"
        return self._url

    async def close(self) -> None:
        if self._broadcaster is not None:
            self._broadcaster.cancel()
            try:
                await self._broadcaster
            except (asyncio.CancelledError, Exception):
                pass
            self._broadcaster = None
        for _, writer in list(self._clients):
            try:
                writer.close()
            except Exception:
                pass
        self._clients.clear()
        if self._server is not None:
            self._server.close()
            try:
                await self._server.wait_closed()
            except Exception:
                pass
            self._server = None
        self._remove_log_handler()

    def _install_log_handler(self) -> None:
        if self._handler is not None:
            return
        self._handler = RingLogHandler(self.logs)
        logging.getLogger("l2bot").addHandler(self._handler)

    def _remove_log_handler(self) -> None:
        if self._handler is None:
            return
        logging.getLogger("l2bot").removeHandler(self._handler)
        self._handler = None

    async def _broadcast_loop(self) -> None:
        try:
            while True:
                await asyncio.sleep(SSE_INTERVAL)
                if not self._clients:
                    continue
                payload = self._sse_frame(self.snapshot())
                stale: list[tuple] = []
                for pair in list(self._clients):
                    writer = pair[1]
                    try:
                        writer.write(payload)
                        await writer.drain()
                    except Exception:
                        stale.append(pair)
                for pair in stale:
                    self._drop_client(pair)
        except asyncio.CancelledError:
            return

    def _sse_frame(self, data: dict[str, Any]) -> bytes:
        body = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
        return f"data: {body}\n\n".encode("utf-8")

    def _drop_client(self, pair: tuple) -> None:
        if pair in self._clients:
            self._clients.remove(pair)
        try:
            pair[1].close()
        except Exception:
            pass

    async def _on_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        sse = False
        try:
            req = await _read_request(reader)
            if req is None:
                _write_response(writer, 400, "text/plain; charset=utf-8", b"Bad Request")
                return
            peer = writer.get_extra_info("peername")
            if not self._authorized(req, peer):
                _write_response(writer, 401, "application/json; charset=utf-8",
                                json.dumps({"ok": False, "error": "Нужен токен панели"}, ensure_ascii=False).encode())
                return
            method, path, query, headers, body = req
            if method == "OPTIONS":
                _write_response(writer, 204, "text/plain; charset=utf-8", b"", extra={
                    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
                    "Access-Control-Allow-Headers": "Content-Type, X-Panel-Token",
                })
                return
            if path in {"/", "/index.html"}:
                await self._serve_static(writer, "index.html")
                return
            if path.startswith("/static/"):
                await self._serve_static(writer, path[len("/static/"):])
                return
            # css/js also served from root for simpler HTML
            if path in {"/panel.css", "/panel.js"}:
                await self._serve_static(writer, path.lstrip("/"))
                return
            if path == "/api/state" and method == "GET":
                raw = json.dumps(self.snapshot(), ensure_ascii=False).encode("utf-8")
                _write_response(writer, 200, "application/json; charset=utf-8", raw,
                                extra={"Cache-Control": "no-store"})
                return
            if path == "/api/events" and method == "GET":
                sse = True
                await self._serve_sse(reader, writer)
                return
            if path == "/api/command" and method == "POST":
                async with self._command_lock:
                    await self._handle_command(writer, body)
                return
            if path == "/api/settings" and method == "POST":
                await self._handle_settings(writer, body)
                return
            _write_response(writer, 404, "application/json; charset=utf-8",
                            b'{"ok":false,"error":"not found"}')
        except Exception:
            LOGGER.exception("panel_request_failed")
            try:
                if not sse:
                    _write_response(writer, 500, "application/json; charset=utf-8",
                                    b'{"ok":false,"error":"internal"}')
            except Exception:
                pass
        finally:
            if not sse:
                try:
                    writer.close()
                    await writer.wait_closed()
                except Exception:
                    pass

    def _authorized(self, req, peer) -> bool:
        if not self.token:
            # без токена разрешаем только loopback
            return _is_loopback(peer)
        _, _, query, headers, _ = req
        got = (
            (query.get("token") or [""])[0]
            or headers.get("x-panel-token", "")
            or _cookie_token(headers.get("cookie", ""))
        ).strip()
        return secrets.compare_digest(got, self.token) if got else False

    async def _serve_static(self, writer: asyncio.StreamWriter, rel: str) -> None:
        name = unquote(rel).lstrip("/").replace("\\", "/")
        if not name or ".." in name.split("/"):
            _write_response(writer, 404, "text/plain; charset=utf-8", b"not found")
            return
        target = (STATIC_DIR / name).resolve()
        try:
            target.relative_to(STATIC_DIR.resolve())
        except ValueError:
            _write_response(writer, 404, "text/plain; charset=utf-8", b"not found")
            return
        if not target.is_file():
            _write_response(writer, 404, "text/plain; charset=utf-8", b"not found")
            return
        data = target.read_bytes()
        ctype = CONTENT_TYPES.get(target.suffix.lower()) or mimetypes.guess_type(str(target))[0] or "application/octet-stream"
        _write_response(writer, 200, ctype, data, extra={"Cache-Control": "no-cache"})

    async def _serve_sse(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        headers = (
            "HTTP/1.1 200 OK\r\n"
            "Content-Type: text/event-stream; charset=utf-8\r\n"
            "Cache-Control: no-cache\r\n"
            "Connection: keep-alive\r\n"
            "Access-Control-Allow-Origin: *\r\n"
            "\r\n"
        )
        writer.write(headers.encode("ascii"))
        writer.write(self._sse_frame(self.snapshot()))
        await writer.drain()
        pair = (reader, writer)
        self._clients.append(pair)
        try:
            while not reader.at_eof():
                try:
                    chunk = await asyncio.wait_for(reader.read(1), timeout=60.0)
                except asyncio.TimeoutError:
                    continue
                if not chunk:
                    break
        finally:
            self._drop_client(pair)

    def _resolve_bot(self, name: str):
        if name in self.companions:
            return self.companions[name]
        lower = name.lower()
        for n, c in self.companions.items():
            if n.lower() == lower:
                return c
        return None

    def _write_bot_not_found(self, writer: asyncio.StreamWriter) -> None:
        raw = json.dumps({
            "ok": False, "error": "Бот недоступен", "state": self.snapshot(),
        }, ensure_ascii=False).encode("utf-8")
        _write_response(writer, 404, "application/json; charset=utf-8", raw,
                        extra={"Cache-Control": "no-store"})

    async def _handle_command(self, writer: asyncio.StreamWriter, body: bytes) -> None:
        payload = _json_body(body)
        text = str(payload.get("text") or payload.get("command") or "").strip()
        target = str(payload.get("bot") or payload.get("target") or "").strip()
        addressed = target.lower() not in ALL_BOTS
        bot = self._resolve_bot(target) if addressed else self.companion
        if addressed and bot is None:
            self._write_bot_not_found(writer)
            return
        if self.coordinator is not None and text:
            # адресуем через координатор, чтобы был один сводный ответ
            directed_text = f"{target} {text}" if addressed else text
            nlu = self.companion.nlu if self.companion is not None else None
            directed = await understand_directed_configured(
                directed_text, self.coordinator.bot_names(), nlu, source="panel"
            )
            reply = self.coordinator.dispatch(directed)
            result = {
                "ok": not directed.unknown,
                "reply": reply,
                "unknown": directed.unknown,
                "intents": [c.intent.value for c in (directed.commands or [])],
            }
        else:
            result = await dispatch_text(bot, text, source="panel")
        if text:
            self.panel_chat.append({
                "name": "Панель",
                "text": text,
                "type": -1,
                "party": False,
                "local": True,
            })
            if result.get("reply"):
                self.panel_chat.append({
                    "name": "Бот",
                    "text": str(result["reply"]),
                    "type": -1,
                    "party": False,
                    "local": True,
                })
            # если команда сменила follow_mode — сразу пишем в yaml
            if result.get("ok") and self.companion is not None and "follow_mode" in (result or {}):
                fm = self.companion.follow_mode
                if fm in {"free", "target"} and fm != self.cfg.party.follow_mode:
                    self.cfg.party.follow_mode = fm
                    try:
                        patch_yaml_file(self.config_path, "party", {"follow_mode": fm})
                    except OSError:
                        LOGGER.exception("panel_save_follow_mode_failed")
        raw = json.dumps({**result, "state": self.snapshot()}, ensure_ascii=False).encode("utf-8")
        _write_response(writer, 200 if result.get("ok") or result.get("unknown") else 400,
                        "application/json; charset=utf-8", raw,
                        extra={"Cache-Control": "no-store"})

    async def _handle_settings(self, writer: asyncio.StreamWriter, body: bytes) -> None:
        payload = _json_body(body)
        target = str(payload.get("bot") or payload.get("target") or "").strip()
        apply_to: list[tuple[str, object]] = []
        if target.lower() not in ALL_BOTS:
            bot = self._resolve_bot(target)
            if bot is None:
                self._write_bot_not_found(writer)
                return
            apply_to.append((getattr(bot, "char_name", target), bot))
        elif self.companions:
            apply_to = [(n, c) for n, c in self.companions.items()]
        elif self.companion is not None:
            apply_to = [("bot", self.companion)]
        written: dict = {}
        saved = False
        for name, bot in apply_to:
            party = bot.config
            written = apply_party_settings(party, payload)
            if "follow_mode" in written:
                bot.follow_mode = written["follow_mode"]
                bot._native_follow_active = False
            path = self.config_paths.get(name) or self.config_path
            # не пишем настройки TestChant в companion.yaml и наоборот
            if written and path:
                try:
                    patch_yaml_file(path, "party", written)
                    saved = True
                except OSError:
                    LOGGER.exception("panel_save_settings_failed")
        if not apply_to:
            written = apply_party_settings(self.cfg.party, payload)
            if written:
                try:
                    patch_yaml_file(self.config_path, "party", written)
                    saved = True
                except OSError:
                    LOGGER.exception("panel_save_settings_failed")
        result = {"ok": True, "saved": saved, "settings": written, "state": self.snapshot()}
        raw = json.dumps(result, ensure_ascii=False).encode("utf-8")
        _write_response(writer, 200, "application/json; charset=utf-8", raw,
                        extra={"Cache-Control": "no-store"})


async def start_panel(cfg: BotConfig, config_path: str | Path) -> PanelServer | None:
    if not cfg.panel.enabled:
        return None
    server = PanelServer(cfg, config_path)
    try:
        await server.start()
    except OSError as exc:
        LOGGER.error("Не удалось открыть панель на %s:%s: %s", cfg.panel.host, cfg.panel.port, exc)
        print(f"Панель не запущена: {exc}", flush=True)
        return None
    return server


def _is_loopback(peer) -> bool:
    if not peer:
        return True
    host = peer[0] if isinstance(peer, (tuple, list)) else str(peer)
    if host.startswith("::ffff:"):
        host = host[7:]
    return host in {"127.0.0.1", "::1", "localhost"}


def _cookie_token(header: str) -> str:
    for part in header.split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            if k.strip() == "panel_token":
                return v.strip()
    return ""


def _json_body(body: bytes) -> dict[str, Any]:
    if not body:
        return {}
    try:
        data = json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        return {}
    return data if isinstance(data, dict) else {}


async def _read_request(reader: asyncio.StreamReader):
    raw = b""
    while b"\r\n\r\n" not in raw:
        chunk = await asyncio.wait_for(reader.read(1024), timeout=15.0)
        if not chunk:
            break
        raw += chunk
        if len(raw) > HEADER_LIMIT:
            return None
    if b"\r\n\r\n" not in raw:
        return None
    head, rest = raw.split(b"\r\n\r\n", 1)
    lines = head.split(b"\r\n")
    if not lines:
        return None
    try:
        start = lines[0].decode("latin-1")
        method, target, _proto = start.split(" ", 2)
    except ValueError:
        return None
    headers: dict[str, str] = {}
    for line in lines[1:]:
        if b":" not in line:
            continue
        k, v = line.split(b":", 1)
        headers[k.decode("latin-1").strip().lower()] = v.decode("latin-1").strip()
    parsed = urlparse(target)
    path = unquote(parsed.path or "/")
    query = parse_qs(parsed.query)
    length = int(headers.get("content-length") or 0)
    if length < 0 or length > MAX_BODY:
        return None
    body = rest
    while len(body) < length:
        chunk = await asyncio.wait_for(reader.read(length - len(body)), timeout=15.0)
        if not chunk:
            break
        body += chunk
    return method.upper(), path, query, headers, body[:length]


def _write_response(
    writer: asyncio.StreamWriter,
    status: int,
    content_type: str,
    body: bytes,
    extra: dict[str, str] | None = None,
) -> None:
    reason = {
        200: "OK",
        204: "No Content",
        400: "Bad Request",
        401: "Unauthorized",
        404: "Not Found",
        500: "Internal Server Error",
    }.get(status, "OK")
    headers = {
        "Content-Type": content_type,
        "Content-Length": str(len(body)),
        "Connection": "close",
    }
    if extra:
        headers.update(extra)
    head = f"HTTP/1.1 {status} {reason}\r\n"
    head += "".join(f"{k}: {v}\r\n" for k, v in headers.items())
    head += "\r\n"
    writer.write(head.encode("ascii") + body)
