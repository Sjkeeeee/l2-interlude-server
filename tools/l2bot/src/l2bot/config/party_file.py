"""Загрузка config/party.yaml (несколько ботов) и обёртка одиночного companion.yaml."""

from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

from l2bot.config.loader import BotConfig, PanelConfig, load_config, _load_panel, _get, _norm_start_mode
from l2bot.presets.loader import apply_preset


@dataclass
class SpawnConfig:
    x: int = -70980
    y: int = 258465
    z: int = -2280
    # SQL-телепорт только при подготовке персонажа, не в живой сессии.
    near_leader_on_prepare: bool = False


@dataclass
class FormationConfig:
    spacing: int = 80
    behind: int = 40


@dataclass
class PartyBotEntry:
    cfg: BotConfig
    config_path: Path
    role: str = ""
    preset: str = ""
    spawn_offset: tuple[int, int] = (0, 0)
    display: str = ""


@dataclass
class PartySetup:
    path: Path
    leader: str
    spawn: SpawnConfig
    formation: FormationConfig
    panel: PanelConfig
    bots: list[PartyBotEntry] = field(default_factory=list)
    log_level: str = "INFO"
    log_file: str = "logs/party.log"
    start_mode: str = "fresh"

    @property
    def is_multi(self) -> bool:
        return len(self.bots) > 1


def is_party_file(path: str | Path) -> bool:
    raw = yaml.safe_load(Path(path).read_text(encoding="utf-8")) or {}
    bots = raw.get("bots")
    return isinstance(bots, list) and len(bots) >= 1


def infer_role(cfg: BotConfig, explicit: str = "") -> str:
    role = (explicit or cfg.party.role or "").strip().lower()
    if role:
        return role
    if cfg.party.heals and cfg.party.buffs:
        return "healer"
    if cfg.party.heals:
        return "healer"
    if cfg.party.buffs:
        return "buffer"
    if cfg.hunt.skills:
        return "mage"
    return "support"


def load_party_setup(path: str | Path) -> PartySetup:
    path = Path(path).resolve()
    raw = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    base_dir = path.parent
    roots = _preset_roots(path)

    spawn_raw = raw.get("spawn") or {}
    spawn = SpawnConfig(
        x=int(spawn_raw.get("x", -70980)),
        y=int(spawn_raw.get("y", 258465)),
        z=int(spawn_raw.get("z", -2280)),
        near_leader_on_prepare=bool(spawn_raw.get("near_leader_on_prepare", False)),
    )
    form_raw = raw.get("formation") or {}
    formation = FormationConfig(
        spacing=int(form_raw.get("spacing", 80) or 80),
        behind=int(form_raw.get("behind", 40) or 40),
    )

    if not (isinstance(raw.get("bots"), list) and raw["bots"]):
        cfg = load_config(path)
        _maybe_preset(cfg, cfg.party.preset, path, *roots)
        role = infer_role(cfg)
        cfg.party.role = role
        return PartySetup(
            path=path,
            leader=cfg.party.leader,
            spawn=spawn,
            formation=formation,
            panel=cfg.panel,
            bots=[PartyBotEntry(cfg=cfg, config_path=path, role=role, preset=cfg.party.preset, display=cfg.char_name)],
            log_level=cfg.log_level,
            log_file=cfg.log_file,
            start_mode=cfg.start_mode,
        )

    leader = str(_get(raw, "party", "leader", default=raw.get("leader") or "") or "")
    panel = _load_panel(raw)
    bots: list[PartyBotEntry] = []
    for i, item in enumerate(raw["bots"]):
        if not isinstance(item, dict):
            continue
        entry = _load_bot_entry(item, raw, path, base_dir, roots, spawn, i)
        if not leader:
            leader = entry.cfg.party.leader
        bots.append(entry)

    start_mode = _norm_start_mode(raw.get("start_mode") or _get(raw, "party", "start_mode", default="fresh"))
    for entry in bots:
        if entry.cfg.start_mode == "fresh" or raw.get("start_mode"):
            # общий start_mode из party.yaml; персональный в файле бота уже загружен load_config
            if "start_mode" in raw or "start_mode" in (raw.get("party") or {}):
                entry.cfg.start_mode = start_mode
    return PartySetup(
        path=path,
        leader=leader,
        spawn=spawn,
        formation=formation,
        panel=panel,
        bots=bots,
        log_level=str(_get(raw, "logging", "level", default="INFO") or "INFO"),
        log_file=str(_get(raw, "logging", "file", default="logs/party.log") or "logs/party.log"),
        start_mode=start_mode,
    )


def _preset_roots(config_path: Path) -> list[Path]:
    roots = [config_path, config_path.parent, config_path.parent.parent]
    # корень репозитория / Windows-пакет (рядом с bot/)
    for p in (config_path.parent.parent, config_path.parent.parent.parent):
        if (p / "presets").is_dir() or (p / "src" / "l2bot").is_dir() or (p / "bot").is_dir():
            roots.append(p)
    return roots


def _load_bot_entry(
    item: dict[str, Any],
    raw: dict[str, Any],
    party_path: Path,
    base_dir: Path,
    roots: list[Path],
    spawn: SpawnConfig,
    index: int,
) -> PartyBotEntry:
    rel = item.get("from") or item.get("config")
    if rel:
        cfg_path = (base_dir / str(rel)).resolve() if not Path(rel).is_absolute() else Path(rel)
        cfg = load_config(cfg_path)
    else:
        # собираем мини-yaml из общих полей party.yaml + полей бота
        merged = _standalone_raw(raw, item)
        tmp = party_path  # load via a synthetic dict
        cfg = _config_from_dict(merged)
        cfg_path = party_path

    if item.get("account"):
        cfg.account = str(item.get("account") or item.get("login") or cfg.account)
    if item.get("password"):
        cfg.password = str(item["password"])
    if item.get("name") or item.get("char") or item.get("character"):
        cfg.char_name = str(item.get("name") or item.get("char") or item.get("character") or cfg.char_name)
    for key, attr in (("race", "race"), ("sex", "sex"), ("class_id", "class_id"),
                       ("hair_style", "hair_style"), ("hair_color", "hair_color"), ("face", "face")):
        if key in item:
            setattr(cfg, attr, int(item[key]))

    # общие party.* из party.yaml, если у бота не заданы локально (кроме когда from: companion.yaml —
    # тогда оставляем его пороги/авто, но лидера берём общий, если пуст)
    party_block = raw.get("party") or {}
    if party_block.get("leader") and (not cfg.party.leader or rel):
        # лидер пати общий; не затираем другие настройки из companion.yaml
        cfg.party.leader = str(party_block["leader"])
    if "auto_accept" in party_block:
        cfg.party.auto_accept = bool(party_block["auto_accept"])
    if not rel:
        for key in ("follow_distance", "heal_hp_percent", "auto_heal", "auto_buff", "auto_assist",
                    "default_mode", "follow_mode", "critical_hp_percent"):
            if key in party_block:
                setattr(cfg.party, key, type(getattr(cfg.party, key))(party_block[key]))

    offset = item.get("spawn_offset") or item.get("offset") or [0, 0]
    if isinstance(offset, (list, tuple)) and len(offset) >= 2:
        spawn_offset = (int(offset[0]), int(offset[1]))
    else:
        spawn_offset = (0, 0)
    cfg.party.spawn_offset = spawn_offset
    cfg.party.formation_slot = int(item.get("slot", index))

    preset = str(item.get("preset") or cfg.party.preset or "").strip()
    if preset:
        _maybe_preset(cfg, preset, *roots)
        cfg.party.preset = preset

    role = infer_role(cfg, str(item.get("role") or ""))
    cfg.party.role = role
    if not cfg.login_host:
        cfg.login_host = str(_get(raw, "login", "host", default="127.0.0.1"))
    return PartyBotEntry(
        cfg=cfg,
        config_path=cfg_path,
        role=role,
        preset=preset,
        spawn_offset=spawn_offset,
        display=cfg.char_name,
    )


def _maybe_preset(cfg: BotConfig, slug: str, *roots: Path) -> None:
    if not slug:
        return
    apply_preset(cfg.party, cfg.hunt, slug, *roots)


def _standalone_raw(raw: dict[str, Any], item: dict[str, Any]) -> dict[str, Any]:
    char = item.get("character") if isinstance(item.get("character"), dict) else {}
    merged = {
        "server": item.get("server") or raw.get("server") or "acis",
        "login": raw.get("login") or {"host": "127.0.0.1", "port": 2106},
        "game": raw.get("game") or {"protocol": 746},
        "account": {
            "login": item.get("account") or item.get("login") or "",
            "password": item.get("password") or "",
        },
        "character": {
            "name": item.get("name") or char.get("name") or "",
            "race": item.get("race", char.get("race", 0)),
            "sex": item.get("sex", char.get("sex", 0)),
            "class_id": item.get("class_id", char.get("class_id", 0)),
            "hair_style": item.get("hair_style", char.get("hair_style", 0)),
            "hair_color": item.get("hair_color", char.get("hair_color", 0)),
            "face": item.get("face", char.get("face", 0)),
        },
        "hunt": item.get("hunt") or raw.get("hunt") or {"skills": []},
        "party": {**(raw.get("party") or {}), **(item.get("party") or {})},
        "nlu": item.get("nlu") or raw.get("nlu") or {},
        "logging": raw.get("logging") or {},
        "panel": raw.get("panel") or {},
    }
    return merged


def _config_from_dict(raw: dict[str, Any]) -> BotConfig:
    import tempfile
    text = yaml.safe_dump(raw, allow_unicode=True, sort_keys=False)
    with tempfile.NamedTemporaryFile("w", suffix=".yaml", delete=False, encoding="utf-8") as fh:
        fh.write(text)
        tmp = fh.name
    try:
        return load_config(tmp)
    finally:
        Path(tmp).unlink(missing_ok=True)
