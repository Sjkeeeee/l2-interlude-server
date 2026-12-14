"""Сериализация живого состояния бота для веб-панели."""

from __future__ import annotations

import time
from typing import Any

from l2bot.commands.nlu import format_reply, understand_configured, unknown_reply
from l2bot.config.loader import HuntConfig
from l2bot.panel.classes import class_name, skill_name

MODE_LABELS = {
    "follow": "Следую",
    "stay": "Стою",
    "assist": "Ассист",
    "rest": "Отдых",
    "stop": "Стоп",
}

FOLLOW_LABELS = {
    "free": "свободно",
    "target": "по таргету",
}


def _bar(cur: int, mx: int) -> dict[str, Any]:
    pct = 0.0 if mx <= 0 else max(0.0, min(100.0, 100.0 * cur / mx))
    return {"cur": int(cur), "max": int(mx), "pct": round(pct, 1)}


def _actor_brief(world, object_id: int) -> dict[str, Any] | None:
    if not object_id:
        return None
    me = world.me
    actor = None
    if object_id == me.object_id:
        actor = me
    elif object_id in world.players:
        actor = world.players[object_id]
    elif object_id in world.npcs:
        actor = world.npcs[object_id]
    elif object_id in world.party:
        member = world.party[object_id]
        return {
            "id": member.object_id,
            "name": member.name or f"#{member.object_id}",
            "kind": "party",
            "hp": _bar(member.hp, member.max_hp),
        }
    if actor is None:
        return {"id": object_id, "name": f"#{object_id}", "kind": "unknown", "hp": _bar(0, 0)}
    kind = "self"
    if actor is not me:
        kind = "npc" if actor.is_npc else "player"
    return {
        "id": actor.object_id,
        "name": actor.name or f"#{actor.object_id}",
        "kind": kind,
        "hp": _bar(actor.hp, actor.max_hp),
    }


def _map_point(point: tuple[int, int, int]) -> dict[str, int]:
    x, y, z = point
    return {"x": x, "y": y, "z": z}


def _local_map(companion) -> dict[str, Any]:
    world = companion.client.world
    me = world.me
    radius = max(1, getattr(getattr(companion, "hunt", None), "radius", HuntConfig.radius))
    near = sorted(
        (npc for npc in world.npcs.values() if not npc.is_dead and npc.object_id not in world.players
         and me.distance_to(npc) <= radius),
        key=me.distance_to,
    )
    leader = world.party_leader_position() if world.in_party else None
    route = getattr(companion, "zones", None) if not world.in_party else None
    zone = getattr(route, "zone", None)
    destination = getattr(companion.client, "move_destination", None)
    if destination is None and (point := getattr(route, "current_point", None)) is not None:
        destination = (point.x, point.y, point.z)
    return {
        "center": _map_point((me.x, me.y, me.z)),
        "radius": radius,
        "leader": _map_point(leader) if leader is not None else None,
        "destination": _map_point(destination) if destination is not None else None,
        "zone": zone.name() if zone is not None else "",
        "npcs": [
            {"object_id": npc.object_id, "name": npc.name, "attackable": npc.is_attackable,
             **_map_point((npc.x, npc.y, npc.z))}
            for npc in near
        ],
    }


def build_snapshot(
    companion=None,
    *,
    logs: list[dict[str, Any]] | None = None,
    panel_chat: list[dict[str, Any]] | None = None,
    status: str = "offline",
) -> dict[str, Any]:
    """Собрать JSON состояния. companion может быть None до входа в мир."""
    now = time.monotonic()
    empty_me = {
        "name": "",
        "class_id": 0,
        "class_name": "—",
        "level": 0,
        "hp": _bar(0, 0),
        "mp": _bar(0, 0),
        "cp": _bar(0, 0),
        "x": 0,
        "y": 0,
        "z": 0,
        "sitting": False,
        "dead": False,
        "object_id": 0,
        "weight": None,
        "weight_limit": None,
    }
    if companion is None:
        return {
            "ok": True,
            "online": False,
            "status": status,
            "me": empty_me,
            "target": None,
            "mode": "",
            "mode_label": "Не в игре",
            "follow_mode": "free",
            "follow_mode_label": FOLLOW_LABELS["free"],
            "party": [],
            "in_party": False,
            "buffs": [],
            "chat": list(panel_chat or []),
            "log": list(logs or []),
            "settings": {},
            "shop": {"mode": ""},
            "quest": {"mode": "", "id": None, "name": "", "cond": None, "busy": False},
            "mission_safety": {"busy": False, "safe": False, "reason": "не в игре"},
            "map": None,
            "id": "",
            "role": "",
        }

    world = companion.client.world
    cfg = companion.config
    me = world.me
    entered = bool(world.entered and me.object_id and getattr(companion.client, "connected", True))
    live_status = "online" if entered else ("offline" if status == "online" else (status or "connecting"))

    party_rows = []
    for member in world.party.values():
        party_rows.append({
            "id": member.object_id,
            "name": member.name,
            "class_id": member.class_id,
            "class_name": class_name(member.class_id),
            "level": member.level,
            "hp": _bar(member.hp, member.max_hp),
            "mp": _bar(member.mp, member.max_mp),
            "cp": _bar(member.cp, member.max_cp),
            "x": member.x,
            "y": member.y,
            "z": member.z,
            "leader": member.object_id == world.party_leader_id,
        })
    party_rows.sort(key=lambda r: (not r["leader"], r["name"].lower()))

    buffs = []
    for (oid, skill_id), expiry in list(world.buff_until.items()):
        left = expiry - now
        if left <= 0:
            continue
        target_name = me.name if oid == me.object_id else ""
        if not target_name and oid in world.party:
            target_name = world.party[oid].name
        if not target_name and oid in world.players:
            target_name = world.players[oid].name
        buffs.append({
            "skill_id": skill_id,
            "name": skill_name(skill_id),
            "target_id": oid,
            "target": target_name or f"#{oid}",
            "left": int(left),
        })
    buffs.sort(key=lambda b: (b["target"], b["name"]))

    chat = list(panel_chat or [])
    if not chat:
        for line in world.chat[-40:]:
            chat.append({
                "name": line.name,
                "text": line.text,
                "type": line.say_type,
                "party": line.say_type == 3,
            })

    mode = companion.mode.value if companion.mode is not None else ""
    follow_mode = companion.follow_mode if companion.follow_mode in {"free", "target"} else "free"
    learn = getattr(companion, "learn", None)
    shop = getattr(companion, "shop", None)
    quester = getattr(companion, "quest", None)
    quest = getattr(quester, "quest", None)
    learning = bool(getattr(learn, "busy", False))
    questing = bool(getattr(quester, "busy", False))
    safety = learn.safety() if learn else getattr(quester, "safety", None)
    if not entered:
        reason = "не в игре"
    elif safety is None:
        reason = "нет данных"
    else:
        reason = safety.reason(companion.client)

    return {
        "ok": True,
        "online": entered,
        "status": live_status,
        "me": {
            "name": me.name,
            "class_id": me.class_id,
            "class_name": class_name(me.class_id),
            "level": me.level,
            "exp": int(getattr(world, "exp", 0) or 0),
            "exp_pct": round(float(world.exp_percent()), 1) if hasattr(world, "exp_percent") else 0.0,
            "sp": int(getattr(world, "sp", 0) or 0),
            "adena": int(getattr(world, "adena", 0) or 0),
            "hp": _bar(me.hp, me.max_hp),
            "mp": _bar(me.mp, me.max_mp),
            "cp": _bar(me.cp, me.max_cp),
            "x": me.x,
            "y": me.y,
            "z": me.z,
            "sitting": bool(world.sitting),
            "dead": bool(me.is_dead),
            "object_id": me.object_id,
            "weight": world.inventory_weight,
            "weight_limit": world.inventory_weight_limit,
        },
        "skills": [
            {
                "id": sk.skill_id,
                "level": sk.level,
                "name": skill_name(sk.skill_id),
                "passive": bool(sk.passive),
            }
            for sk in sorted(world.skills.values(), key=lambda s: (s.passive, s.skill_id))
        ],
        "start_mode": getattr(companion, "start_mode", "fresh"),
        "learn": {
            "mode": learn.mode() if learn else getattr(cfg, "learn_skills", "ask"),
            "busy": learning,
            "approved": bool(getattr(learn, "approved", False)),
            "pending": learn.plan.to_dict()["skills"] if learn and learn.plan else [],
        },
        "shop": {"mode": shop.mode() if shop else getattr(cfg, "shop_mode", "ask")},
        "quest": {
            "mode": quester.mode() if quester else getattr(cfg, "quest_mode", "ask"),
            "id": quest.quest_id if quest else None,
            "name": quest.display() if quest else "",
            "cond": quester.cond(quest) if quest else None,
            "busy": questing,
        },
        "mission_safety": {
            "busy": learning or questing,
            "safe": reason is None and not (learning or questing),
            "reason": reason or "",
        },
        "map": _local_map(companion) if entered else None,
        "target": _actor_brief(world, world.target_id),
        "mode": mode,
        "mode_label": MODE_LABELS.get(mode, mode or "—"),
        "follow_mode": follow_mode,
        "follow_mode_label": FOLLOW_LABELS.get(follow_mode, follow_mode),
        "party": party_rows,
        "in_party": bool(world.in_party),
        "buffs": buffs,
        "chat": chat,
        "log": list(logs or []),
        "id": getattr(companion, "char_name", None) or me.name,
        "role": getattr(cfg, "role", "") or "",
        "settings": {
            "auto_heal": bool(cfg.auto_heal),
            "auto_buff": bool(cfg.auto_buff),
            "auto_assist": bool(cfg.auto_assist),
            "heal_hp_percent": int(cfg.heal_hp_percent),
            "follow_distance": int(cfg.follow_distance),
            "follow_mode": follow_mode,
            "leader": cfg.leader,
            "learn_skills": getattr(cfg, "learn_skills", "ask"),
        },
    }


async def dispatch_text(companion, text: str, *, source: str = "panel") -> dict[str, Any]:
    """Прогоняет текст через тот же NLU/Command путь, что и пати-чат."""
    raw = (text or "").strip()
    if not raw:
        return {"ok": False, "error": "Пустая команда"}
    if companion is None:
        return {"ok": False, "error": "Бот ещё не в игре"}
    cmds = await understand_configured(raw, companion.nlu, source=source)
    if not cmds:
        reply = unknown_reply(raw)
        return {"ok": False, "unknown": True, "reply": reply, "intents": []}
    confirms = []
    for cmd in cmds:
        confirms.append(companion.handle(cmd))
    reply = format_reply(cmds)
    return {
        "ok": True,
        "reply": reply,
        "intents": [c.intent.value for c in cmds],
        "confirms": confirms,
        "mode": companion.mode.value,
        "follow_mode": companion.follow_mode,
    }


def attach_bot_meta(snap: dict, *, bot_id: str = "", role: str = "") -> dict:
    if bot_id:
        snap["id"] = bot_id
    if role:
        snap["role"] = role
    return snap
