"""Загрузка YAML-пресетов класса (schema_version: 1).

Ищется presets/<slug>.yaml рядом с конфигом, в корне репозитория/пакета
или в каталоге из L2_PRESETS_DIR. Если файла нет — вызывающий код
остаётся на списках из companion.yaml / party.yaml.
"""

from __future__ import annotations

import logging
import os
from functools import lru_cache
from pathlib import Path
from typing import Any

import yaml

from l2bot.config.loader import BuffSpec, HealSpec, SkillSpec, _attack_from_item, _buff_from_item, _heal_from_item

LOGGER = logging.getLogger("l2bot.presets")

KNOWN_ROLES = {
    "healer", "buffer", "tank", "melee_dd", "archer", "mage", "summoner", "support",
}


@lru_cache(maxsize=1)
def bundled_presets_by_class() -> dict[int, dict[str, Any]]:
    root = Path(__file__).resolve().parents[3]
    return {
        int(raw["class_id"]): raw for path in sorted((root / "presets").glob("*.yaml"))
        if (raw := load_preset(path)).get("class_id") is not None
    }


def find_preset(slug: str, *roots: Path | str) -> Path | None:
    slug = (slug or "").strip()
    if not slug:
        return None
    name = f"{slug}.yaml"
    candidates: list[Path] = []
    env = os.environ.get("L2_PRESETS_DIR")
    if env:
        candidates.append(Path(env) / name)
    for root in roots:
        if not root:
            continue
        base = Path(root)
        candidates.extend([
            base / "presets" / name,
            base / "bot" / "presets" / name,
            base / "config" / "presets" / name,
            base / name,
        ])
        # если передали сам файл конфига — смотрим рядом
        if base.is_file():
            candidates.extend([
                base.parent / "presets" / name,
                base.parent.parent / "presets" / name,
            ])
    seen: set[Path] = set()
    for path in candidates:
        try:
            resolved = path.resolve()
        except OSError:
            continue
        if resolved in seen:
            continue
        seen.add(resolved)
        if resolved.is_file():
            return resolved
    return None


def load_preset(path: Path | str) -> dict[str, Any]:
    raw = yaml.safe_load(Path(path).read_text(encoding="utf-8")) or {}
    if not isinstance(raw, dict):
        raise ValueError(f"Пресет {path} должен быть YAML-словарём")
    if int(raw.get("schema_version") or 1) != 1:
        LOGGER.warning("preset_schema", extra={"path": str(path), "version": raw.get("schema_version")})
    return raw


def preset_to_specs(raw: dict[str, Any]) -> tuple[list[BuffSpec], list[HealSpec], list[SkillSpec]]:
    """Полные списки buffs/heals/attack — источник правды; compat — запасной короткий фрагмент."""
    compat = raw.get("compat") or {}
    buff_src = raw.get("buffs") or compat.get("party_buffs") or []
    heal_src = raw.get("heals") or compat.get("party_heals") or []
    atk_src = raw.get("attack") or compat.get("hunt_skills") or []
    # Если compat задан коротко, подтянуть hit/reuse/duration/target из полного списка
    full_buffs = {int(i["id"]): i for i in (raw.get("buffs") or []) if isinstance(i, dict) and "id" in i}
    full_heals = {int(i["id"]): i for i in (raw.get("heals") or []) if isinstance(i, dict) and "id" in i}
    buffs = [_buff_from_item(_merge(full_buffs, item)) for item in buff_src]
    heals = [_heal_from_item(_merge(full_heals, item)) for item in heal_src]
    cure_ids = {heal.id for heal in heals}
    for item in raw.get("utility") or ():
        if isinstance(item, dict) and item.get("skill_type") in {"CANCEL_DEBUFF", "NEGATE"}:
            skill_id = int(item["id"])
            if skill_id not in cure_ids:
                heals.append(_heal_from_item({**item, "kind": "cure", "auto": item.get("auto", False)}))
                cure_ids.add(skill_id)
    skills: list[SkillSpec] = []
    for item in atk_src:
        if not isinstance(item, dict) or "id" not in item:
            continue
        skills.append(_attack_from_item(item, f"{raw.get('slug', 'preset')}.attack"))
    return buffs, heals, skills


def preset_to_stances(raw: dict[str, Any]) -> list[SkillSpec]:
    return [
        _attack_from_item({**item, "auto": item.get("auto", False)}, f"{raw.get('slug', 'preset')}.toggles")
        for item in raw.get("toggles") or ()
        if isinstance(item, dict) and item.get("operate_type") == "TOGGLE"
    ]


def _merge(full: dict[int, dict], item: dict) -> dict:
    base = dict(full.get(int(item["id"]), {}))
    base.update({k: v for k, v in item.items() if v is not None})
    return base


def apply_preset(party_cfg, hunt_cfg, slug: str, *roots: Path | str):
    """Заполняет party.buffs/heals (и hunt.skills, если они пусты) из пресета.

    Возвращает сырой dict пресета или None, если файл не найден.
    """
    path = find_preset(slug, *roots)
    if path is None:
        LOGGER.info("preset_missing", extra={"slug": slug})
        return None
    raw = load_preset(path)
    buffs, heals, skills = preset_to_specs(raw)
    if buffs:
        party_cfg.buffs = buffs
    if heals:
        party_cfg.heals = heals
    if skills and hunt_cfg is not None and not hunt_cfg.skills:
        hunt_cfg.skills = skills
        hunt_cfg.skills_from_preset = True
    if hunt_cfg is not None:
        hunt_cfg.stances = preset_to_stances(raw)
    role = str(raw.get("role") or "").strip().lower()
    if role in KNOWN_ROLES and not party_cfg.role:
        party_cfg.role = role
    party_cfg.preset = slug
    LOGGER.info("preset_loaded", extra={"slug": slug, "path": str(path), "buffs": len(buffs), "heals": len(heals)})
    return raw
