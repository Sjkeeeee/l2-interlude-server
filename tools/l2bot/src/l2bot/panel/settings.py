"""Точечное обновление ключей companion.yaml без сброса комментариев."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

from l2bot.config.loader import PartyConfig

_KEY_LINE = re.compile(
    r"^(\s*)([A-Za-z_][\w]*)\s*:\s*([^#\r\n]*?)(\s*(?:#.*)?)(\r?\n)?$"
)


def format_scalar(value: Any) -> str:
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, int) and not isinstance(value, bool):
        return str(int(value))
    if isinstance(value, float):
        if value.is_integer():
            return str(int(value))
        return repr(value)
    text = "" if value is None else str(value)
    if text == "" or not re.fullmatch(r"[A-Za-z0-9_./-]+", text):
        return json.dumps(text, ensure_ascii=False)
    return text


def _is_section_header(line: str, name: str) -> bool:
    return re.match(rf"^{re.escape(name)}\s*:", line) is not None


def _is_top_level(line: str) -> bool:
    if not line.strip() or line.lstrip().startswith("#"):
        return False
    return not line.startswith((" ", "\t"))


def patch_yaml_section(text: str, section: str, values: dict[str, Any]) -> str:
    """Заменяет или добавляет ключи внутри секции, сохраняя комментарии и перевод строк."""
    if not values:
        return text
    newline = "\r\n" if "\r\n" in text else "\n"
    ended_nl = text.endswith("\n") or text.endswith("\r\n")
    lines = text.splitlines()
    start = None
    for i, line in enumerate(lines):
        if _is_section_header(line, section) and _is_top_level(line):
            start = i
            break
    pending = dict(values)
    if start is None:
        extra = [f"{section}:"]
        for key, value in values.items():
            extra.append(f"  {key}: {format_scalar(value)}")
        if lines and lines[-1].strip():
            lines.append("")
        lines.extend(extra)
        out = newline.join(lines)
        return out + newline if ended_nl or True else out

    end = len(lines)
    for j in range(start + 1, len(lines)):
        if _is_top_level(lines[j]):
            end = j
            break

    body = lines[start + 1 : end]
    seen: set[str] = set()
    new_body: list[str] = []
    for line in body:
        m = _KEY_LINE.match(line)
        if m and m.group(2) in pending:
            key = m.group(2)
            indent, _, _, comment, _ = m.group(1), m.group(2), m.group(3), m.group(4), m.group(5)
            comment = comment or ""
            rendered = format_scalar(pending.pop(key))
            new_body.append(_rebuild(indent, key, rendered, comment))
            seen.add(key)
        else:
            new_body.append(line)

    insert_at = len(new_body)
    # вставляем новые ключи перед завершающими пустыми строками
    while insert_at > 0 and not new_body[insert_at - 1].strip():
        insert_at -= 1
    additions = [f"  {key}: {format_scalar(val)}" for key, val in pending.items()]
    new_body = new_body[:insert_at] + additions + new_body[insert_at:]
    lines = lines[: start + 1] + new_body + lines[end:]
    out = newline.join(lines)
    if ended_nl and not out.endswith(("\n", "\r\n")):
        out += newline
    elif ended_nl and "\r\n" in text and not out.endswith("\r\n"):
        out += "\r\n"
    return out


def _rebuild(indent: str, key: str, rendered: str, comment: str) -> str:
    if comment.strip():
        # comment group already includes leading whitespace + #...
        return f"{indent}{key}: {rendered}{comment}"
    return f"{indent}{key}: {rendered}"


def patch_yaml_file(path: Path | str, section: str, values: dict[str, Any]) -> None:
    target = Path(path)
    text = target.read_text(encoding="utf-8")
    new = patch_yaml_section(text, section, values)
    if new != text:
        target.write_text(new, encoding="utf-8")


def clamp_heal_percent(value: Any, default: int = 70) -> int:
    try:
        n = int(value)
    except (TypeError, ValueError):
        return default
    return max(10, min(100, n))


def clamp_follow_distance(value: Any, default: int = 150) -> int:
    try:
        n = int(value)
    except (TypeError, ValueError):
        return default
    return max(50, min(800, n))


def apply_party_settings(party: PartyConfig, payload: dict[str, Any]) -> dict[str, Any]:
    """Обновляет PartyConfig и возвращает значения, которые нужно записать в yaml."""
    written: dict[str, Any] = {}
    if "auto_heal" in payload:
        party.auto_heal = bool(payload["auto_heal"])
        written["auto_heal"] = party.auto_heal
    if "auto_buff" in payload:
        party.auto_buff = bool(payload["auto_buff"])
        written["auto_buff"] = party.auto_buff
    if "auto_assist" in payload:
        party.auto_assist = bool(payload["auto_assist"])
        written["auto_assist"] = party.auto_assist
    if "heal_hp_percent" in payload:
        party.heal_hp_percent = clamp_heal_percent(payload["heal_hp_percent"], party.heal_hp_percent)
        written["heal_hp_percent"] = party.heal_hp_percent
    if "follow_distance" in payload:
        party.follow_distance = clamp_follow_distance(payload["follow_distance"], party.follow_distance)
        written["follow_distance"] = party.follow_distance
    if "follow_mode" in payload:
        mode = str(payload["follow_mode"] or "").strip().lower()
        party.follow_mode = "target" if mode in {"target", "pawn", "bind", "привязка"} else "free"
        written["follow_mode"] = party.follow_mode
    if "learn_skills" in payload:
        from l2bot.config.loader import _norm_learn_skills
        party.learn_skills = _norm_learn_skills(payload["learn_skills"])
        written["learn_skills"] = party.learn_skills
    return written
