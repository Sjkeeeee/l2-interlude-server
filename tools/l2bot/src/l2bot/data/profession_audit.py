"""Офлайн-сверка YAML квестов 2-й профессии со скриптами и датапаком aCis.

Модуль не меняет поведение бота. Его используют tools/audit_second_profession_quests.py
и tests/test_second_profession_audit.py.
"""
from __future__ import annotations

import os
import re
from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path
from typing import Any

import yaml

from l2bot.data.datapack import datapack_xml_dir, xml_entry, xml_sets
from l2bot.data.spawns import spawn_search_points

REPO = Path(__file__).resolve().parents[3]
QUEST_YAML = Path(__file__).resolve().parent / "codex" / "quests"
CLASS_PATHS = Path(__file__).resolve().parent / "codex" / "class_change_paths.json"
def _acis_reference_paths() -> tuple[Path, Path]:
    """Resolve the optional fixture without changing other tests' environment."""
    default_root = REPO / "server" / "acis"
    data_setting = os.environ.get("L2_DATAPACK", "").strip()
    if data_setting:
        data = Path(data_setting).expanduser()
        if data.name == "xml":
            data = data.parent
        elif (data / "data").is_dir():
            data = data / "data"
    else:
        data = default_root / "aCis_datapack" / "data"

    java_setting = os.environ.get("L2_ACIS_GAMESERVER", "").strip()
    if java_setting:
        server = Path(java_setting).expanduser()
    elif data_setting and data.parent.name == "aCis_datapack":
        server = data.parent.parent / "aCis_gameserver"
    else:
        server = default_root / "aCis_gameserver"
    java = server if server.name == "java" else server / "java"
    return java / "net" / "sf" / "l2j" / "gameserver", data


ACIS_JAVA, ACIS_DATA = _acis_reference_paths()
JAVA_QUEST_DIR = ACIS_JAVA / "scripting" / "quest"
SECOND_CLASS_CHANGE = ACIS_JAVA / "scripting" / "script" / "feature" / "SecondClassChange.java"
CLASS_ID_JAVA = ACIS_JAVA / "enums" / "actors" / "ClassId.java"
HTML_QUEST_DIR = ACIS_DATA / "html" / "script" / "quest"
MAX_CHANCE = 1_000_000
SECOND_QUEST_IDS = range(211, 234)
# Соседний рейд считается риском, если спаун ближе этого расстояния (XY).
RAID_NEAR_DISTANCE = 2000
# Точка YAML считается подтверждённой, если совпадает со spawnlist в этом радиусе.
SPAWN_MATCH_DISTANCE = 250

_CONST_RE = re.compile(
    r"private\s+static\s+final\s+int\s+([A-Z][A-Z0-9_]*)\s*=\s*([A-Z][A-Z0-9_]*|\d+)\s*;"
)
_ADD_IDS_RE = re.compile(r"add(QuestStart|TalkId|MyDying|Attacked|Decayed)\((.*?)\);", re.S)
_DROP_RE = re.compile(
    r"dropItems(Always)?\s*\(\s*(\w+)\s*,\s*(\w+)\s*,\s*(\d+)\s*,\s*(\d+)\s*(?:,\s*(\d+))?\s*\)"
)
_SET_COND_RE = re.compile(r"st\.setCond\((\d+)\)")
_LEVEL_LT_RE = re.compile(r"getLevel\(\)\s*<\s*(\d+)")
_REWARD_RE = re.compile(r"rewardExpAndSp\(\s*\w+\s*,\s*(\d+)\s*,\s*(\d+)\s*\)")
_GIVE_RE = re.compile(r"giveItems\(\s*\w+\s*,\s*(\w+)\s*,\s*(-?\d+)\s*\)")
_TAKE_RE = re.compile(r"takeItems\(\s*\w+\s*,\s*(\w+)\s*,\s*(-?\d+)\s*\)")
_EVENT_RE = re.compile(r'event\.equalsIgnoreCase\(\s*"([^"]+)"\s*\)')
_HTML_RE = re.compile(r'"(\d{5}-[0-9a-zA-Z]+\.htm)"')
_CLASSES_PUT_RE = re.compile(
    r'CLASSES\.put\(\s*"([A-Z]+)"\s*,\s*new\s+int\[\]\s*\{([^}]+)\}\s*\)',
    re.S,
)


@dataclass
class JavaDrop:
    item_id: int
    count: int
    needed: int
    chance_raw: int
    always: bool
    mob_ids: tuple[int, ...]
    last_hit_only: bool
    cond: int | None = None


@dataclass
class JavaQuest:
    quest_id: int
    name: str
    path: Path
    constants: dict[str, int]
    start_npcs: set[int]
    talk_npcs: set[int]
    kill_npcs: set[int]
    class_names: list[str]
    class_ids: list[int]
    min_level: int
    mid_level_checks: list[tuple[int, str]]
    mark_item_id: int
    reward_exp: int
    reward_sp: int
    item_ids: set[int]
    drops: list[JavaDrop]
    conds: set[int]
    events: set[str]
    html_pages: set[str]
    uses_party_credit: bool
    last_hit_only: bool
    add_spawn_ids: set[int]


@dataclass
class Issue:
    quest_id: int
    severity: str  # error, warning, info
    kind: str
    message: str

    def as_tuple(self) -> tuple:
        return self.quest_id, self.severity, self.kind, self.message


@dataclass
class QuestAudit:
    quest_id: int
    name: str
    slug: str
    status: str  # correct / fixed / missing / needs_live_check
    steps: list[dict[str, Any]] = field(default_factory=list)
    issues: list[Issue] = field(default_factory=list)
    risks: list[str] = field(default_factory=list)
    last_hit: str = ""
    notes: list[str] = field(default_factory=list)


def repo_root() -> Path:
    return REPO


@lru_cache(maxsize=1)
def parse_class_ids() -> dict[str, int]:
    text = CLASS_ID_JAVA.read_text(encoding="utf-8", errors="ignore")
    body = text.split("{", 1)[1]
    names: dict[str, int] = {}
    idx = 0
    for match in re.finditer(r"^\s*([A-Z][A-Z0-9_]*)\s*\(", body, re.M):
        names[match.group(1)] = idx
        idx += 1
    return names


@lru_cache(maxsize=1)
def parse_second_class_change() -> dict[str, dict[str, Any]]:
    text = _strip_comments(SECOND_CLASS_CHANGE.read_text(encoding="utf-8", errors="ignore"))
    constants: dict[str, int] = {}
    for name, value in _CONST_RE.findall(text):
        constants[name] = int(value) if value.isdigit() else constants.get(value, 0)
    out: dict[str, dict[str, Any]] = {}
    for key, body in _CLASSES_PUT_RE.findall(text):
        raw = [tok.strip() for tok in body.split(",") if tok.strip()]
        nums: list[int] = []
        for tok in raw:
            nums.append(int(tok) if tok.isdigit() else constants[tok])
        # 0 = newClass, 1 = reqClass, 2 = reqRace, 7/8/9 = marks
        out[key] = {
            "key": key,
            "target_class_id": nums[0],
            "source_class_id": nums[1],
            "race_ordinal": nums[2],
            "mark_item_ids": (nums[7], nums[8], nums[9]),
            "dialog_pages": nums[3:7],
            "denied_page": nums[10],
        }
    return out


def _resolve(token: str, constants: dict[str, int]) -> int | None:
    token = token.strip()
    if token.isdigit() or (token.startswith("-") and token[1:].isdigit()):
        return int(token)
    return constants.get(token)


def _strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    text = re.sub(r"//.*?$", "", text, flags=re.M)
    return text


def _ids_from_call(args: str, constants: dict[str, int]) -> set[int]:
    out: set[int] = set()
    for tok in re.split(r"[,\s]+", args):
        if not tok:
            continue
        val = _resolve(tok, constants)
        if val is not None:
            out.add(val)
    return out


def _method_body(text: str, signature: str) -> str:
    idx = text.find(signature)
    if idx < 0:
        return ""
    brace = text.find("{", idx)
    if brace < 0:
        return ""
    depth = 0
    for i, ch in enumerate(text[brace:], brace):
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[brace + 1 : i]
    return text[brace + 1 :]


def _cond_near(fragment: str) -> int | None:
    matches = re.findall(r"(?:st\.getCond\(\)|cond)\s*==\s*(\d+)", fragment)
    if matches:
        return int(matches[-1])
    # cond < N / cond >= N are weaker; ignore for drop association
    return None


def _call_args(text: str, start: int) -> str | None:
    """Аргументы вызова, начиная с '(' в позиции start."""
    if start >= len(text) or text[start] != "(":
        return None
    depth = 0
    for i, ch in enumerate(text[start:], start):
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return text[start + 1 : i]
    return None


def _split_args(args: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    current: list[str] = []
    for ch in args:
        if ch in "(<":
            depth += 1
        elif ch in ")>":
            depth = max(0, depth - 1)
        if ch == "," and depth == 0:
            parts.append("".join(current).strip())
            current = []
        else:
            current.append(ch)
    if current:
        parts.append("".join(current).strip())
    return parts


def _item_tokens(expr: str, constants: dict[str, int], arrays: dict[str, tuple[int, ...]]) -> list[int]:
    """Разбирает id предмета, в том числе тернарный оператор и имя массива."""
    ids: list[int] = []
    # ternary: (cond) ? A : B
    if "?" in expr and ":" in expr:
        for tok in re.findall(r"[A-Z][A-Z0-9_]*|\d+", expr):
            if tok in arrays:
                ids.extend(arrays[tok])
            else:
                val = _resolve(tok, constants)
                if val is not None and val not in (0, 57) and (val >= 100 or tok.isdigit()):
                    # skip small ints that are clearly not items (counts, conds)
                    if val >= 100:
                        ids.append(val)
        # unique preserve
        return list(dict.fromkeys(ids))
    val = _resolve(expr, constants)
    if val is not None:
        return [val]
    if expr in arrays:
        return list(arrays[expr])
    return []


def _loop_array_items(body: str, var: str, arrays: dict[str, tuple[int, ...]]) -> list[int]:
    match = re.search(rf"for\s*\(\s*int\s+{re.escape(var)}\s*:\s*(\w+)\s*\)", body)
    if match and match.group(1) in arrays:
        return list(arrays[match.group(1)])
    return []


def _drops_in_fragment(
    body: str,
    constants: dict[str, int],
    last_hit_only: bool,
    mobs: tuple[int, ...],
    arrays: dict[str, tuple[int, ...]] | None = None,
) -> list[JavaDrop]:
    arrays = arrays or {}
    out: list[JavaDrop] = []
    chance_hint = 500_000 if re.search(r"Rnd\.nextBoolean\s*\(", body) else None
    for match in re.finditer(r"dropItems(Always)?\s*\(", body):
        args = _call_args(body, match.end() - 1)
        if not args:
            continue
        parts = _split_args(args)
        if len(parts) < 4:
            continue
        item_ids = _item_tokens(parts[1], constants, arrays)
        if not item_ids:
            item_ids = _loop_array_items(body, parts[1], arrays)
        if not item_ids:
            continue
        count = _resolve(parts[2], constants)
        needed = _resolve(parts[3], constants)
        always = bool(match.group(1))
        chance = MAX_CHANCE
        if not always and len(parts) >= 5:
            ch = _resolve(parts[4], constants)
            if ch is not None:
                chance = ch
        if count is None:
            count = 1
        if needed is None:
            needed = 0
        for item_id in item_ids:
            if item_id in (0, 57):
                continue
            out.append(JavaDrop(
                item_id=item_id,
                count=count,
                needed=needed,
                chance_raw=chance,
                always=always or chance >= MAX_CHANCE,
                mob_ids=mobs,
                last_hit_only=last_hit_only,
                cond=_cond_near(body),
            ))
    for match in re.finditer(r"giveItems\s*\(", body):
        args = _call_args(body, match.end() - 1)
        if not args:
            continue
        parts = _split_args(args)
        if len(parts) < 3:
            continue
        item_ids = _item_tokens(parts[1], constants, arrays)
        if not item_ids:
            item_ids = _loop_array_items(body, parts[1], arrays)
        count = _resolve(parts[2], constants) or 1
        chance = chance_hint or MAX_CHANCE
        for item_id in item_ids:
            if item_id in (0, 57):
                continue
            out.append(JavaDrop(
                item_id=item_id,
                count=count,
                needed=count,
                chance_raw=chance,
                always=chance >= MAX_CHANCE,
                mob_ids=mobs,
                last_hit_only=last_hit_only,
                cond=_cond_near(body),
            ))
    return out


def _transient_conds(text: str) -> set[int]:
    """cond, который сразу перезаписывается (setCond(4); setCond(5);)."""
    transient: set[int] = set()
    positions = [(m.start(), int(m.group(1))) for m in _SET_COND_RE.finditer(text)]
    for i, (pos, value) in enumerate(positions[:-1]):
        nxt_pos, _nxt = positions[i + 1]
        between = text[pos:nxt_pos]
        # тот же блок: нет новых if/else/case между двумя setCond
        if nxt_pos - pos < 80 and not re.search(r"\b(if|else|case|switch)\b", between[between.find(";") + 1 :]):
            transient.add(value)
    return transient


def _cond_matches(yaml_cond, java_fragment_cond: int | None, body: str) -> bool:
    if java_fragment_cond is None:
        return True
    try:
        yc = int(yaml_cond)
    except (TypeError, ValueError):
        return True
    if yc == java_fragment_cond:
        return True
    # «cond == 15 || cond == 16»
    allowed = {int(n) for n in re.findall(r"(?:st\.getCond\(\)|cond)\s*==\s*(\d+)", body)}
    return yc in allowed


def parse_java_quest(path: Path) -> JavaQuest:
    raw = path.read_text(encoding="utf-8", errors="ignore")
    text = _strip_comments(raw)
    constants: dict[str, int] = {}
    for name, value in _CONST_RE.findall(text):
        resolved = int(value) if value.isdigit() else constants.get(value)
        if resolved is not None:
            constants[name] = resolved
    array_consts: dict[str, tuple[int, ...]] = {}
    for name, body in re.findall(
        r"private\s+static\s+final\s+int\[\]\s+([A-Z][A-Z0-9_]*)\s*=\s*\{([^}]+)\}",
        text,
    ):
        ids = []
        for tok in re.split(r"[+,\s]+", body):
            if not tok:
                continue
            val = _resolve(tok, constants)
            if val is not None:
                ids.append(val)
        if ids:
            array_consts[name] = tuple(ids)
    quest_id_m = re.search(r"super\(\s*(\d+)\s*,\s*\"([^\"]+)\"\s*\)", text)
    quest_id = int(quest_id_m.group(1)) if quest_id_m else 0
    name = quest_id_m.group(2) if quest_id_m else path.stem
    start_npcs: set[int] = set()
    talk_npcs: set[int] = set()
    kill_npcs: set[int] = set()
    for kind, args in _ADD_IDS_RE.findall(text):
        ids = _ids_from_call(args, constants)
        if kind == "QuestStart":
            start_npcs |= ids
        elif kind == "TalkId":
            talk_npcs |= ids
        elif kind == "MyDying":
            kill_npcs |= ids
    created = ""
    on_talk = _method_body(text, "public String onTalk")
    if "case CREATED" in on_talk:
        created = on_talk.split("case CREATED", 1)[1]
        # cut at next case STARTED / default of the state switch if possible
        cut = re.search(r"\bcase STARTED\b|\bcase COMPLETED\b", created)
        if cut:
            created = created[: cut.start()]
    class_names = re.findall(r"ClassId\.([A-Z][A-Z0-9_]*)", created)
    class_map = parse_class_ids()
    class_ids = list(dict.fromkeys(class_map[n] for n in class_names if n in class_map))
    start_levels = [int(n) for n in _LEVEL_LT_RE.findall(created)]
    min_level = min(start_levels) if start_levels else 0
    mid_level_checks: list[tuple[int, str]] = []
    for match in _LEVEL_LT_RE.finditer(on_talk):
        # skip the CREATED start-level check itself
        if match.start() < (on_talk.find("case CREATED") + len(created) if "case CREATED" in on_talk else -1):
            if match.group(0) in created and int(match.group(1)) in start_levels:
                continue
        mid_level_checks.append((int(match.group(1)), "onTalk"))
    reward_exp = reward_sp = 0
    rewards = _REWARD_RE.findall(text)
    if rewards:
        reward_exp, reward_sp = int(rewards[0][0]), int(rewards[0][1])
    mark_item_id = 0
    for key in constants:
        if key.startswith("MARK_OF_"):
            mark_item_id = constants[key]
            break
    item_ids: set[int] = set()
    set_items = re.search(r"setItemsIds\((.*?)\);", text, re.S)
    declared_items: set[int] = set()
    if set_items:
        declared_items |= _ids_from_call(set_items.group(1), constants)
    for tok, _cnt in _GIVE_RE.findall(text) + _TAKE_RE.findall(text):
        val = _resolve(tok, constants)
        if val is not None and val not in (0, 57):
            item_ids.add(val)
    item_ids |= declared_items
    if mark_item_id:
        item_ids.add(mark_item_id)
    # Предметы, которые только объявлены в setItemsIds и нигде не выдаются/забираются, не требуем в YAML.
    used_tokens = _GIVE_RE.findall(text) + _TAKE_RE.findall(text) + [(m, "0") for m in re.findall(r"dropItems(?:Always)?\s*\([^,]+,\s*(\w+)", text)]
    used_items: set[int] = set()
    for tok, _cnt in used_tokens:
        val = _resolve(tok, constants)
        if val is not None and val not in (0, 57):
            used_items.add(val)
    if mark_item_id:
        used_items.add(mark_item_id)
    unused_declared = declared_items - used_items
    item_ids -= unused_declared

    dying = _method_body(text, "public void onMyDying")
    uses_party = bool(re.search(
        r"getPartyMembers|getRandomPartyMember|getPartyMembersState|getRandomPartyMemberState",
        dying,
    ))
    last_hit_only = (not uses_party) and bool(dying.strip())
    # Associate drops with surrounding switch cases
    drops: list[JavaDrop] = []
    if dying:
        parts = re.split(r"\bcase\s+", dying)
        chunks: list[tuple[set[int], str]] = []
        header = parts[0]
        if "dropItems" in header or "giveItems" in header:
            chunks.append((set(), header))
        for part in parts[1:]:
            label, _, body = part.partition(":")
            ids = _ids_from_call(label.replace(",", " "), constants)
            chunks.append((ids, body))
        for mobs, body in chunks:
            for drop in _drops_in_fragment(body, constants, last_hit_only, tuple(sorted(mobs)), array_consts):
                drops.append(drop)
    add_spawn_ids: set[int] = set()
    for args in re.findall(r"addSpawn\((.*?)\)", text, re.S):
        tokens = [t.strip() for t in args.split(",") if t.strip()]
        if tokens:
            val = _resolve(tokens[0], constants)
            if val is not None:
                add_spawn_ids.add(val)
    conds = {int(n) for n in _SET_COND_RE.findall(text)}
    conds -= _transient_conds(text)
    conds |= {int(n) for n in re.findall(r"(?:st\.getCond\(\)|cond)\s*==\s*(\d+)", text)}
    events = set(_EVENT_RE.findall(text))
    html_pages = set(_HTML_RE.findall(text))
    return JavaQuest(
        quest_id=quest_id,
        name=name,
        path=path,
        constants=constants,
        start_npcs=start_npcs,
        talk_npcs=talk_npcs,
        kill_npcs=kill_npcs,
        class_names=class_names,
        class_ids=class_ids,
        min_level=min_level,
        mid_level_checks=mid_level_checks,
        mark_item_id=mark_item_id,
        reward_exp=reward_exp,
        reward_sp=reward_sp,
        item_ids=item_ids,
        drops=drops,
        conds=conds,
        events=events,
        html_pages=html_pages,
        uses_party_credit=uses_party,
        last_hit_only=last_hit_only,
        add_spawn_ids=add_spawn_ids,
    )


@lru_cache(maxsize=1)
def load_java_quests() -> dict[int, JavaQuest]:
    out: dict[int, JavaQuest] = {}
    for path in sorted(JAVA_QUEST_DIR.glob("Q2*.java")):
        m = re.match(r"Q(2\d\d)_", path.name)
        if not m:
            continue
        qid = int(m.group(1))
        if qid not in SECOND_QUEST_IDS:
            continue
        parsed = parse_java_quest(path)
        out[parsed.quest_id or qid] = parsed
    return out


def load_yaml_quests() -> dict[int, dict[str, Any]]:
    out: dict[int, dict[str, Any]] = {}
    for path in sorted(QUEST_YAML.glob("q*.yaml")):
        data = yaml.load(path.read_text(encoding="utf-8"), Loader=getattr(yaml, "CSafeLoader", yaml.SafeLoader)) or {}
        qid = int(data.get("quest_id") or 0)
        if qid:
            data["_path"] = path
            out[qid] = data
    return out


@lru_cache(maxsize=1)
def raid_spawns() -> list[tuple[int, str, int, int, int, int]]:
    """(npc_id, name, level, x, y, z) для RaidBoss/GrandBoss из spawnlist."""
    xml = datapack_xml_dir()
    if xml is None:
        return []
    raids: list[tuple[int, str, int, int, int, int]] = []
    # Собираем id рейдов из npc xml через уже известный индекс спаунов — фильтр по типу.
    from l2bot.data.spawns import _spawn_index

    index = _spawn_index(xml)
    for npc_id, points in index.items():
        entry = xml_entry("npcs", npc_id)
        if entry is None:
            continue
        values = xml_sets(entry)
        typ = values.get("type", "")
        if typ not in {"RaidBoss", "GrandBoss"}:
            continue
        name = entry.attrib.get("name") or str(npc_id)
        try:
            level = int(values.get("level", "0"))
        except ValueError:
            level = 0
        for x, y, z in points:
            raids.append((npc_id, name, level, x, y, z))
    return raids


def _xy_dist(a: tuple[int, int], b: tuple[int, int]) -> float:
    return ((a[0] - b[0]) ** 2 + (a[1] - b[1]) ** 2) ** 0.5


def _nearest_spawn(npc_id: int, point: tuple[int, int, int]) -> tuple[tuple[int, int, int] | None, float]:
    pts = spawn_search_points({npc_id}, point)
    if not pts:
        # search globally from origin too, in case origin biases nothing
        pts = spawn_search_points({npc_id}, (0, 0, 0))
    if not pts:
        return None, float("inf")
    x, y, z = point
    best = min(pts, key=lambda p: (p[0] - x) ** 2 + (p[1] - y) ** 2 + (p[2] - z) ** 2)
    dist = ((best[0] - x) ** 2 + (best[1] - y) ** 2 + (best[2] - z) ** 2) ** 0.5
    return best, dist


def _yaml_item_ids(data: dict[str, Any]) -> set[int]:
    ids: set[int] = set()
    if data.get("mark_item_id"):
        ids.add(int(data["mark_item_id"]))
    for item in (data.get("rewards") or {}).get("items") or ():
        if item.get("id"):
            ids.add(int(item["id"]))
    for step in data.get("steps") or ():
        for key in ("give_items", "take_items", "drop_items"):
            for item in step.get(key) or ():
                if item.get("id"):
                    ids.add(int(item["id"]))
    return ids


def _yaml_npc_ids(data: dict[str, Any], *, include_change: bool = True) -> set[int]:
    ids: set[int] = set()
    for npc in data.get("npcs") or ():
        if not npc.get("id"):
            continue
        if not include_change and npc.get("role") == "change":
            continue
        ids.add(int(npc["id"]))
    for step in data.get("steps") or ():
        if step.get("npc_id"):
            ids.add(int(step["npc_id"]))
    return ids


def _yaml_mob_ids(data: dict[str, Any]) -> set[int]:
    ids: set[int] = set()
    for mob in data.get("mobs") or ():
        if mob.get("id"):
            ids.add(int(mob["id"]))
    for step in data.get("steps") or ():
        for mid in step.get("mob_ids") or ():
            ids.add(int(mid))
        for item in step.get("drop_items") or ():
            for mid in item.get("from_mob_ids") or ():
                ids.add(int(mid))
    return ids


def _yaml_conds(data: dict[str, Any]) -> set[int]:
    conds: set[int] = set()
    for step in data.get("steps") or ():
        for key in ("cond_from", "cond_to"):
            val = step.get(key)
            if isinstance(val, int):
                conds.add(val)
            elif isinstance(val, str) and val.isdigit():
                conds.add(int(val))
    return conds


def _issue(qid: int, severity: str, kind: str, message: str) -> Issue:
    return Issue(qid, severity, kind, message)


def audit_quest(data: dict[str, Any], java: JavaQuest | None) -> QuestAudit:
    qid = int(data.get("quest_id") or 0)
    audit = QuestAudit(
        quest_id=qid,
        name=str(data.get("name") or ""),
        slug=str(data.get("slug") or ""),
        status="correct",
    )
    if java is None:
        audit.status = "missing"
        audit.issues.append(_issue(qid, "error", "missing_java", "Нет Java-скрипта aCis"))
        return audit

    # --- metadata ---
    if data.get("name") and data["name"] != java.name:
        audit.issues.append(_issue(qid, "warning", "name", f"YAML name={data['name']!r} Java={java.name!r}"))
    if int(data.get("min_level") or 0) != java.min_level and java.min_level:
        audit.issues.append(_issue(
            qid, "error", "min_level",
            f"YAML min_level={data.get('min_level')} Java start level={java.min_level}",
        ))
    if int(data.get("mark_item_id") or 0) != java.mark_item_id and java.mark_item_id:
        audit.issues.append(_issue(
            qid, "error", "mark",
            f"YAML mark={data.get('mark_item_id')} Java mark={java.mark_item_id}",
        ))
    rewards = data.get("rewards") or {}
    if rewards.get("exp") and int(rewards["exp"]) != java.reward_exp:
        audit.issues.append(_issue(
            qid, "error", "reward_exp",
            f"YAML exp={rewards.get('exp')} Java={java.reward_exp}",
        ))
    if rewards.get("sp") and int(rewards["sp"]) != java.reward_sp:
        audit.issues.append(_issue(
            qid, "error", "reward_sp",
            f"YAML sp={rewards.get('sp')} Java={java.reward_sp}",
        ))
    yaml_classes = [int(c) for c in data.get("source_class_ids") or ()]
    if java.class_ids and sorted(yaml_classes) != sorted(java.class_ids):
        audit.issues.append(_issue(
            qid, "error", "source_class_ids",
            f"YAML {sorted(yaml_classes)} Java {sorted(java.class_ids)} ({java.class_names})",
        ))

    # mid-level checks should appear as step prerequisites
    yaml_prereq_levels = set()
    for step in data.get("steps") or ():
        prereq = step.get("prerequisites") or {}
        if prereq.get("min_level"):
            yaml_prereq_levels.add(int(prereq["min_level"]))
    for level, where in java.mid_level_checks:
        if level not in yaml_prereq_levels and level != java.min_level:
            audit.issues.append(_issue(
                qid, "warning", "mid_level",
                f"Java требует уровень {level} ({where}), в prerequisites шагов этого нет",
            ))

    # --- NPC / mob sets ---
    yaml_talk = _yaml_npc_ids(data, include_change=False)
    java_npcs = java.start_npcs | java.talk_npcs
    missing_npcs = java_npcs - yaml_talk
    extra_npcs = yaml_talk - java_npcs
    # Мастера 2-й профессии живут в SecondClassChange, не в квестовом скрипте.
    change_npcs = set()
    for npc in data.get("npcs") or ():
        if npc.get("role") == "change" and npc.get("id"):
            change_npcs.add(int(npc["id"]))
    for step in data.get("steps") or ():
        for opt in step.get("class_change_options") or ():
            if opt.get("npc_id"):
                change_npcs.add(int(opt["npc_id"]))
    extra_npcs -= change_npcs
    if missing_npcs:
        audit.issues.append(_issue(qid, "error", "npc_missing", f"В YAML нет NPC из Java: {sorted(missing_npcs)}"))
    if extra_npcs:
        audit.issues.append(_issue(
            qid, "warning", "npc_extra",
            f"В YAML есть NPC, которых нет в addTalkId/addQuestStart: {sorted(extra_npcs)}",
        ))

    yaml_mobs = _yaml_mob_ids(data)
    missing_mobs = java.kill_npcs - yaml_mobs
    extra_mobs = yaml_mobs - java.kill_npcs - java.add_spawn_ids
    if missing_mobs:
        audit.issues.append(_issue(qid, "error", "mob_missing", f"В YAML нет мобов из addMyDying: {sorted(missing_mobs)}"))
    # extra world mobs that are not killed and not spawned by the script are suspicious
    if extra_mobs:
        audit.issues.append(_issue(
            qid, "warning", "mob_extra",
            f"В YAML есть мобы вне addMyDying/addSpawn: {sorted(extra_mobs)}",
        ))

    # --- items ---
    yaml_items = _yaml_item_ids(data)
    # Java setItemsIds are quest items; marks may be rewarded after exit
    missing_items = java.item_ids - yaml_items
    if missing_items:
        audit.issues.append(_issue(
            qid, "error", "item_missing",
            f"Предметы из Java не отражены в YAML: {sorted(missing_items)}",
        ))

    # --- conds ---
    yaml_conds = _yaml_conds(data)
    missing_conds = java.conds - yaml_conds
    if missing_conds:
        audit.issues.append(_issue(
            qid, "warning", "cond_missing",
            f"cond из Java нет в шагах YAML: {sorted(missing_conds)}",
        ))

    # --- events / dialogs ---
    yaml_events: set[str] = set()
    yaml_html: set[str] = set()
    for step in data.get("steps") or ():
        for key in ("dialog_start", "dialog_bypass", "dialog"):
            val = step.get(key)
            if val:
                yaml_events.add(str(val))
                yaml_html.add(str(val))
        for page in step.get("dialog_via") or step.get("dialog_sequence") or ():
            yaml_events.add(str(page))
            yaml_html.add(str(page))
    missing_events = java.events - yaml_events
    if missing_events:
        audit.issues.append(_issue(
            qid, "warning", "event_missing",
            f"onAdvEvent страницы нет в YAML: {sorted(missing_events)}",
        ))

    html_dir = HTML_QUEST_DIR / str(data.get("html_dir") or java.path.stem)
    if not html_dir.is_dir():
        audit.issues.append(_issue(qid, "warning", "html_dir", f"Нет папки HTML {html_dir.name}"))
    else:
        present = {p.name for p in html_dir.glob("*.htm*")}
        missing_html = (java.html_pages | {p for p in yaml_html if p.endswith(".htm")}) - present
        # some events are not file names (spawn_xxx)
        missing_html = {p for p in missing_html if p.endswith(".htm")}
        if missing_html:
            audit.issues.append(_issue(
                qid, "warning", "html_missing",
                f"Нет HTML-файлов: {sorted(missing_html)}",
            ))

    # --- drops ---
    yaml_drops: list[dict[str, Any]] = []
    for step in data.get("steps") or ():
        if step.get("type") != "kill" and not step.get("drop_items"):
            continue
        for item in step.get("drop_items") or ():
            rec = {
                "id": int(item["id"]),
                "count": int(item.get("count") or 1),
                "per_kill": int(item.get("per_kill") or item.get("count") or 1) if item.get("per_kill") else int(item.get("count") or 1),
                "chance_raw": int(item["chance_raw"]) if item.get("chance_raw") is not None else None,
                "from_mob_ids": tuple(int(m) for m in (item.get("from_mob_ids") or step.get("mob_ids") or ())),
                "cond_from": step.get("cond_from"),
                "step": step.get("id"),
                "last_hit_only": item.get("last_hit_only", step.get("last_hit_only")),
            }
            yaml_drops.append(rec)
        info = {
            "id": step.get("id"),
            "type": step.get("type"),
            "cond_from": step.get("cond_from"),
            "cond_to": step.get("cond_to"),
            "npc_id": step.get("npc_id"),
            "mob_ids": step.get("mob_ids") or [],
            "drops": len(step.get("drop_items") or []),
            "optional": bool(step.get("optional")),
        }
        audit.steps.append(info)

    # If we didn't already append all steps above, add remaining non-kill later
    seen_step_ids = {s["id"] for s in audit.steps}
    for step in data.get("steps") or ():
        if step.get("id") in seen_step_ids:
            continue
        audit.steps.append({
            "id": step.get("id"),
            "type": step.get("type"),
            "cond_from": step.get("cond_from"),
            "cond_to": step.get("cond_to"),
            "npc_id": step.get("npc_id"),
            "mob_ids": step.get("mob_ids") or [],
            "drops": len(step.get("drop_items") or []),
            "optional": bool(step.get("optional")),
        })

    def drop_key(item_id: int, mobs: tuple[int, ...]) -> tuple:
        return (item_id, tuple(sorted(mobs)))

    java_by_item: dict[int, list[JavaDrop]] = {}
    for drop in java.drops:
        java_by_item.setdefault(drop.item_id, []).append(drop)

    for ydrop in yaml_drops:
        candidates = java_by_item.get(ydrop["id"], [])
        if not candidates:
            audit.issues.append(_issue(
                qid, "error", "drop_unknown",
                f"Шаг {ydrop['step']}: предмет {ydrop['id']} есть в YAML, но dropItems в Java не найден",
            ))
            continue
        # prefer mob overlap
        match = None
        for cand in candidates:
            if not cand.mob_ids or not ydrop["from_mob_ids"] or set(cand.mob_ids) & set(ydrop["from_mob_ids"]):
                match = cand
                break
        if match is None:
            match = candidates[0]
        if ydrop["from_mob_ids"] and match.mob_ids and set(ydrop["from_mob_ids"]) != set(match.mob_ids):
            # from_any_of / subset of a group can be ok if subset
            if not set(ydrop["from_mob_ids"]).issubset(set(match.mob_ids)) and not set(match.mob_ids).issubset(set(ydrop["from_mob_ids"])):
                audit.issues.append(_issue(
                    qid, "error", "drop_mobs",
                    f"Шаг {ydrop['step']} item {ydrop['id']}: YAML мобы {list(ydrop['from_mob_ids'])} Java {list(match.mob_ids)}",
                ))
        if ydrop["count"] not in (match.needed, match.count) and match.needed not in (0, ydrop["count"]):
            audit.issues.append(_issue(
                qid, "error", "drop_count",
                f"Шаг {ydrop['step']} item {ydrop['id']}: YAML count={ydrop['count']} Java count={match.count} needed={match.needed}",
            ))
        yaml_chance = ydrop["chance_raw"]
        if yaml_chance is None:
            if not match.always and match.chance_raw < MAX_CHANCE:
                audit.issues.append(_issue(
                    qid, "error", "drop_chance_missing",
                    f"Шаг {ydrop['step']} item {ydrop['id']}: в YAML нет chance_raw, в Java chance={match.chance_raw} "
                    f"({match.chance_raw / MAX_CHANCE:.0%})",
                ))
        elif yaml_chance != match.chance_raw:
            audit.issues.append(_issue(
                qid, "error", "drop_chance",
                f"Шаг {ydrop['step']} item {ydrop['id']}: YAML chance_raw={yaml_chance} Java={match.chance_raw}",
            ))
        if match.cond is not None and ydrop["cond_from"] not in (match.cond, str(match.cond)):
            # Часто в Java «cond == 15 || cond == 16»; last-cond парсера тогда равен 16.
            if ydrop["cond_from"] not in java.conds and str(ydrop["cond_from"]) not in {str(c) for c in java.conds}:
                audit.issues.append(_issue(
                    qid, "warning", "drop_cond",
                    f"Шаг {ydrop['step']} item {ydrop['id']}: YAML cond_from={ydrop['cond_from']} Java cond=={match.cond}",
                ))

    yaml_drop_ids = {d["id"] for d in yaml_drops}
    for drop in java.drops:
        if drop.item_id in yaml_drop_ids or drop.item_id in yaml_items:
            # Промежуточный giveItems (конвертация 10 кусков в 1 предмет) уже есть в YAML как give/take.
            continue
        audit.issues.append(_issue(
            qid, "error", "drop_missing",
            f"Java drop item {drop.item_id} с мобов {list(drop.mob_ids)} chance={drop.chance_raw} "
            f"needed={drop.needed} нет в YAML drop_items",
        ))

    # --- last hit ---
    if java.last_hit_only:
        audit.last_hit = "last_hit_only (checkPlayerState у убийцы)"
        audit.risks.append("Зачёт убийства только тому, кто нанёс смертельный удар (не пати).")
    elif java.uses_party_credit:
        audit.last_hit = "party credit"
        audit.risks.append("Квест может засчитать убийство любому члену пати в радиусе.")
    else:
        audit.last_hit = "нет onMyDying / не разобрано"

    # --- spawns ---
    xml = datapack_xml_dir()
    if xml is not None:
        for group, kind in ((data.get("npcs") or (), "npc"), (data.get("mobs") or (), "mob")):
            for entry in group:
                eid = int(entry.get("id") or 0)
                if not eid:
                    continue
                mode = entry.get("spawn_mode")
                if mode == "script":
                    continue
                for spawn in entry.get("spawns") or ():
                    if spawn.get("x") is None:
                        continue
                    point = (int(spawn["x"]), int(spawn["y"]), int(spawn["z"]))
                    nearest, dist = _nearest_spawn(eid, point)
                    if nearest is None:
                        # script-only world typo?
                        if eid in java.add_spawn_ids or mode == "script":
                            continue
                        audit.issues.append(_issue(
                            qid, "warning", "spawn_missing",
                            f"{kind} {eid} {entry.get('name')}: точка {point} не найдена в spawnlist",
                        ))
                    elif dist > SPAWN_MATCH_DISTANCE:
                        audit.issues.append(_issue(
                            qid, "warning", "spawn_offset",
                            f"{kind} {eid} {entry.get('name')}: YAML {point} ближайший spawnlist {nearest} Δ={dist:.0f}",
                        ))
                    fname = spawn.get("file")
                    if fname:
                        fpath = xml / "spawnlist" / str(fname)
                        if not fpath.is_file():
                            audit.issues.append(_issue(
                                qid, "warning", "spawn_file",
                                f"{kind} {eid}: нет файла spawnlist/{fname}",
                            ))

        # raid proximity for world mobs and talk npcs with coords
        raids = raid_spawns()
        points: list[tuple[str, int, int, int, int]] = []
        for entry in (data.get("mobs") or ()) + (data.get("npcs") or ()):
            eid = int(entry.get("id") or 0)
            for spawn in entry.get("spawns") or ():
                if spawn.get("x") is None:
                    continue
                points.append((str(entry.get("name") or eid), eid, int(spawn["x"]), int(spawn["y"]), int(spawn["z"])))
        seen_raid: set[tuple[int, int]] = set()
        for label, eid, x, y, z in points:
            for rid, rname, rlevel, rx, ry, rz in raids:
                if rid == eid:
                    continue
                d = _xy_dist((x, y), (rx, ry))
                if d <= RAID_NEAR_DISTANCE and (eid, rid) not in seen_raid:
                    seen_raid.add((eid, rid))
                    audit.risks.append(
                        f"Рядом с {label} ({eid}) рейд {rname} id={rid} ур.{rlevel} на ~{d:.0f} (XY), "
                        f"рейд {rx},{ry},{rz}."
                    )

    # multi-zone collection
    spawn_files = set()
    for entry in data.get("mobs") or ():
        for spawn in entry.get("spawns") or ():
            if spawn.get("file"):
                spawn_files.add(spawn["file"])
    kill_steps = [s for s in data.get("steps") or () if s.get("type") == "kill"]
    if len(spawn_files) >= 3 and len(kill_steps) >= 2:
        audit.risks.append(f"Сбор трофеев в нескольких зонах ({len(spawn_files)} файлов спауна, {len(kill_steps)} боевых шагов).")
    total_needed = 0
    for step in kill_steps:
        for item in step.get("drop_items") or ():
            total_needed += int(item.get("count") or 0)
    if total_needed >= 30:
        audit.risks.append(f"Большой объём сбора: суммарно {total_needed} трофеев по YAML.")

    errors = [i for i in audit.issues if i.severity == "error"]
    warnings = [i for i in audit.issues if i.severity == "warning"]
    if errors:
        audit.status = "needs_fix"
    elif any(w.kind in {"spawn_offset", "spawn_missing", "html_missing", "drop_cond", "mid_level"} for w in warnings):
        audit.status = "needs_live_check"
    else:
        # Риски (рейд рядом, last-hit, большой сбор) не делают данные неверными.
        audit.status = "correct"
    return audit


def audit_class_paths(yaml_quests: dict[int, dict[str, Any]]) -> list[Issue]:
    import json
    issues: list[Issue] = []
    java_paths = parse_second_class_change()
    paths = json.loads(CLASS_PATHS.read_text(encoding="utf-8"))
    rows = paths.get("profession_level_2") or []
    java_keys = set(java_paths)
    yaml_keys = {row["key"] for row in rows}
    for key in sorted(java_keys - yaml_keys):
        issues.append(_issue(0, "error", "path_missing", f"В class_change_paths.json нет ключа {key} из SecondClassChange"))
    for key in sorted(yaml_keys - java_keys):
        issues.append(_issue(0, "error", "path_extra", f"В YAML-путях лишний ключ {key}, его нет в SecondClassChange"))
    class_ids = parse_class_ids()
    inv = {v: k for k, v in class_ids.items()}
    # All Interlude 2nd classes (profession level 2) must have a path
    second_ids = []
    # We don't have profession level in parse_class_ids; re-read quickly
    text = CLASS_ID_JAVA.read_text(encoding="utf-8", errors="ignore")
    body = text.split("{", 1)[1]
    idx = 0
    expected_targets: dict[int, str] = {}
    for match in re.finditer(
        r"^\s*([A-Z][A-Z0-9_]*)\s*\(\s*ClassRace\.([A-Z_]+)\s*,\s*ClassType\.[A-Z]+\s*,\s*(-?\d+)",
        body,
        re.M,
    ):
        name, race, level = match.group(1), match.group(2), int(match.group(3))
        if level == 2:
            expected_targets[idx] = name
        idx += 1
    yaml_targets = {int(row["target_class_id"]): row for row in rows}
    for cid, name in expected_targets.items():
        if cid not in yaml_targets:
            issues.append(_issue(0, "error", "class_missing", f"Нет пути 2-й профессии для {name} (id {cid})"))
    for row in rows:
        key = row["key"]
        java = java_paths.get(key)
        if not java:
            continue
        if int(row["source_class_id"]) != java["source_class_id"] or int(row["target_class_id"]) != java["target_class_id"]:
            issues.append(_issue(
                0, "error", "path_classes",
                f"{key}: YAML {row['source_class_id']}→{row['target_class_id']} "
                f"Java {java['source_class_id']}→{java['target_class_id']}",
            ))
        yaml_marks = tuple(int(x) for x in row.get("mark_item_ids") or ())
        if yaml_marks != java["mark_item_ids"]:
            issues.append(_issue(
                0, "error", "path_marks",
                f"{key}: YAML marks {yaml_marks} Java {java['mark_item_ids']}",
            ))
        req = tuple(int(x) for x in row.get("required_quest_ids") or ())
        if len(req) != 3:
            issues.append(_issue(0, "error", "path_quests", f"{key}: ожидаются 3 квеста, есть {req}"))
        else:
            # marks should match the three quests' mark_item_id in the same order
            quest_marks = []
            for qid in req:
                q = yaml_quests.get(qid)
                quest_marks.append(int(q["mark_item_id"]) if q else None)
            if tuple(quest_marks) != yaml_marks:
                issues.append(_issue(
                    0, "error", "path_quest_marks",
                    f"{key}: required_quest_ids {req} дают знаки {quest_marks}, а mark_item_ids={yaml_marks}",
                ))
        # dialog page vs SecondClassChange html numbers: stored as dialog_pages npc->page
        # checked loosely in quest YAML class_change_options
    # Quest YAML class_change_options vs Java
    for qid, data in yaml_quests.items():
        if int(data.get("profession_level") or 0) != 2:
            continue
        for step in data.get("steps") or ():
            for opt in step.get("class_change_options") or ():
                src, tgt = int(opt["source_class_id"]), int(opt["target_class_id"])
                marks = tuple(int(x) for x in (opt.get("required_item_ids") or ()))
                match = next((p for p in java_paths.values() if p["source_class_id"] == src and p["target_class_id"] == tgt), None)
                if not match:
                    issues.append(_issue(
                        qid, "error", "option_unknown",
                        f"class_change_options {src}→{tgt} нет в SecondClassChange",
                    ))
                    continue
                if marks and marks != match["mark_item_ids"]:
                    issues.append(_issue(
                        qid, "error", "option_marks",
                        f"class_change_options {src}→{tgt}: YAML marks {marks} Java {match['mark_item_ids']}",
                    ))
                npc_id = int(opt.get("npc_id") or 0)
                if npc_id:
                    # NPC must be in SecondClassChange talk list of the right group; we only check it is listed
                    if f"{npc_id}" not in SECOND_CLASS_CHANGE.read_text(encoding="utf-8", errors="ignore"):
                        # cheaper: cache later
                        issues.append(_issue(
                            qid, "warning", "option_npc",
                            f"NPC {npc_id} для {src}→{tgt} не найден в SecondClassChange.java",
                        ))
    return issues


def run_audit() -> tuple[list[QuestAudit], list[Issue]]:
    yaml_quests = load_yaml_quests()
    java_quests = load_java_quests()
    audits: list[QuestAudit] = []
    for qid in SECOND_QUEST_IDS:
        data = yaml_quests.get(qid)
        java = java_quests.get(qid)
        if data is None:
            audits.append(QuestAudit(
                quest_id=qid,
                name=java.name if java else "",
                slug="",
                status="missing",
                issues=[_issue(qid, "error", "missing_yaml", "Нет YAML квеста в codex/quests")],
            ))
            continue
        audits.append(audit_quest(data, java))
    path_issues = audit_class_paths({k: v for k, v in yaml_quests.items() if int(v.get("profession_level") or 0) == 2})
    return audits, path_issues


def render_markdown(audits: list[QuestAudit], path_issues: list[Issue]) -> str:
    lines = [
        "# Аудит квестов 2-й профессии (Grok parallel)",
        "",
        "Сверка YAML в `src/l2bot/data/codex/quests` со скриптами aCis",
        "`server/acis/aCis_gameserver/java/.../scripting/quest/Q211–Q233`, `SecondClassChange.java`,",
        "spawnlist и HTML датапака. Офлайн-проверка, без живого сервера.",
        "",
        "## Сводка",
        "",
        "| Квест | Название | Шагов | Статус | Ошибки | Предупреждения | Риски | Последний удар |",
        "|---|---|---:|---|---:|---:|---|---|",
    ]
    for a in audits:
        errors = sum(1 for i in a.issues if i.severity == "error")
        warns = sum(1 for i in a.issues if i.severity == "warning")
        risk = "; ".join(a.risks) if a.risks else "—"
        lines.append(
            f"| Q{a.quest_id} | {a.name} | {len(a.steps)} | {a.status} | {errors} | {warns} | {risk} | {a.last_hit or '—'} |"
        )
    lines += ["", "## Пути смены класса (SecondClassChange)", ""]
    if not path_issues:
        lines.append("Все 31 путь Interlude (human/elf/darkelf/orc/dwarf) есть, знаки и квесты совпадают с Java.")
    else:
        for issue in path_issues:
            lines.append(f"- **{issue.severity}** `{issue.kind}`: {issue.message}")
    lines += ["", "## Подробности по квестам", ""]
    for a in audits:
        lines.append(f"### Q{a.quest_id} — {a.name} ({a.status})")
        lines.append("")
        lines.append("| Шаг | Тип | cond | NPC/мобы | Комментарий |")
        lines.append("|---|---|---|---|---|")
        for step in a.steps:
            cond = f"{step.get('cond_from')}→{step.get('cond_to')}"
            who = f"npc {step['npc_id']}" if step.get("npc_id") else ""
            if step.get("mob_ids"):
                who = (who + " ").strip() + f"mobs {step['mob_ids']}"
            extra = "optional" if step.get("optional") else ""
            if step.get("drops"):
                extra = (extra + " " + f"drops={step['drops']}").strip()
            lines.append(f"| {step.get('id')} | {step.get('type')} | {cond} | {who or '—'} | {extra} |")
        if a.issues:
            lines.append("")
            lines.append("Находки:")
            for issue in a.issues:
                lines.append(f"- **{issue.severity}** `{issue.kind}`: {issue.message}")
        if a.risks:
            lines.append("")
            lines.append("Рискованные места:")
            for risk in a.risks:
                lines.append(f"- {risk}")
        lines.append("")
    return "\n".join(lines) + "\n"


def error_tuples(audits: list[QuestAudit], path_issues: list[Issue]) -> list[tuple]:
    out = []
    for a in audits:
        for issue in a.issues:
            if issue.severity == "error":
                out.append(issue.as_tuple())
    for issue in path_issues:
        if issue.severity == "error":
            out.append(issue.as_tuple())
    return out
