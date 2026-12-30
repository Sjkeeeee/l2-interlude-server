"""События сайта и панели с сохранением состояния доставки."""

import json
import os
import sqlite3
from contextlib import closing
from datetime import datetime
from pathlib import Path
from uuid import UUID

MESSAGES = {
    "login": "Сервер входа L2Dex перезапущен и готов к работе.",
    "game": "Игровой сервер L2Dex перезапущен и готов к работе.",
    "account_created": "На L2Dex зарегистрировался новый игрок.",
}


class DeliveryState:
    def __init__(self, path: Path):
        self.path = path
        path.parent.mkdir(parents=True, exist_ok=True)
        with closing(sqlite3.connect(path)) as db, db:
            db.execute("CREATE TABLE IF NOT EXISTS delivered (id TEXT PRIMARY KEY)")
            db.execute("CREATE TABLE IF NOT EXISTS messages (channel TEXT PRIMARY KEY, id TEXT NOT NULL)")

    def delivered(self, event_id: str) -> bool:
        with closing(sqlite3.connect(self.path)) as db:
            return db.execute("SELECT 1 FROM delivered WHERE id=?", (event_id,)).fetchone() is not None

    def mark(self, event_id: str) -> None:
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("INSERT OR IGNORE INTO delivered (id) VALUES (?)", (event_id,))

    def status_message(self, channel: int) -> int | None:
        with closing(sqlite3.connect(self.path)) as db:
            row = db.execute("SELECT id FROM messages WHERE channel=?", (str(channel),)).fetchone()
        return int(row[0]) if row else None

    def store_status_message(self, channel: int, message: int) -> None:
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute(
                "INSERT INTO messages (channel,id) VALUES (?,?) ON CONFLICT(channel) DO UPDATE SET id=excluded.id",
                (str(channel), str(message)),
            )


def read_event(path: Path, event_type: str) -> tuple[str, str] | None:
    try:
        if path.suffix != ".json" or path.is_symlink() or not path.is_file():
            return None
        event_id = str(UUID(path.stem))
        if event_id != path.stem:
            return None
        with path.open("rb") as source:
            encoded = source.read(4097)
        if len(encoded) > 4096:
            return None
        event = json.loads(encoded)
        if not isinstance(event, dict) or event.get("id") != event_id or event.get("type") != event_type:
            return None
        at = datetime.fromisoformat(event["at"])
        if at.tzinfo is None:
            return None
        if event_type == "restart" and event.get("component") in ("login", "game"):
            return event_id, MESSAGES[event["component"]]
        if event_type == "account_created":
            return event_id, MESSAGES["account_created"]
    except (KeyError, OSError, TypeError, ValueError):
        return None
    return None


async def deliver(directory: Path, event_type: str, state: DeliveryState, send, *, limit: int = 8) -> int:
    """Сохраняет отметку только после подтверждения отправки Discord."""
    if not directory.is_dir():
        return 0
    entries = []
    with os.scandir(directory) as files:
        for entry in files:
            if entry.name.endswith(".json") and entry.is_file(follow_symlinks=False):
                entries.append((entry.name, Path(entry.path)))
    delivered = 0
    for _, path in sorted(entries):
        if state.delivered(path.stem):
            continue
        event = read_event(path, event_type)
        if event is None:
            continue
        event_id, message = event
        await send(message, event_id)
        state.mark(event_id)
        delivered += 1
        if delivered >= limit:
            break
    return delivered
