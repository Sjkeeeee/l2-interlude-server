from __future__ import annotations

from dataclasses import dataclass, field
from math import isfinite
from pathlib import Path
import re
from typing import Any

import yaml

from l2bot.commands.intents import Intent
from l2bot.config.rotation_schema import rotation_conditions
from l2bot.macros import parse_macros


@dataclass
class SkillSpec:
    id: int
    reuse_ms: int = 4000
    min_char_level: int = 0
    auto: bool = True
    priority: int = 50
    conditions: dict[str, int | float] = field(default_factory=dict)


@dataclass
class PetConfig:
    enabled: bool = False
    auto_summon: bool = False
    summon_item_id: int = 0
    summon_skill_id: int = 0
    food_item_id: int = 0
    feed_below_percent: int = 40


@dataclass
class HuntConfig:
    radius: int = 2000
    pickup: bool = True
    pickup_radius: int = 400
    sit_hp_percent: int = 30
    sit_mp_percent: int = 20
    stand_hp_percent: int = 80
    stand_mp_percent: int = 60
    attack_interval_ms: int = 800
    skills: list[SkillSpec] = field(default_factory=list)
    stances: list[SkillSpec] | None = None
    mana_policy: str = "auto"  # auto | balanced | nuke | reserve
    mana_reserve_percent: int | None = None
    party_pickup: bool = False
    loot_allow: list[int | str] = field(default_factory=list)
    loot_ignore: list[int | str] = field(default_factory=list)
    loot_required: list[int | str] = field(default_factory=list)
    pet: PetConfig = field(default_factory=PetConfig)
    restart_at: str = "town"
    pvp_policy: str = "ignore"
    allow_raid_bosses: bool = False
    potion_hp_percent: int | None = None   # None — порог по роли (боец 65, маг 55, лекарь 45)
    escape_when_losing: bool = True        # бой проигрывается — отступить (бег, затем SoE)
    skills_from_preset: bool = False


@dataclass
class BuffSpec:
    id: int
    duration_ms: int = 1_200_000
    reuse_ms: int = 6000
    hit_time_ms: int = 4000
    cast_range: int = 400
    on_self: bool = True
    on_party: bool = True
    on_leader: bool = True
    auto: bool = True
    priority: int = 50
    name: str = ""
    target: str = "ONE"  # ONE / SELF / PARTY / PARTY_MEMBER (схема пресета)
    min_char_level: int = 0


@dataclass
class HealSpec:
    id: int
    reuse_ms: int = 10000
    hit_time_ms: int = 5000
    cast_range: int = 600
    kind: str = "single"  # single | party | resurrect | mana
    auto: bool = True
    priority: int = 50
    name: str = ""
    hp_threshold_percent: int | None = None
    min_char_level: int = 0


@dataclass
class PartyConfig:
    enabled: bool = False
    leader: str = ""
    auto_accept: bool = True
    follow_distance: int = 150
    heal_hp_percent: int = 70
    heal_leader_hp_percent: int | None = None
    heal_self_hp_percent: int | None = None
    heal_party_hp_percent: int | None = None
    buff_refresh_seconds: float = 5.0
    auto_heal: bool = True
    auto_buff: bool = True
    auto_assist: bool = False
    # лекарь/бафер в пати по умолчанию не атакует цель лидера (бережёт ману на лечение)
    support_nuke: bool = False
    default_mode: str = "follow"
    follow_mode: str = "free"  # free = MoveToLocation, target = нативная привязка
    role: str = ""
    preset: str = ""
    formation_slot: int = 0
    spawn_offset: tuple[int, int] = (0, 0)
    critical_hp_percent: int = 25
    learn_skills: str = "ask"  # off | ask | auto_full
    learn_remind_minutes: int = 5
    learn_min_hp_percent: int = 50
    learn_min_mp_percent: int = 20
    learn_combat_timeout: int = 8
    shop_mode: str = "ask"  # off | ask | auto
    shop_remind_minutes: int = 5
    shop_adena_reserve: int = 10000
    shop_buy_gear: bool = True
    shop_min_hp_potion: int = 5
    shop_target_hp_potion: int = 20
    shop_min_mp_potion: int = 5
    shop_target_mp_potion: int = 20
    shop_min_shots: int = 200
    shop_target_shots: int = 1000
    shop_min_arrows: int = 200
    shop_target_arrows: int = 1000
    shop_min_soe: int = 1
    shop_target_soe: int = 3
    shop_min_blessed_soe: int = 0
    shop_target_blessed_soe: int = 0
    shop_sell_ids: list[int] = field(default_factory=list)
    shop_sell_categories: list[str] = field(default_factory=list)
    shop_keep_ids: list[int] = field(default_factory=list)
    shop_sell_after_minutes: float = 0.0
    shop_return_weight_percent: int | None = None
    shop_return_slots_percent: int | None = None
    warehouse_deposit_ids: list[int] = field(default_factory=list)
    warehouse_withdraw_targets: dict[int, int] = field(default_factory=dict)
    solo_level: bool = True
    solo_level_diff: int = 6
    quest_mode: str = "ask"  # off | ask | auto
    quest_remind_minutes: int = 5
    quest_prefer: str = "auto"  # auto | oracle | wizard
    buffs: list[BuffSpec] = field(default_factory=list)
    heals: list[HealSpec] = field(default_factory=list)
    plugins: tuple[str, ...] = ()
    macros: dict[str, tuple[Intent, ...]] = field(default_factory=dict)


@dataclass
class PanelConfig:
    enabled: bool = True
    host: str = "127.0.0.1"
    port: int = 8080
    token: str = ""
    open_browser: bool = False


@dataclass
class NluConfig:
    enabled: bool = True
    ollama: bool = False
    ollama_host: str = "http://127.0.0.1:11434"
    ollama_model: str = "llama3.2"
    ollama_timeout: float = 3.0


@dataclass
class BotConfig:
    login_host: str = "127.0.0.1"
    login_port: int = 2106
    protocol: int = 746
    server: str = "acis"
    account: str = ""
    password: str = ""
    char_name: str = "TestBot"
    race: int = 0
    sex: int = 0
    class_id: int = 0
    hair_style: int = 0
    hair_color: int = 0
    face: int = 0
    start_mode: str = "fresh"  # fresh | test
    hunt: HuntConfig = field(default_factory=HuntConfig)
    party: PartyConfig = field(default_factory=PartyConfig)
    panel: PanelConfig = field(default_factory=PanelConfig)
    nlu: NluConfig = field(default_factory=NluConfig)
    log_level: str = "INFO"
    log_file: str = "logs/bot.log"



def _min_char_level(item: dict) -> int:
    if item.get("min_char_level") is not None:
        try:
            return int(item.get("min_char_level") or 0)
        except (TypeError, ValueError):
            return 0
    levels = item.get("levels") or []
    mins = []
    for lv in levels:
        if isinstance(lv, dict) and lv.get("min_char_level") is not None:
            try:
                mins.append(int(lv["min_char_level"]))
            except (TypeError, ValueError):
                pass
    return min(mins) if mins else 0


def _attack_from_item(item: dict, context: str = "attack") -> SkillSpec:
    if not isinstance(item, dict) or "id" not in item:
        raise ValueError(f"{context} должен содержать id умения")
    context = f"{context}[id={item['id']}]"
    auto = item.get("auto", True)
    priority = item.get("priority", 50)
    if type(auto) is not bool:
        raise ValueError(f"{context}.auto должен быть true или false")
    if type(priority) is not int:
        raise ValueError(f"{context}.priority должен быть целым числом")
    return SkillSpec(
        id=int(item["id"]), reuse_ms=int(item.get("reuse_ms", 4000)), min_char_level=_min_char_level(item),
        auto=auto, priority=priority,
        conditions=rotation_conditions(item.get("conditions"), context),
    )


def _buff_from_item(item: dict) -> BuffSpec:
    target = str(item.get("target") or "ONE").upper()
    return BuffSpec(
        id=int(item["id"]),
        duration_ms=int(item.get("duration_ms", 1_200_000)),
        reuse_ms=int(item.get("reuse_ms", 6000)),
        hit_time_ms=int(item.get("hit_time_ms", 4000)),
        cast_range=int(item.get("cast_range", 400 if target not in {"PARTY", "SELF"} else 0) or 0) or (
            0 if target in {"PARTY", "SELF"} else 400
        ),
        on_self=bool(item.get("self", item.get("on_self", True))),
        on_party=bool(item.get("party", item.get("on_party", True))),
        on_leader=bool(item.get("leader", item.get("on_leader", True))),
        auto=bool(item.get("auto", True)),
        priority=int(item.get("priority", 50)),
        name=str(item.get("name") or ""),
        target=target,
        min_char_level=_min_char_level(item),
    )


def _heal_from_item(item: dict) -> HealSpec:
    thr = item.get("hp_threshold_percent")
    return HealSpec(
        id=int(item["id"]),
        reuse_ms=int(item.get("reuse_ms", 10000)),
        hit_time_ms=int(item.get("hit_time_ms", 5000)),
        cast_range=int(item.get("cast_range", 600)),
        kind=str(item.get("kind") or "single"),
        auto=bool(item.get("auto", True)),
        priority=int(item.get("priority", 50)),
        name=str(item.get("name") or ""),
        hp_threshold_percent=int(thr) if thr is not None else None,
        min_char_level=_min_char_level(item),
    )



def _norm_start_mode(value) -> str:
    text = str(value or "fresh").strip().lower()
    if text in {"test", "prepare", "sql", "dev"}:
        return "test"
    return "fresh"


def _norm_learn_skills(value) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto_full", "autofull", "full", "auto"}:
        # "auto" из M6 = учить самим, но только в безопасном окне и не во время боя
        return "auto_full"
    # command / ask / пусто
    return "ask"


def _norm_quest_mode(value) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto", "auto_full", "full"}:
        return "auto"
    return "ask"


def _norm_shop_mode(value) -> str:
    text = str(value or "ask").strip().lower()
    if text in {"off", "false", "0", "no", "none"}:
        return "off"
    if text in {"auto", "auto_full", "autofull", "full"}:
        return "auto"
    return "ask"


def _norm_follow_mode(value: Any) -> str:
    text = str(value or "free").strip().lower()
    if text in {"target", "pawn", "bind", "привязка"}:
        return "target"
    return "free"


def _get(d: dict[str, Any], *keys, default=None):
    cur: Any = d
    for k in keys:
        if not isinstance(cur, dict) or k not in cur:
            return default
        cur = cur[k]
    return cur


def _shop_item_ids(raw: dict, key: str) -> list[int]:
    values = _get(raw, "party", key)
    if not isinstance(values, list):
        return []
    ids = set()
    for value in values:
        if isinstance(value, bool):
            continue
        try:
            item_id = int(str(value))
        except ValueError:
            continue
        if item_id > 0:
            ids.add(item_id)
    return sorted(ids)


def _shop_categories(raw: dict) -> list[str]:
    values = _get(raw, "party", "shop_sell_categories")
    if not isinstance(values, list):
        return []
    return [value for value in values if isinstance(value, str)]


def _warehouse_targets(raw: dict) -> dict[int, int]:
    targets = _get(raw, "party", "warehouse_withdraw_targets", default=None)
    if targets is None:
        return {}
    if not isinstance(targets, dict):
        raise ValueError("party.warehouse_withdraw_targets должен содержать пары ID и количества")
    result = {}
    for item_id, count in targets.items():
        if not str(item_id).isdecimal() or int(item_id) < 1 or type(count) is not int or not 0 < count < 1 << 31:
            raise ValueError("Неверный ID или количество в party.warehouse_withdraw_targets")
        result[int(item_id)] = count
    return result


def _load_panel(raw: dict) -> PanelConfig:
    host = str(_get(raw, "panel", "host", default="127.0.0.1") or "127.0.0.1").strip() or "127.0.0.1"
    try:
        port = int(_get(raw, "panel", "port", default=8080) or 8080)
    except (TypeError, ValueError):
        port = 8080
    if port < 1 or port > 65535:
        port = 8080
    return PanelConfig(
        enabled=bool(_get(raw, "panel", "enabled", default=True)),
        host=host,
        port=port,
        token=str(_get(raw, "panel", "token", default="") or "").strip(),
        open_browser=bool(_get(raw, "panel", "open_browser", default=False)),
    )


def _party_percent(raw: dict, key: str) -> int | None:
    value = _get(raw, "party", key, default=None)
    if value is not None and (type(value) is not int or not 0 <= value <= 100):
        raise ValueError(f"party.{key} должен быть целым числом от 0 до 100")
    return value


def _loot_selectors(raw: dict, key: str) -> list[int | str]:
    items = _get(raw, "hunt", key, default=None)
    if items is None:
        return []
    if not isinstance(items, list) or any(
        not ((type(item) is int and item > 0) or (isinstance(item, str) and item.strip())) for item in items
    ):
        raise ValueError(f"hunt.{key} должен содержать список ID, имён или типов предметов")
    return items


def _pet_config(raw: dict) -> PetConfig:
    settings = _get(raw, "hunt", "pet", default=None)
    if settings is None:
        return PetConfig()
    if not isinstance(settings, dict):
        raise ValueError("hunt.pet должен содержать настройки питомца")
    options = {}
    for key in ("enabled", "auto_summon"):
        value = settings.get(key, False)
        if type(value) is not bool:
            raise ValueError(f"hunt.pet.{key} должен быть true или false")
        options[key] = value
    for key in ("summon_item_id", "summon_skill_id", "food_item_id", "feed_below_percent"):
        limit = 100 if key == "feed_below_percent" else (1 << 31) - 1
        value = settings.get(key, getattr(PetConfig, key))
        if type(value) is not int or not 0 <= value <= limit:
            raise ValueError(f"Неверное значение hunt.pet.{key}")
        options[key] = value
    if options["summon_item_id"] and options["summon_skill_id"]:
        raise ValueError("Укажите предмет или навык призыва в hunt.pet")
    return PetConfig(**options)


def load_config(path: str | Path) -> BotConfig:
    raw = yaml.safe_load(Path(path).read_text(encoding="utf-8")) or {}
    plugins = _get(raw, "party", "plugins", default=[])
    if not isinstance(plugins, list) or any(
        not isinstance(name, str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,47}", name) for name in plugins
    ):
        raise ValueError("party.plugins должен содержать список имён файлов plugins без расширения")
    restart_at = _get(raw, "hunt", "restart_at", default="town")
    if restart_at not in ("town", "clan_hall", "castle"):
        raise ValueError("hunt.restart_at должен быть town, clan_hall или castle")
    pvp_policy = _get(raw, "hunt", "pvp_policy", default="ignore")
    if pvp_policy not in ("ignore", "retreat"):
        raise ValueError("hunt.pvp_policy должен быть ignore или retreat")
    allow_raid_bosses = _get(raw, "hunt", "allow_raid_bosses", default=False)
    if type(allow_raid_bosses) is not bool:
        raise ValueError("hunt.allow_raid_bosses должен быть true или false")
    mana_policy = str(_get(raw, "hunt", "mana_policy", default="auto")).strip().lower()
    if mana_policy not in {"auto", "balanced", "nuke", "reserve"}:
        raise ValueError("hunt.mana_policy должен быть auto, balanced, nuke или reserve")
    mana_reserve = _get(raw, "hunt", "mana_reserve_percent", default=None)
    if mana_reserve is not None and (type(mana_reserve) is not int or not 0 <= mana_reserve <= 100):
        raise ValueError("hunt.mana_reserve_percent должен быть целым числом от 0 до 100")
    buff_refresh = _get(raw, "party", "buff_refresh_seconds", default=5.0)
    if type(buff_refresh) not in {float, int} or buff_refresh < 0 or not isfinite(buff_refresh):
        raise ValueError("party.buff_refresh_seconds должен быть неотрицательным числом")
    sell_delay = _get(raw, "party", "shop_sell_after_minutes", default=0.0)
    if type(sell_delay) not in {float, int} or sell_delay < 0 or not isfinite(sell_delay):
        raise ValueError("party.shop_sell_after_minutes должен быть неотрицательным числом")
    skills = []
    for item in _get(raw, "hunt", "skills", default=[]) or []:
        skills.append(_attack_from_item(item, "hunt.skills"))
    hunt = HuntConfig(
        radius=int(_get(raw, "hunt", "radius", default=2000)),
        pickup=bool(_get(raw, "hunt", "pickup", default=True)),
        party_pickup=bool(_get(raw, "hunt", "party_pickup", default=False)),
        pickup_radius=int(_get(raw, "hunt", "pickup_radius", default=400)),
        sit_hp_percent=int(_get(raw, "hunt", "sit_hp_percent", default=30)),
        sit_mp_percent=int(_get(raw, "hunt", "sit_mp_percent", default=20)),
        stand_hp_percent=int(_get(raw, "hunt", "stand_hp_percent", default=80)),
        stand_mp_percent=int(_get(raw, "hunt", "stand_mp_percent", default=60)),
        attack_interval_ms=int(_get(raw, "hunt", "attack_interval_ms", default=800)),
        skills=skills,
        mana_policy=mana_policy,
        mana_reserve_percent=mana_reserve,
        loot_allow=_loot_selectors(raw, "loot_allow"),
        loot_ignore=_loot_selectors(raw, "loot_ignore"),
        loot_required=_loot_selectors(raw, "loot_required"),
        pet=_pet_config(raw),
        restart_at=restart_at,
        pvp_policy=pvp_policy,
        allow_raid_bosses=allow_raid_bosses,
        potion_hp_percent=(int(_get(raw, "hunt", "potion_hp_percent", default=0)) or None),
        escape_when_losing=bool(_get(raw, "hunt", "escape_when_losing", default=True)),
    )
    buffs = []
    for item in _get(raw, "party", "buffs", default=[]) or []:
        buffs.append(_buff_from_item(item))
    heals = []
    for item in _get(raw, "party", "heals", default=[]) or []:
        heals.append(_heal_from_item(item))
    nlu = NluConfig(
        enabled=bool(_get(raw, "nlu", "enabled", default=True)),
        ollama=bool(_get(raw, "nlu", "ollama", default=False)),
        ollama_host=str(_get(raw, "nlu", "ollama_host", default="http://127.0.0.1:11434") or "http://127.0.0.1:11434"),
        ollama_model=str(_get(raw, "nlu", "ollama_model", default="llama3.2") or "llama3.2"),
        ollama_timeout=float(_get(raw, "nlu", "ollama_timeout", default=3.0)),
    )
    party = PartyConfig(
        enabled=bool(_get(raw, "party", "enabled", default=False)),
        leader=str(_get(raw, "party", "leader", default="") or ""),
        auto_accept=bool(_get(raw, "party", "auto_accept", default=True)),
        follow_distance=int(_get(raw, "party", "follow_distance", default=150)),
        heal_hp_percent=int(_get(raw, "party", "heal_hp_percent", default=70)),
        heal_leader_hp_percent=_party_percent(raw, "heal_leader_hp_percent"),
        heal_self_hp_percent=_party_percent(raw, "heal_self_hp_percent"),
        heal_party_hp_percent=_party_percent(raw, "heal_party_hp_percent"),
        buff_refresh_seconds=float(buff_refresh),
        auto_heal=bool(_get(raw, "party", "auto_heal", default=True)),
        auto_buff=bool(_get(raw, "party", "auto_buff", default=True)),
        auto_assist=bool(_get(raw, "party", "auto_assist", default=False)),
        support_nuke=bool(_get(raw, "party", "support_nuke", default=False)),
        default_mode=str(_get(raw, "party", "default_mode", default="follow")),
        follow_mode=_norm_follow_mode(_get(raw, "party", "follow_mode", default="free")),
        role=str(_get(raw, "party", "role", default="") or ""),
        preset=str(_get(raw, "party", "preset", default="") or ""),
        critical_hp_percent=int(_get(raw, "party", "critical_hp_percent", default=25) or 25),
        learn_skills=_norm_learn_skills(_get(raw, "party", "learn_skills", default=_get(raw, "learn_skills", default="ask"))),
        learn_remind_minutes=int(_get(raw, "party", "learn_remind_minutes", default=5) or 5),
        learn_min_hp_percent=int(_get(raw, "party", "learn_min_hp_percent", default=50) or 50),
        learn_min_mp_percent=int(_get(raw, "party", "learn_min_mp_percent", default=20) or 20),
        learn_combat_timeout=int(_get(raw, "party", "learn_combat_timeout", default=8) or 8),
        shop_mode=_norm_shop_mode(_get(raw, "party", "shop_mode", default="ask")),
        shop_remind_minutes=int(_get(raw, "party", "shop_remind_minutes", default=5) or 5),
        shop_adena_reserve=int(_get(raw, "party", "shop_adena_reserve", default=10000) or 0),
        shop_buy_gear=bool(_get(raw, "party", "shop_buy_gear", default=True)),
        shop_min_hp_potion=int(_get(raw, "party", "shop_min_hp_potion", default=5) or 0),
        shop_target_hp_potion=int(_get(raw, "party", "shop_target_hp_potion", default=20) or 0),
        shop_min_mp_potion=int(_get(raw, "party", "shop_min_mp_potion", default=5) or 0),
        shop_target_mp_potion=int(_get(raw, "party", "shop_target_mp_potion", default=20) or 0),
        shop_min_shots=int(_get(raw, "party", "shop_min_shots", default=200) or 0),
        shop_target_shots=int(_get(raw, "party", "shop_target_shots", default=1000) or 0),
        shop_min_arrows=int(_get(raw, "party", "shop_min_arrows", default=200) or 0),
        shop_target_arrows=int(_get(raw, "party", "shop_target_arrows", default=1000) or 0),
        shop_min_soe=int(_get(raw, "party", "shop_min_soe", default=1) or 0),
        shop_target_soe=int(_get(raw, "party", "shop_target_soe", default=3) or 0),
        shop_min_blessed_soe=int(_get(raw, "party", "shop_min_blessed_soe", default=0) or 0),
        shop_target_blessed_soe=int(_get(raw, "party", "shop_target_blessed_soe", default=0) or 0),
        shop_sell_ids=_shop_item_ids(raw, "shop_sell_ids"),
        shop_sell_categories=_shop_categories(raw),
        shop_keep_ids=_shop_item_ids(raw, "shop_keep_ids"),
        shop_sell_after_minutes=float(sell_delay),
        shop_return_weight_percent=_party_percent(raw, "shop_return_weight_percent"),
        shop_return_slots_percent=_party_percent(raw, "shop_return_slots_percent"),
        warehouse_deposit_ids=_shop_item_ids(raw, "warehouse_deposit_ids"),
        warehouse_withdraw_targets=_warehouse_targets(raw),
        solo_level=bool(_get(raw, "party", "solo_level", default=True)),
        solo_level_diff=int(_get(raw, "party", "solo_level_diff", default=6) or 6),
        quest_mode=_norm_quest_mode(_get(raw, "party", "quest_mode", default="ask")),
        quest_remind_minutes=int(_get(raw, "party", "quest_remind_minutes", default=5) or 5),
        quest_prefer=str(_get(raw, "party", "quest_prefer", default="auto") or "auto"),
        buffs=buffs,
        heals=heals,
        plugins=tuple(plugins),
        macros=parse_macros(_get(raw, "party", "macros", default={})),
    )
    server = str(raw.get("server", "acis")).strip().lower()
    if server not in ("acis", "mobius"):
        raise ValueError("server должен быть acis или mobius")
    protocol = int(_get(raw, "game", "protocol", default=746))
    if server == "mobius" and protocol != 746:
        raise ValueError("Mobius Interlude QA требует протокол 746")
    return BotConfig(
        server=server,
        login_host=str(_get(raw, "login", "host", default="127.0.0.1")),
        login_port=int(_get(raw, "login", "port", default=2106)),
        protocol=protocol,
        account=str(_get(raw, "account", "login", default="") or ""),
        password=str(_get(raw, "account", "password", default="") or ""),
        char_name=str(_get(raw, "character", "name", default="TestBot")),
        race=int(_get(raw, "character", "race", default=0)),
        sex=int(_get(raw, "character", "sex", default=0)),
        class_id=int(_get(raw, "character", "class_id", default=0)),
        hair_style=int(_get(raw, "character", "hair_style", default=0)),
        hair_color=int(_get(raw, "character", "hair_color", default=0)),
        face=int(_get(raw, "character", "face", default=0)),
        start_mode=_norm_start_mode(_get(raw, "start_mode", default="fresh")),
        hunt=hunt,
        party=party,
        panel=_load_panel(raw),
        nlu=nlu,
        log_level=str(_get(raw, "logging", "level", default="INFO")),
        log_file=str(_get(raw, "logging", "file", default="logs/bot.log")),
    )
