"""Загрузка квестов профессий из Codex YAML и путей смены класса."""

from __future__ import annotations

import json
from collections.abc import Sequence
from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path

import yaml

from l2bot.data.datapack import xml_entry
from l2bot.data.races import is_healer_role
from l2bot.data.spawns import spawn_search_points

_CODEX = Path(__file__).resolve().parent / "codex"
_QUEST_YAML_LOADER = getattr(yaml, "CSafeLoader", yaml.SafeLoader)


@dataclass
class QuestNpc:
    id: int
    name: str
    role: str = ""
    x: int = 0
    y: int = 0
    z: int = 0


@dataclass
class QuestItem:
    id: int
    name: str = ""
    count: int = 1
    from_mob_ids: tuple[int, ...] = ()
    optional: bool = False
    from_any_of: bool = False


@dataclass
class QuestStep:
    id: str
    type: str
    npc_id: int = 0
    cond_from: int | str = 0
    cond_to: int | str | None = None
    dialog_start: str = ""
    dialog_bypass: str = ""
    dialog: str = ""
    mob_ids: list[int] = field(default_factory=list)
    drop_items: list[QuestItem] = field(default_factory=list)
    give_items: list[QuestItem] = field(default_factory=list)
    take_items: list[QuestItem] = field(default_factory=list)
    script_spawns: list[int] = field(default_factory=list)
    notes: str = ""
    dialog_via: list[str] = field(default_factory=list)
    prerequisites: dict = field(default_factory=dict)
    script_spawn_points: list[tuple[int, int, int, int]] = field(default_factory=list)
    change_script: str = ""
    optional: bool = False
    skip_if_has_mark_item_id: int = 0
    requires_owner_kill: bool = False
    hunt_approach: tuple[int, int, int] | None = None
    recipe_scroll_id: int = 0
    give_any_item_ids: tuple[int, ...] = ()
    completed_dialog_text: str = ""
    summon_duel_active_item_id: int = 0
    opening_control_skill_id: int = 0
    required_damage_skill_id: int = 0
    guard_mob_ids: tuple[int, ...] = ()
    reuse_open_dialog: bool = False
    swap_weapon_in_combat: bool = False

    @property
    def is_class_change(self) -> bool:
        return self.type == "class_change" or bool(self.change_script) or self.id == "change_class"


@dataclass
class ProfessionQuest:
    quest_id: int
    slug: str
    script: str
    name: str
    name_ru: str
    profession_level: int
    source_class_ids: list[int]
    target_class_id: int
    min_level: int
    mark_item_id: int
    npcs: dict[int, QuestNpc]
    steps: list[QuestStep]
    notes: str = ""
    script_mob_ids: set[int] = field(default_factory=set)

    def npc(self, npc_id: int) -> QuestNpc | None:
        return self.npcs.get(int(npc_id))

    def display(self) -> str:
        return self.name_ru or self.name


@dataclass
class ClassChangePath:
    key: str
    source_class_id: int
    target_class_id: int
    path_quest_id: int
    mark_item_id: int
    race: str
    min_level: int
    profession_level: int
    target_class: str = ""
    dialog_pages: dict[int, str] = field(default_factory=dict)
    target_slug: str = ""
    change_script: str = ""
    required_quest_ids: tuple[int, ...] = ()
    mark_item_ids: tuple[int, ...] = ()


# High Priest / мастера, которые реально меняют первую профессию (Asterios 30154 — только справка).
FIRST_CLASS_MASTERS = (
    (30289, -12784, 121709, -2952, "Raymond"),   # Gludio
    (30037, -78982, 150830, -3033, "Levian"),    # Gludin
    (30070, 15795, 142347, -2680, "Sylvain"),    # Dion
)


def cond_from_flags(flags: int, *, plain: bool = False) -> int:
    """Decode a quest condition. Mobius uses a plain rank unless the high bit is set."""
    value = int(flags)
    if plain and not (value & 0x80000000):
        return value
    return (value & 0x7FFFFFFF).bit_length()


def _items(raw) -> list[QuestItem]:
    out: list[QuestItem] = []
    for e in raw or []:
        if not isinstance(e, dict) or not e.get("id"):
            continue
        out.append(QuestItem(
            id=int(e["id"]), name=str(e.get("name") or ""), count=int(e.get("count") or 1),
            from_mob_ids=tuple(int(mob) for mob in e.get("from_mob_ids") or ()),
            optional=bool(e.get("optional")), from_any_of=bool(e.get("from_any_of")),
        ))
    return out


def _cond(val) -> int | str:
    if val is None or val == "":
        return 0
    if isinstance(val, int):
        return val
    text = str(val).strip()
    if text.isdigit():
        return int(text)
    return text


def _load_quest(path: Path) -> ProfessionQuest:
    raw = yaml.load(path.read_text(encoding="utf-8"), Loader=_QUEST_YAML_LOADER) or {}
    routes = _dialog_routes().get(str(raw.get("quest_id")), {})
    npcs: dict[int, QuestNpc] = {}
    for n in raw.get("npcs") or []:
        if not n or not n.get("id"):
            continue
        spawn = (n.get("spawns") or [{}])[0] or {}
        nid = int(n["id"])
        npcs[nid] = QuestNpc(
            id=nid,
            name=str(n.get("name") or nid),
            role=str(n.get("role") or ""),
            x=int(spawn.get("x") or 0),
            y=int(spawn.get("y") or 0),
            z=int(spawn.get("z") or 0),
        )
    steps: list[QuestStep] = []
    for i, s in enumerate(raw.get("steps") or []):
        if not s:
            continue
        approach = s.get("hunt_approach")
        steps.append(
            QuestStep(
                id=str(s.get("id") or f"step{i}"),
                type=str(s.get("type") or "talk"),
                npc_id=int(s.get("npc_id") or 0),
                cond_from=_cond(s.get("cond_from")),
                cond_to=_cond(s.get("cond_to")) if s.get("cond_to") is not None else None,
                dialog_start=str(s.get("dialog_start") or ""),
                dialog_bypass=str(s.get("dialog_bypass") or ""),
                dialog=str(s.get("dialog") or ""),
                mob_ids=[int(m) for m in (s.get("mob_ids") or [])],
                drop_items=_items(s.get("drop_items")),
                give_items=_items(s.get("give_items")),
                take_items=_items(s.get("take_items")),
                script_spawns=[int(m) for m in (s.get("script_spawns") or [])],
                notes=str(s.get("notes") or ""),
                dialog_via=list(dict.fromkeys([
                    *(str(page) for page in s.get("dialog_via") or s.get("dialog_sequence") or ()),
                    *routes.get(s.get("id"), ()),
                ])),
                prerequisites=dict(s.get("prerequisites") or {}),
                script_spawn_points=[
                    (int(point["id"]), int(point["x"]), int(point["y"]), int(point["z"]))
                    for point in s.get("script_spawn_points") or ()
                ],
                change_script=str(s.get("change_script") or ""),
                optional=bool(s.get("optional")),
                skip_if_has_mark_item_id=int(s.get("skip_if_has_mark_item_id") or 0),
                requires_owner_kill=bool(s.get("requires_owner_kill")),
                hunt_approach=(int(approach["x"]), int(approach["y"]), int(approach["z"])) if approach else None,
                recipe_scroll_id=int(s.get("recipe_scroll_id") or 0),
                give_any_item_ids=tuple(int(item_id) for item_id in s.get("give_any_item_ids") or ()),
                completed_dialog_text=str(s.get("completed_dialog_text") or ""),
                summon_duel_active_item_id=int(s.get("summon_duel_active_item_id") or 0),
                opening_control_skill_id=int(s.get("opening_control_skill_id") or 0),
                required_damage_skill_id=int(s.get("required_damage_skill_id") or 0),
                guard_mob_ids=tuple(int(mob) for mob in s.get("guard_mob_ids") or ()),
                reuse_open_dialog=bool(s.get("reuse_open_dialog")),
                swap_weapon_in_combat=bool(s.get("swap_weapon_in_combat")),
            )
        )
    script = str(raw.get("html_dir") or raw.get("java_file") or path.stem)
    script = script.replace(".java", "")
    return ProfessionQuest(
        quest_id=int(raw.get("quest_id") or 0),
        slug=str(raw.get("slug") or path.stem),
        script=script,
        name=str(raw.get("name") or path.stem),
        name_ru=str(raw.get("name_ru") or raw.get("name") or path.stem),
        profession_level=int(raw.get("profession_level") or 1),
        source_class_ids=[int(c) for c in (raw.get("source_class_ids") or [])],
        target_class_id=int(raw.get("target_class_id") or 0),
        min_level=int(raw.get("min_level") or 0),
        mark_item_id=int(raw.get("mark_item_id") or 0),
        npcs=npcs,
        steps=steps,
        notes=str(raw.get("notes") or ""),
        script_mob_ids={int(mob["id"]) for mob in raw.get("mobs") or () if mob.get("spawn_mode") == "script"},
    )


@lru_cache(maxsize=1)
def _dialog_routes() -> dict:
    path = _CODEX / "quest_dialog_routes.json"
    return json.loads(path.read_text(encoding="utf-8")) if path.is_file() else {}


@lru_cache(maxsize=1)
def load_quests() -> dict[int, ProfessionQuest]:
    folder = _CODEX / "quests"
    out: dict[int, ProfessionQuest] = {}
    if not folder.is_dir():
        return out
    for path in sorted(folder.glob("*.yaml")):
        q = _load_quest(path)
        if q.quest_id:
            out[q.quest_id] = q
    return out


@lru_cache(maxsize=1)
def scripted_quest_mob_ids() -> frozenset[int]:
    return frozenset(mob_id for quest in load_quests().values() for mob_id in quest.script_mob_ids)


@lru_cache(maxsize=2)
def quest_item_ids(*, include_exchanges: bool = True) -> frozenset[int]:
    ids: set[int] = set()
    for quest in load_quests().values():
        if quest.mark_item_id:
            ids.add(quest.mark_item_id)
        for step in quest.steps:
            ids.update(item.id for item in step.drop_items)
            if include_exchanges:
                ids.update(item.id for item in (*step.give_items, *step.take_items))
    return frozenset(ids)


@lru_cache(maxsize=1)
def load_class_paths() -> list[ClassChangePath]:
    path = _CODEX / "class_change_paths.json"
    if not path.is_file():
        return []
    raw = json.loads(path.read_text(encoding="utf-8"))
    out: list[ClassChangePath] = []
    for level_key, rows in raw.items():
        prof = 1 if "1" in str(level_key) else 2
        for row in rows or []:
            out.append(
                ClassChangePath(
                    key=str(row.get("key") or ""),
                    source_class_id=int(row.get("source_class_id") or 0),
                    target_class_id=int(row.get("target_class_id") or 0),
                    path_quest_id=int(row.get("path_quest_id") or 0),
                    mark_item_id=int(row.get("mark_item_id") or 0),
                    race=str(row.get("race") or ""),
                    min_level=int(row.get("min_level") or 0),
                    profession_level=int(row.get("profession_level") or prof),
                    target_class=str(row.get("target_class") or ""),
                    dialog_pages={int(npc): str(page) for npc, page in (row.get("dialog_pages") or {}).items()},
                    target_slug=str(row.get("target_slug") or ""),
                    change_script=str(row.get("change_script") or "").removesuffix(".java"),
                    required_quest_ids=tuple(int(qid) for qid in row.get("required_quest_ids") or ()),
                    mark_item_ids=tuple(int(item) for item in row.get("mark_item_ids") or ()),
                )
            )
    return out


def class_change_path(target_class_id: int) -> ClassChangePath | None:
    return next((path for path in load_class_paths() if path.target_class_id == int(target_class_id) and path.key), None)


def change_token(target_class_id: int) -> str:
    path = class_change_path(target_class_id)
    return path.key if path else ""


def second_class_paths(class_id: int) -> list[ClassChangePath]:
    return [
        path for path in load_class_paths()
        if path.profession_level == 2 and path.source_class_id == class_id
    ]


def common_mark_ids(paths: Sequence[ClassChangePath]) -> set[int]:
    return set.intersection(*(set(path.mark_item_ids) for path in paths)) if paths else set()


def pick_second_class_path(
    paths: Sequence[ClassChangePath], prefer: str, held_marks: set[int],
) -> ClassChangePath | None:
    pref = prefer.strip().casefold()
    if not paths:
        return None
    source_path = class_change_path(paths[0].source_class_id)
    if source_path and pref == source_path.key.casefold():
        pref = ""
    configured = next((path for path in paths if pref in {path.key.casefold(), path.target_slug}), None)
    if configured:
        return configured
    if len(paths) == 1:
        return paths[0]
    complete = [path for path in paths if path.mark_item_ids and held_marks.issuperset(path.mark_item_ids)]
    if complete:
        return complete[0] if len(complete) == 1 else None
    distinguishing = held_marks - common_mark_ids(paths)
    supported = [path for path in paths if distinguishing.intersection(path.mark_item_ids)]
    return supported[0] if len(supported) == 1 else None


def pick_profession_quest(class_id: int, *, role: str = "", prefer: str = "auto") -> ProfessionQuest | None:
    """Первая профессия по классу. Для Elven Mystic (25): целитель → Q409, иначе Q408."""
    quests = load_quests()
    cid = int(class_id or 0)
    pref = (prefer or "auto").strip().lower()
    first_paths = [
        path for path in load_class_paths() if path.profession_level == 1 and path.source_class_id == cid
    ]
    for path in first_paths:
        if pref in {path.key.casefold(), path.target_slug, str(path.path_quest_id)}:
            return quests.get(path.path_quest_id)
    for path in first_paths:
        if any(pref == second.target_slug for second in second_class_paths(path.target_class_id)):
            return quests.get(path.path_quest_id)
    if cid == 25:
        if pref in {"oracle", "eo", "409", "healer"} or (pref in {"auto", ""} and is_healer_role(cid, role)):
            return quests.get(409)
        if pref in {"wizard", "ew", "408", "mage", "nuker", "elven_wizard"}:
            return quests.get(408)
        if pref == "elven_oracle":
            return quests.get(409)
        return quests.get(409 if is_healer_role(cid, role) else 408)
    # если уже на первой профессии — ищем вторую
    second = [q for q in quests.values() if q.profession_level == 2 and cid in q.source_class_ids]
    if second:
        return second[0]
    first = [q for q in quests.values() if q.profession_level == 1 and cid in q.source_class_ids]
    if not first:
        return None
    if len(first) == 1:
        return first[0]
    if is_healer_role(cid, role):
        heal = [q for q in first if q.quest_id in {409, 407, 406} or "oracle" in q.slug or "cleric" in q.slug]
        if heal:
            return heal[0]
    return first[0]


def nearest_class_master(x: int, y: int) -> tuple[int, int, int, int, str] | None:
    if not FIRST_CLASS_MASTERS:
        return None
    npc_id, mx, my, mz, name = min(FIRST_CLASS_MASTERS, key=lambda t: (t[1] - x) ** 2 + (t[2] - y) ** 2)
    return npc_id, mx, my, mz, name


def class_change_master(
    quest: ProfessionQuest, path: ClassChangePath, origin: tuple[int, int, int]
) -> QuestNpc | None:
    if quest.quest_id == 409:
        master = nearest_class_master(origin[0], origin[1])
        if master:
            npc_id, x, y, z, name = master
            return QuestNpc(npc_id, name, "change", x, y, z)
    candidates = []
    for npc_id in path.dialog_pages:
        npc = quest.npc(npc_id)
        if npc and (npc.x or npc.y):
            candidates.append(npc)
        elif points := spawn_search_points({npc_id}, origin):
            entry = xml_entry("npcs", npc_id)
            name = entry.get("name", f"NPC {npc_id}") if entry is not None else f"NPC {npc_id}"
            if npc:
                name = npc.name
            candidates.append(QuestNpc(npc_id, name, "change", *points[0]))
    return min(
        candidates,
        key=lambda npc: (npc.x - origin[0]) ** 2 + (npc.y - origin[1]) ** 2 + (npc.z - origin[2]) ** 2,
        default=None,
    )
