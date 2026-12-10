"""Локальные отметки для квестовых шагов с неизменным cond."""

from __future__ import annotations

import json
import logging
import os
import time
from hashlib import sha256
from pathlib import Path
from tempfile import NamedTemporaryFile

from l2bot.data.quests import QuestStep, cond_from_flags, load_quests
from l2bot.world.state import WorldState

LOGGER = logging.getLogger("l2bot.ai")


def progress_path(client) -> Path:
    world = client.world
    name = world.me.name.strip().casefold()
    if not name:
        return Path("logs/quest_progress") / f"oid-{world.me.object_id}.json"
    session = getattr(client, "session", None)
    host = getattr(session, "game_host", "")
    port = getattr(session, "game_port", 0)
    key = sha256(f"{host}:{port}/{name}".encode("utf-8")).hexdigest()[:20]
    return Path("logs/quest_progress") / f"{key}.json"


def read_observed(path: Path, world: WorldState) -> set[tuple[int, str]]:
    if not world.me.name or not world.quest_updated:
        return set()
    try:
        saved = json.loads(path.read_text(encoding="utf-8"))
        if saved.get("name", "").casefold() != world.me.name.casefold() or saved.get("class_id") != world.me.class_id:
            return set()
        observed = saved.get("observed_steps", {})
        previous = saved.get("quests", {})
        items = saved.get("items", {})
        quests = load_quests()
        return {
            (qid, step.id)
            for qid, flags in world.quests.items()
            if previous.get(str(qid), {}).get("flags") == flags
            if (quest := quests.get(qid))
            for step in quest.steps
            if step.cond_from == cond_from_flags(flags) and step.id in observed.get(str(qid), ())
            if items.get(str(qid), {}).get(step.id) == _step_items(world, step)
        }
    except FileNotFoundError:
        return set()
    except (OSError, ValueError, TypeError, AttributeError):
        LOGGER.debug("quest_progress_read_failed", exc_info=True)
        return set()


def _step_items(world: WorldState, step: QuestStep) -> dict[str, int]:
    return {str(item.id): world.item_count(item.id) for item in step.take_items + step.give_items + step.drop_items}


def write_progress(path: Path, world: WorldState, observed: set[tuple[int, str]]) -> bool:
    quests = load_quests()
    items = {}
    for qid, flags in world.quests.items():
        if quest := quests.get(qid):
            steps = {
                step.id: _step_items(world, step) for step in quest.steps
                if (qid, step.id) in observed and step.cond_from == cond_from_flags(flags)
            }
            if steps:
                items[str(qid)] = steps
    payload = {
        "name": world.me.name,
        "class_id": world.me.class_id,
        "level": world.me.level,
        "quests": {
            str(qid): {"flags": int(flags), "cond": cond_from_flags(flags)}
            for qid, flags in world.quests.items()
        },
        "observed_steps": {qid: sorted(steps) for qid, steps in items.items()},
        "items": items,
        "ts": time.time(),
    }
    tmp_path = None
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as tmp:
            tmp_path = Path(tmp.name)
            json.dump(payload, tmp, ensure_ascii=False, indent=2)
            tmp.write("\n")
        os.replace(tmp_path, path)
        tmp_path = None
        return True
    except OSError:
        LOGGER.debug("quest_persist_failed", exc_info=True)
        return False
    finally:
        if tmp_path is not None:
            try:
                tmp_path.unlink(missing_ok=True)
            except OSError:
                LOGGER.debug("quest_progress_cleanup_failed", exc_info=True)
