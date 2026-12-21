#!/usr/bin/env python3
"""Read-only XML/Java evidence inventory; static candidates, never a live verdict."""
from __future__ import annotations

import argparse
import csv
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from decimal import Decimal, InvalidOperation
from pathlib import Path

FAMILIES = (
    "SelfBuff", "Debuff", "Heal", "Sleep", "Root", "Suicide", "Teleport", "Grow",
    "Minions", "Clan", "Aggro", "Collision",
)
NAMES = {
    "SelfBuff": r"self.?buff|^buff$|^buffskill",
    "Debuff": r"debuff|cancel(?:buff)?|dispel",
    "Heal": r"heal|restor(?:ehp|ation)",
    "Sleep": r"sleep",
    "Root": r"root|hold",
    "Suicide": r"suicid|self.?destruct|self.?explosion",
    "Teleport": r"teleport|^escape$",
    "Grow": r"grow|grown|big.?body|spirit totem",
    "Minions": r"minion|createlist",
    "Clan": r"clan|socialaggro",
    "Aggro": r"aggro|^isAggressive$|hate",
    "Collision": r"collision|grow(?:radius|height)|grown",
}
MATCHERS = {k: re.compile(v, re.I) for k, v in NAMES.items()}
# Textual leads, not dates and not an assertion of origin. Example: NPCs may use
# a generic effect retained by Mobius independently of a later-named feature.
LATER = re.compile(r"agathion(?:id)?|kamaloka|hellbound|gracia(?:region|system)|kamael|istransform"
                   r"|high[_ -]?five|vitality[_ -]?(?:system|points|level)|transformation"
                   r"|dance_of_bladestorm|dance_of_alignment|song_of_elemental|song_of_windstorm", re.I)
LEGACY_FILES = {f"{start:05d}-{start+99:05d}.xml" for start in range(20000, 22300, 100) if start != 21900}
READ = re.compile(r'\b(get(?:Int|Long|Double|Float|Boolean|String|Object|List|Set|Enum|SkillHolder|MinionList|Byte|Short|Value)|contains(?:Key)?)\s*\(\s*"([^"]+)"\s*[,)]')
JAVA_TOKEN = re.compile(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/')
SLOT = re.compile(r"Skill0(\d+)_([A-Za-z]+(?:_[A-Za-z]+)*)$")
ID = re.compile(r"\d+$")
TOTEMS = {4089, 4090, 4091, 4092}
STRUCTURED = {
    "collision/radius@normal": ("collisionRadius", "getFCollisionRadius"),
    "collision/radius@grown": ("collisionRadiusGrown", "getCollisionRadiusGrown"),
    "collision/height@normal": ("collisionHeight", "getFCollisionHeight"),
    "collision/height@grown": ("collisionHeightGrown", "getCollisionHeightGrown"),
    "ai@aggroRange": ("aggroRange", "getAggroRange"),
    "ai@clanHelpRange": ("clanHelpRange", "getClanHelpRange"),
    "ai@isAggressive": ("isAggressive", "isAggressive"),
    "ai/clanList/clan": (None, "getClans"),
    "ai/clanList/ignoreNpcId": (None, "getIgnoreClanNpcIds"),
}
CSV_FIELDS = ["npc_id", "name", "type", "level", "xml", "families", "named_skills",
              "skilllist", "parameters", "spawn_entries", "enabled_spawn_entries",
              "grow_skills", "big_body_skills", "later_markers", "collision_normal_radius",
              "collision_grown_radius", "collision_normal_height", "collision_grown_height"]


def local(name: str) -> str:
    return name.rsplit("}", 1)[-1]


def elements(node, tag):
    return [child for child in node if local(child.tag).casefold() == tag.casefold()]


def integer(value):
    return int(value) if value and ID.fullmatch(value) else None


def tags(text):
    return {f for f, pattern in MATCHERS.items() if pattern.search(text)}


def later(text):
    return {m.group().casefold() for m in LATER.finditer(text)}


def compact(values):
    return "|".join(str(v) for v in sorted(set(values)))


def without_comments(src):
    return JAVA_TOKEN.sub(lambda m: re.sub(r"[^\n]", " ", m.group()) if m.group()[0] == "/" else m.group(), src)


def scalar_flags(key, value):
    if not value:
        return ["empty_value_candidate"]
    try:
        n = Decimal(value)
    except InvalidOperation:
        return ["invalid_numeric_candidate"] if re.search(r"radius|height", key, re.I) else []
    if not n.is_finite():
        return ["nonfinite_value_candidate"]
    flags = []
    if re.search(r"(?:collision|grow)(?:height|radius)|collision/(?:radius|height)", key, re.I):
        if n <= 0:
            flags.append("nonpositive_dimension_candidate")
    elif re.search(r"chance|prob(?:ability|ablity)?$", key, re.I):
        if n < 0:
            flags.append("negative_chance_verify_sentinel")
        elif n == 0:
            flags.append("zero_chance_check_defaults")
    return flags


class Evidence:
    def __init__(self, base: Path, keys: set[str]):
        self.files = sorted(set((base / "java").rglob("*.java")) |
                            set((base / "dist/game/data/scripts").rglob("*.java")))
        self.reads = defaultdict(set)
        self.dynamic_suffixes = set()
        self.symbols = defaultdict(set)
        self.loader = {}
        self.pipeline = defaultdict(list)
        self.slot_max = None
        self.category = {}
        aliases = {v[0] for v in STRUCTURED.values()}
        known_symbols = {v[1] for v in STRUCTURED.values()} | {
            "getAISkills", "getParameters", "getCollisionHeightGrown", "getCollisionRadiusGrown",
            "setCollisionRadius", "setCollisionHeight", "BIG_BODY", "MinionHolder"}
        symbol_regex = re.compile(r"\b(" + "|".join(sorted(known_symbols)) + r")\b")
        for path in self.files:
            label = path.relative_to(base).as_posix()
            src = without_comments(path.read_text(encoding="utf-8-sig"))
            # Parse getters once; retain both qualified and unqualified matches as
            # literal evidence, not proof that this is the same receiver.
            for lineno, line in enumerate(src.splitlines(), 1):
                for _, key in READ.findall(line):
                    if key in keys or key in aliases:
                        self.reads[key].add(f"{label}:{lineno}")
                for symbol in symbol_regex.findall(line):
                    if "(" in line and re.search(r"\b" + symbol + r"\s*\(", line):
                        # A declaration is not a consumer.
                        if re.search(r"\b(?:public|private|protected)\b[^=;]*\b" + symbol + r"\s*\(", line):
                            continue
                        self.symbols[symbol].add(f"{label}:{lineno}")
                    elif symbol in {"BIG_BODY", "MinionHolder"}:
                        self.symbols[symbol].add(f"{label}:{lineno}")
            anchor_checks = {
                "NpcData.java": {"npc_skilllist_to_skilldata": r"SkillData\.getInstance\(\)\.getSkill\(skillId, skillLevel\)",
                                 "npc_template_parameter_application": r"\.setParameters\(",
                                 "npc_template_ai_skill_list_build": r"\.setAISkillLists\("},
                "SkillData.java": {"skill_max_level_fallback": r"return _skillsByHash\.get\(getSkillHashCode\(skillId, maxLevel\)\)"},
                "Grow.java": {"grow_dimensions_update": r"npc\.setCollision(?:Radius|Height)\("},
                "AbstractNpcInfo.java": {"npc_packet_dimensions": r"buffer\.writeDouble\(_collision(?:Radius|Height)\)",
                                         "npc_packet_grow_mask": r"BIG_BODY|abnormalVisualEffect"},
                "EffectMasterHandler.java": {"grow_effect_registration": r"\bGrow\.class\b"},
                "Spawn.java": {"npc_spawn_privates_minions": r'getMinionList\("Privates"\)'},
                "AttackableAI.java": {"minion_assist": r"getMinionList\(\)\.onAssist\("},
                "Attackable.java": {"minion_member_or_leader_death": r"getMinionList\(\)\.on(?:Minion|Master)Die\("},
            }
            for anchor, pattern in anchor_checks.get(path.name, {}).items():
                for m in re.finditer(pattern, src):
                    self.pipeline[anchor].append(f"{label}:{src.count(chr(10), 0, m.start()) + 1}")
            if path.name == "NpcData.java":
                for role, token in {"params": 'case "parameters":', "named_skill": "new SkillHolder(",
                                    "minions": 'case "minions":', "skilllist": 'case "skilllist":',
                                    "collision": 'case "collision":', "ai": 'case "ai":'}.items():
                    at = src.find(token)
                    if at != -1:
                        self.loader[role] = f"{label}:{src.count(chr(10), 0, at) + 1}"
            if path.name == "AttackableAI.java":
                m = re.search(r"MAX_PARAMETERIZED_SKILL_SLOTS\s*=\s*(\d+)", src)
                if m:
                    self.slot_max = int(m.group(1))
                if re.search(r'getObject\(\s*"Skill0"\s*\+\s*slot\s*\+\s*"_ID"', src):
                    self.dynamic_suffixes.add("ID")
                if re.search(r'String\s+prefix\s*=\s*"Skill0"\s*\+\s*slot\s*\+\s*"_"', src):
                    self.dynamic_suffixes.update(re.findall(r"\bget\w+\(\s*prefix\s*\+\s*\"([^\"]+)\"", src))
                for m in re.finditer(r"getAISkills\(AISkillScope\.([A-Z]+)\)", src):
                    self.category[m.group(1)] = f"{label}:{src.count(chr(10), 0, m.start()) + 1}"

    def parameter_status(self, key):
        slot = SLOT.fullmatch(key)
        if (slot and self.slot_max and 1 <= int(slot.group(1)) <= self.slot_max
                and str(int(slot.group(1))) == slot.group(1) and slot.group(2) in self.dynamic_suffixes):
            return "recognized_dynamic_reader"
        if self.reads[key]:
            return "literal_reader_found_receiver_unverified"
        return "declared_no_literal_reader_found"


def audit(repo: Path):
    base = repo if (repo / "dist/game/data").is_dir() else repo / "L2J_Mobius_CT_0_Interlude"
    data = base / "dist/game/data"
    roots = {"npc": data / "stats/npcs", "skill": data / "stats/skills",
             "spawn": data / "spawns", "ai": data / "scripts/ai"}
    for kind, path in roots.items():
        if not path.is_dir():
            raise ValueError(f"{kind} XML root missing: {path}")
    docs = {}
    bad = []
    later_evidence = []
    for kind, directory in roots.items():
        docs[kind] = []
        for f in sorted(directory.rglob("*.xml")):
            label = f.relative_to(base).as_posix()
            try:
                docs[kind].append((label, ET.parse(f).getroot()))
            except ET.ParseError as exc:
                bad.append({"xml": label, "error": str(exc)})

    # definitions may have multiple declarations/custom override and may not be
    # loaded by the current config; union only for discovery.
    skills = defaultdict(list)
    for label, top in docs["skill"]:
        for node in elements(top, "skill"):
            sid = integer(node.get("id"))
            if sid is None:
                continue
            tok = {node.get("name", "")}
            for child in node.iter():
                if local(child.tag) == "effect" and child.get("name"):
                    tok.add(child.get("name"))
                elif local(child.tag).casefold() in {"abnormaltype", "abnormalvisualeffect", "targettype"}:
                    tok.add((child.text or "").strip())
                if local(child.tag).casefold() == "dispel" and child.text:
                    tok.add(child.text.strip())
            signal = sorted(set().union(*(later(t) for t in tok)))
            if signal:
                later_evidence.append({"scope": "skill", "id": sid, "xml": label, "markers": signal})
            skills[sid].append({"family": set().union(*(tags(t) for t in tok)),
                                "grow": "Grow" in tok, "big": "BIG_BODY" in tok,
                                "markers": set().union(*(later(t) for t in tok)), "xml": label,
                                "name": node.get("name", "")})
    targets = defaultdict(Counter)
    unresolved_spawns = []
    spawn_nodes = 0
    ai_refs = defaultdict(set)
    def walk_spawn(node, active=True):
        active = active and node.get("enabled", "true").casefold() != "false"
        if local(node.tag).casefold() == "npc":
            yield node, active
        for child in node:
            yield from walk_spawn(child, active)
    for label, top in docs["spawn"]:
        for node in top.iter():
            signal = sorted(later(local(node.tag) + " " + " ".join(f"{k} {v}" for k,v in node.attrib.items())))
            if signal:
                later_evidence.append({"scope": "spawn", "id": node.get("id"), "xml": label, "markers": signal})
        for node, enabled in walk_spawn(top):
            spawn_nodes += 1
            nid = integer(node.get("id"))
            if nid is None:
                unresolved_spawns.append({"xml": label, "id": node.get("id", "")})
            else:
                targets[nid]["all"] += 1
                targets[nid]["enabled"] += enabled
    for label, top in docs["ai"]:
        for node in top.iter():
            signal = sorted(later(local(node.tag) + " " + " ".join(f"{k} {v}" for k,v in node.attrib.items())))
            if signal:
                later_evidence.append({"scope": "ai", "id": node.get("id") or node.get("npcId"), "xml": label, "markers": signal})
            if local(node.tag).casefold() in {"npc", "minion"}:
                nid = integer(node.get("npcId") or node.get("id"))
                if nid is not None:
                    ai_refs[nid].add(label)

    declarations = []
    keys = set()
    for label, top in docs["npc"]:
        for node in elements(top, "npc"):
            nid = integer(node.get("id"))
            if nid is None:
                bad.append({"xml": label, "error": "non-numeric NPC ID"})
                continue
            declarations.append((nid, label, node))
            for p in elements(node, "parameters"):
                keys.update(n.get("name") for n in p if n.get("name"))
    evidence = Evidence(base, keys)
    rows, findings, param_index = [], [], defaultdict(lambda: {"rows": 0, "npc_ids": set(),
        "same_id_and_level_skilllist_npc": set(), "same_id_other_level_skilllist_npc": set(), "no_same_id_skilllist_npc": set()})
    family_ids = defaultdict(set)
    totem_ids = defaultdict(set)
    legacy_totem_ids = defaultdict(set)
    named_totem_ids = defaultdict(set)
    grow_scope_ids = defaultdict(set)
    totals = Counter()
    known_npcs = {d[0] for d in declarations}
    for nid, path, node in sorted(declarations, key=lambda x: (x[0], x[1])):
        param_rows, named, flat, memberships = [], {}, set(), set()
        markers = later(node.get("name", "") + " " + node.get("type", ""))
        for p in elements(node, "parameters"):
            for n in p:
                key = n.get("name")
                if not key:
                    continue
                tag = local(n.tag).casefold()
                raw = n.get("value", "") if tag == "param" else ""
                sid = integer(n.get("id")) if tag == "skill" else None
                related = tags(key) | tags(tag)
                memberships.update(related)
                markers.update(later(key) | later(raw))
                pdesc = param_index[key]
                pdesc["rows"] += 1
                pdesc["npc_ids"].add(nid)
                if sid is not None:
                    named[(key, sid)] = n.get("level", "")
                param_rows.append((key, raw, sid, related, tag))
        for sl in elements(node, "skillList"):
            for n in elements(sl, "skill"):
                sid = integer(n.get("id"))
                if sid is not None:
                    flat.add((sid, n.get("level", "")))
        legacy = Path(path).name in LEGACY_FILES and Path(path).parent == Path("dist/game/data/stats/npcs")
        raw_skill_ids = {k[1] for k in named} | {k[0] for k in flat}
        for s in ({k[1] for k in named} & TOTEMS):
            named_totem_ids[s].add(nid)
        if legacy:
            for s in raw_skill_ids & TOTEMS:
                legacy_totem_ids[s].add(nid)
        grow, big = set(), set()
        for sid in raw_skill_ids:
            if sid in TOTEMS:
                totem_ids[sid].add(nid)
            if sid not in skills:
                findings.append({"kind": "skill_definition_absent_in_scanned_xml", "npc_id": nid, "xml": path, "skill_id": sid})
            for skill in skills[sid]:
                memberships.update(skill["family"])
                markers.update(skill["markers"])
                if skill["grow"]:
                    grow.add(sid)
                if skill["big"]:
                    big.add(sid)

        collisions = {}
        for collision in elements(node, "collision"):
            memberships.add("Collision")
            for n in collision:
                for attr in ("normal", "grown"):
                    value = n.get(attr)
                    dimension = local(n.tag).casefold()
                    if dimension not in {"radius", "height"}:
                        continue
                    key = f"collision/{dimension}@{attr}"
                    collisions[(attr, dimension)] = value or ""
                    if value is not None:
                        if attr == "grown":
                            memberships.add("Grow")
                        for flag in scalar_flags(key, value):
                            findings.append({"kind": flag, "npc_id": nid, "xml": path, "parameter": key, "value": value})
        for ai in elements(node, "ai"):
            for key, value in ai.attrib.items():
                families = tags(key)
                if key == "aggroRange" and value == "0":
                    families = set()
                if key == "isAggressive" and value.casefold() == "false":
                    families = set()
                if key == "clanHelpRange" and value == "0":
                    families = set()
                memberships.update(families)
                markers.update(later(key) | later(value))
            for al in elements(ai, "clanList"):
                if list(al):
                    memberships.add("Clan")

        if grow:
            grow_scope_ids["parameter_or_skilllist"].add(nid)
            if grow & {p[0] for p in flat}:
                grow_scope_ids["skilllist"].add(nid)
            if grow & {p[1] for p in named}:
                grow_scope_ids["named_parameter"].add(nid)
            for d in ("radius", "height"):
                if not collisions.get(("grown", d)):
                    grow_scope_ids[f"missing_grown_{d}"].add(nid)
                    findings.append({"kind": "grow_missing_grown_dimension_candidate", "npc_id": nid,
                                     "xml": path, "parameter": f"collision/{d}@grown", "skill_ids": sorted(grow)})
        for key, raw, sid, related, tag in param_rows:
            if tag == "param":
                for flag in scalar_flags(key, raw):
                    findings.append({"kind": flag, "npc_id": nid, "xml": path, "parameter": key, "value": raw})
            if sid is not None:
                resolution = evidence.parameter_status(key)
                if (sid, named[(key,sid)]) in flat:
                    param_index[key]["same_id_and_level_skilllist_npc"].add(nid)
                elif sid in {p[0] for p in flat}:
                    param_index[key]["same_id_other_level_skilllist_npc"].add(nid)
                else:
                    param_index[key]["no_same_id_skilllist_npc"].add(nid)
            if sid is not None and related and (sid, named[(key,sid)]) not in flat and resolution == "declared_no_literal_reader_found":
                findings.append({"kind": "named_skill_no_literal_reader_or_same_level_skilllist_candidate", "npc_id": nid,
                                 "xml": path, "parameter": key, "skill_id": sid, "skill_level": named[(key,sid)]})
        for f in memberships:
            family_ids[f].add(nid)
        totals["named_selfbuff_rows"] += sum(p[0].casefold().startswith("selfbuff") for p in param_rows if p[2] is not None)
        totals["named_selfbuff_npc_declarations"] += any(p[0].casefold().startswith("selfbuff") and p[2] is not None for p in param_rows)
        totals["selfbuff_prefix_parameter_npc_declarations"] += any(p[0].casefold().startswith("selfbuff") for p in param_rows)
        if markers:
            later_evidence.append({"scope": "npc", "id": nid, "xml": path, "markers": sorted(markers)})
        totals["later_marker_declarations"] += bool(markers)
        rows.append(dict(npc_id=nid, name=node.get("name", ""), type=node.get("type", ""),
                         level=node.get("level", ""), xml=path, families=compact(memberships),
                         named_skills=compact(f"{k}:{sid}/{lv}" for (k,sid),lv in named.items()),
                         skilllist=compact(f"{sid}/{lv}" for sid,lv in flat),
                         parameters=compact(k for k,*_ in param_rows), spawn_entries=targets[nid]["all"],
                         enabled_spawn_entries=targets[nid]["enabled"], grow_skills=compact(grow),
                         big_body_skills=compact(big), later_markers=compact(markers),
                         **{f"collision_{a}_{d}":collisions.get((a,d), "") for a in ("normal","grown") for d in ("radius","height")}))
    for key, p in sorted(param_index.items()):
        status = evidence.parameter_status(key)
        p.update(npc_ids=sorted(p["npc_ids"]), status=status,
                 literal_reader_refs=sorted(evidence.reads[key]), families=sorted(tags(key)))
        for key2 in ("same_id_and_level_skilllist_npc", "same_id_other_level_skilllist_npc", "no_same_id_skilllist_npc"):
            p[key2] = sorted(p[key2])
        if status == "declared_no_literal_reader_found":
            findings.append({"kind": "parameter_no_literal_reader_candidate", "parameter": key,
                             "npc_count": len(p["npc_ids"]), "families": p["families"]})

    legacy_rows = [r for r in rows if Path(r["xml"]).parent == Path("dist/game/data/stats/npcs")
                   and Path(r["xml"]).name in LEGACY_FILES]
    legacy_present = {Path(label).name for label,_ in docs["npc"]
                      if Path(label).parent == Path("dist/game/data/stats/npcs") and Path(label).name in LEGACY_FILES}
    legacy_commented = set()
    for filename in sorted(legacy_present):
        comment_parser = ET.XMLParser(target=ET.TreeBuilder(insert_comments=True))
        top = ET.parse(roots["npc"] / filename, parser=comment_parser).getroot()
        for node in top:
            if node.tag is ET.Comment or local(node.tag).casefold() != "npc":
                continue
            nid = integer(node.get("id"))
            if nid is None:
                continue
            for comment in (n for n in node.iter() if n.tag is ET.Comment):
                for raw in re.findall(r"<skill\b[^>]*?/>", comment.text or "", re.I):
                    try:
                        attrs = ET.fromstring(raw).attrib
                    except ET.ParseError:
                        continue
                    if attrs.get("name", "").casefold().startswith("selfbuff"):
                        legacy_commented.add(nid)
    legacy_active = {r["npc_id"] for r in legacy_rows if
                     any(k.casefold().startswith("selfbuff") for k in r["named_skills"].split("|"))}
    summary = {
        "schema_version": 1,
        "interpretation": "Static evidence only. ID/name matches may represent fallback, optional or unrelated receivers; absent literal evidence does not prove a dead parameter. Chronology tokens are review leads, not historical classification. No casts or gameplay observed.",
        "totals": {**totals, **{f"{k}_xml_files": len(v) for k,v in docs.items()},
                   "npc_declarations": len(rows), "unique_npc_ids": len(known_npcs),
                   "duplicate_npc_ids": len({k for k,n in Counter(r["npc_id"] for r in rows).items() if n > 1}),
                   "unique_skill_ids": len(skills), "skill_declarations": sum(map(len, skills.values())),
                   "nameless_skill_declarations": sum(not d["name"] for defs in skills.values() for d in defs),
                   "spawn_npc_elements": spawn_nodes, "unique_spawn_ids": sum(bool(c["all"]) for c in targets.values()),
                   "spawn_ids_missing_in_npc_xml": sum(bool(c["all"]) and nid not in known_npcs for nid,c in targets.items()),
                   "npc_parameter_keys": len(param_index), "java_files": len(evidence.files),
                   "candidate_families": sum(bool(family_ids[f]) for f in FAMILIES),
                   "xml_parse_failures": len(bad)},
        "families": {f: {"npc_count": len(family_ids[f]), "npc_ids": sorted(family_ids[f])} for f in FAMILIES},
        "legacy_1853_sample": {
            "xml_files": sorted(legacy_present), "missing_expected_files": sorted(LEGACY_FILES - legacy_present),
            "npc_declarations": len(legacy_rows), "unique_npc_ids": len({r["npc_id"] for r in legacy_rows}),
            "monster_declarations": sum(r["type"] == "Monster" for r in legacy_rows),
            "named_selfbuff_active_unique_npc": len(legacy_active),
            "named_selfbuff_commented_unique_npc": len(legacy_commented),
            "active_or_commented_unique_npc": len(legacy_active | legacy_commented),
            "active_and_commented_unique_npc": len(legacy_active & legacy_commented),
            "named_selfbuff_active_npc_ids": sorted(legacy_active),
            "named_selfbuff_commented_npc_ids": sorted(legacy_commented),
        },
        "totem_references": {str(sid): {"npc_count": len(totem_ids[sid]), "npc_ids": sorted(totem_ids[sid]),
                          "named_parameter_npc_count": len(named_totem_ids[sid]),
                          "legacy_sample_npc_count": len(legacy_totem_ids[sid]),
                          "legacy_sample_npc_ids": sorted(legacy_totem_ids[sid])} for sid in sorted(TOTEMS)},
        "grow_enabled_skill_ids": sorted(k for k, defs in skills.items() if any(d["grow"] for d in defs)),
        "grow_scope": {k: {"npc_count": len(v), "npc_ids": sorted(v)} for k,v in sorted(grow_scope_ids.items())},
        "later_era_review_candidates": later_evidence,
        "parameters": param_index,
        "findings": findings,
        "finding_counts": dict(sorted(Counter(f["kind"] for f in findings).items())),
        "references": {"loader": evidence.loader, "pipeline_anchors": evidence.pipeline, "dynamic_skill_parameter_slots": evidence.slot_max,
                       "dynamic_skill_parameter_suffixes": sorted(evidence.dynamic_suffixes),
                       "ai_skill_scopes_seen": evidence.category,
                       "structured_npc_fields": {key: {"template_key": alias, "getter": getter,
                        "template_read_refs": sorted(evidence.reads[alias]) if alias else [],
                        "consumer_symbol_refs": sorted(evidence.symbols[getter])}
                        for key, (alias, getter) in STRUCTURED.items()},
                       "effect_and_packet_symbol_refs": {k: sorted(evidence.symbols[k]) for k in
                           ("BIG_BODY", "getCollisionRadiusGrown", "getCollisionHeightGrown",
                            "setCollisionRadius", "setCollisionHeight")},
                       "ai_xml_direct_npc_refs": {str(k): sorted(v) for k,v in sorted(ai_refs.items())}},
        "xml_errors": bad, "unresolved_spawn_id_elements": unresolved_spawns,
    }
    return summary, rows



def build_dependency_graph(repo: Path, summary: dict, rows: list[dict]) -> dict:
    """Build Stage 18.1 static dependency graph (MT18-006 / MT18-007).

    Explicitly separates statically provable VALID/INVALID edges from DYNAMIC_UNKNOWN
    runtime-resolved bindings. Never claims 100% behavioral completeness from static XML/Java.
    """
    mod = repo / "L2J_Mobius_CT_0_Interlude"
    if not mod.is_dir():
        mod = repo
    data = mod / "dist" / "game" / "data"
    cfg = mod / "dist" / "game" / "config"

    known_npcs = {int(r["npc_id"]) for r in rows}

    # 1. Skill IDs and skill -> effect names
    known_skills: set[int] = set()
    skill_effects: list[tuple[int, str]] = []
    skill_dir = data / "stats" / "skills"
    if skill_dir.is_dir():
        for xml_file in sorted(skill_dir.glob("*.xml")):
            try:
                root = ET.parse(xml_file).getroot()
            except ET.ParseError:
                continue
            for sk in root.findall("skill"):
                sid_raw = sk.attrib.get("id", "")
                if not sid_raw.isdigit():
                    continue
                sid = int(sid_raw)
                known_skills.add(sid)
                tables = {t.attrib.get("name", "").strip(): (t.text or "").split() for t in sk.findall("./table") if t.attrib.get("name")}
                for eff in sk.findall(".//effect"):
                    ename = eff.attrib.get("name", "").strip()
                    if not ename:
                        continue
                    if ename.startswith("#") and ename in tables:
                        for resolved in tables[ename]:
                            skill_effects.append((sid, resolved.strip()))
                    else:
                        skill_effects.append((sid, ename))

    # 2. Effect handler classes
    effect_dir = mod / "dist/game/data/scripts/handlers/skill/effects"
    known_effects: set[str] = set()
    if effect_dir.is_dir():
        for jf in effect_dir.glob("*.java"):
            known_effects.add(jf.stem)

    # 3. NPC -> skill and NPC -> minion edges
    npc_skill_valid = 0
    npc_skill_invalid: list[dict] = []
    npc_minion_valid = 0
    npc_minion_invalid: list[dict] = []
    npc_dir = data / "stats" / "npcs"
    if npc_dir.is_dir():
        for xml_file in sorted(npc_dir.rglob("*.xml")):
            try:
                root = ET.parse(xml_file).getroot()
            except ET.ParseError:
                continue
            for npc in root.findall("npc"):
                nid_raw = npc.attrib.get("id", "")
                if not nid_raw.isdigit():
                    continue
                nid = int(nid_raw)
                for sk in npc.findall("./skillList/skill"):
                    sid_raw = sk.attrib.get("id", "")
                    if sid_raw.isdigit():
                        sid = int(sid_raw)
                        if sid in known_skills:
                            npc_skill_valid += 1
                        else:
                            npc_skill_invalid.append({"npc_id": nid, "skill_id": sid, "file": xml_file.name})
                for mn in npc.findall(".//minions/npc"):
                    mid_raw = mn.attrib.get("id", "")
                    if mid_raw.isdigit():
                        mid = int(mid_raw)
                        if mid in known_npcs:
                            npc_minion_valid += 1
                        else:
                            npc_minion_invalid.append({"npc_id": nid, "minion_id": mid, "file": xml_file.name})

    # 4. Skill -> effect edges
    sk_eff_valid = 0
    sk_eff_invalid: list[dict] = []
    for sid, ename in skill_effects:
        if ename in known_effects:
            sk_eff_valid += 1
        else:
            sk_eff_invalid.append({"skill_id": sid, "effect": ename})

    # 5. Zones & ServerStage.ini (boss -> stage, zone -> stage)
    known_zones: set[int] = set()
    total_zone_elements = 0
    zone_dir = data / "zones"
    if zone_dir.is_dir():
        for xml_file in sorted(zone_dir.rglob("*.xml")):
            try:
                root = ET.parse(xml_file).getroot()
            except ET.ParseError:
                continue
            for z in root.findall("zone"):
                total_zone_elements += 1
                zid_raw = z.attrib.get("id", "")
                if zid_raw.isdigit():
                    known_zones.add(int(zid_raw))

    stage_ini = cfg / "Custom" / "ServerStage.ini"
    stage_boss_valid = 0
    stage_boss_invalid: list[dict] = []
    stage_zone_valid = 0
    stage_zone_invalid: list[dict] = []
    if stage_ini.is_file():
        for line in stage_ini.read_text(encoding="utf-8", errors="replace").splitlines():
            line = line.strip()
            if line.startswith("BossStages"):
                rhs = line.split("=", 1)[1].strip()
                for part in rhs.split(";"):
                    if ":" not in part:
                        continue
                    st, ids = part.split(":", 1)
                    for tok in ids.split(","):
                        tok = tok.strip()
                        if tok.isdigit():
                            bid = int(tok)
                            if bid in known_npcs:
                                stage_boss_valid += 1
                            else:
                                stage_boss_invalid.append({"stage": st.strip(), "npc_id": bid})
            elif line.startswith("ZoneStages"):
                rhs = line.split("=", 1)[1].strip()
                for part in rhs.split(";"):
                    if ":" not in part:
                        continue
                    st, ids = part.split(":", 1)
                    for tok in ids.split(","):
                        tok = tok.strip()
                        if tok.isdigit():
                            zid = int(tok)
                            if zid in known_zones:
                                stage_zone_valid += 1
                            else:
                                stage_zone_invalid.append({"stage": st.strip(), "zone_id": zid})

    # 6. Quest & AI script static scan + dynamic-unknown markers
    quest_files = sorted((data / "scripts" / "quests").rglob("*.java")) if (data / "scripts" / "quests").is_dir() else []
    ai_files = sorted((data / "scripts" / "ai").rglob("*.java")) if (data / "scripts" / "ai").is_dir() else []
    dynamic_patterns = {
        "runtime_addSpawn": re.compile(r"\baddSpawn\s*\("),
        "runtime_getTemplate_var": re.compile(r"NpcData\.getInstance\(\)\.getTemplate\s*\(\s*[A-Za-z_]"),
        "runtime_reflection_or_class": re.compile(r"Class\.forName|getDeclaredMethod|getDeclaredField"),
        "runtime_quest_state_branch": re.compile(r"\bgetQuestState\s*\("),
        "runtime_global_var_or_db": re.compile(r"GlobalVariablesManager|DatabaseFactory\.getConnection"),
    }
    dynamic_counts = Counter()
    for jf in quest_files + ai_files:
        txt = jf.read_text(encoding="utf-8", errors="replace")
        for key, pat in dynamic_patterns.items():
            if pat.search(txt):
                dynamic_counts[key] += 1

    # 7. Active content subsystem dependency DAG + cycle detection (MT18-007)
    subsystem_dag = {
        "core_world_clock": [],
        "geodata_pathfinding": ["core_world_clock"],
        "npc_templates_and_spawns": ["core_world_clock", "geodata_pathfinding"],
        "npc_ai_and_group_formation": ["npc_templates_and_spawns", "geodata_pathfinding", "skills_and_effects"],
        "skills_and_effects": ["core_world_clock"],
        "combat_formulas_and_enchant": ["skills_and_effects"],
        "drops_spoil_and_economy": ["npc_templates_and_spawns", "combat_formulas_and_enchant"],
        "manor_and_castles": ["drops_spoil_and_economy", "npc_templates_and_spawns"],
        "seven_signs_and_festival": ["drops_spoil_and_economy", "npc_templates_and_spawns"],
        "quests_and_class_transfers": ["npc_templates_and_spawns", "drops_spoil_and_economy"],
        "raids_and_epic_bosses": ["npc_ai_and_group_formation", "drops_spoil_and_economy", "quests_and_class_transfers"],
        "olympiad_and_noblesse": ["combat_formulas_and_enchant", "quests_and_class_transfers"],
        "castle_sieges": ["manor_and_castles", "geodata_pathfinding", "combat_formulas_and_enchant"],
        "server_stage_progression": [
            "npc_templates_and_spawns",
            "drops_spoil_and_economy",
            "raids_and_epic_bosses",
            "quests_and_class_transfers",
            "olympiad_and_noblesse",
            "castle_sieges",
        ],
    }

    # DFS cycle detection
    visited: dict[str, int] = {}
    cycles: list[list[str]] = []

    def dfs(node: str, stack: list[str]) -> None:
        visited[node] = 1
        stack.append(node)
        for dep in subsystem_dag.get(node, []):
            st = visited.get(dep, 0)
            if st == 1:
                idx = stack.index(dep)
                cycles.append(stack[idx:] + [dep])
            elif st == 0 and dep in subsystem_dag:
                dfs(dep, stack)
        stack.pop()
        visited[node] = 2

    for n in subsystem_dag:
        if visited.get(n, 0) == 0:
            dfs(n, [])

    stage_readiness = [
        {"stage": "D", "level_cap": 39, "max_grade": "D", "status": "ACTIVE_DEFAULT",
         "qa_harnesses": ["Stage15StatsAndEffectsTest", "Stage16DropsAndSpoilTest", "Stage17NpcInventoryAndAiQaTest", "Stage18NpcGroupsDependenciesTest"]},
        {"stage": "C", "level_cap": 51, "max_grade": "C", "status": "READY_LOCKED_BY_DEFAULT",
         "unlocked_bosses": [29001, 29006, 29014], "unlocked_zones": [12012, 79001],
         "qa_harnesses": ["Stage17ProgressionEventsStagesTest", "Stage18NpcGroupsDependenciesTest"]},
        {"stage": "B", "level_cap": 60, "max_grade": "B", "status": "READY_LOCKED_BY_DEFAULT",
         "unlocked_bosses": [29022], "unlocked_zones": [70053],
         "qa_harnesses": ["Stage17ProgressionEventsStagesTest"]},
        {"stage": "A", "level_cap": 75, "max_grade": "A", "status": "READY_LOCKED_BY_DEFAULT",
         "unlocked_bosses": [29020, 29025, 29065], "unlocked_zones": [70051, 70049],
         "qa_harnesses": ["Stage17ProgressionEventsStagesTest"]},
        {"stage": "S", "level_cap": 80, "max_grade": "S", "status": "READY_LOCKED_BY_DEFAULT",
         "unlocked_bosses": [29019, 29066, 29067, 29068, 29028, 29045, 29046, 29047],
         "unlocked_zones": [70050, 70052, 70054, 79002, 79003],
         "qa_harnesses": ["Stage17ProgressionEventsStagesTest", "Stage17StabilityAndIntegrityTest"]},
    ]

    spawn_valid = summary["totals"]["unique_spawn_ids"] - summary["totals"]["spawn_ids_missing_in_npc_xml"]
    spawn_invalid = summary["totals"]["spawn_ids_missing_in_npc_xml"]

    return {
        "schema_version": 1,
        "scope_disclaimer": "Static dependency graph only (MT18-006/MT18-007). Dynamic script/SQL/reflection bindings are explicitly separated as DYNAMIC_UNKNOWN; static validity never proves 100% live gameplay behavior.",
        "nodes": {
            "npc_templates": len(known_npcs),
            "skills": len(known_skills),
            "effect_handlers": len(known_effects),
            "zones_total": total_zone_elements,
            "zones_with_id": len(known_zones),
            "spawn_entries": summary["totals"]["spawn_npc_elements"],
            "quest_scripts": len(quest_files),
            "ai_scripts": len(ai_files),
        },
        "edges": {
            "npc_to_skill": {"valid": npc_skill_valid, "invalid": len(npc_skill_invalid), "status": "VALID" if not npc_skill_invalid else "INVALID", "invalid_samples": npc_skill_invalid[:20]},
            "skill_to_effect": {"valid": sk_eff_valid, "invalid": len(sk_eff_invalid), "status": "VALID" if not sk_eff_invalid else "INVALID", "invalid_samples": sk_eff_invalid[:20]},
            "npc_to_minion": {"valid": npc_minion_valid, "invalid": len(npc_minion_invalid), "status": "VALID" if not npc_minion_invalid else "INVALID", "invalid_samples": npc_minion_invalid[:20]},
            "spawn_to_npc": {"valid": spawn_valid, "invalid": spawn_invalid, "status": "VALID" if spawn_invalid == 0 else "INVALID"},
            "stage_to_boss": {"valid": stage_boss_valid, "invalid": len(stage_boss_invalid), "status": "VALID" if not stage_boss_invalid else "INVALID", "invalid_samples": stage_boss_invalid[:20]},
            "stage_to_zone": {"valid": stage_zone_valid, "invalid": len(stage_zone_invalid), "status": "VALID" if not stage_zone_invalid else "INVALID", "invalid_samples": stage_zone_invalid[:20]},
        },
        "dynamic_unknown_resolutions": {
            "status": "DYNAMIC_UNKNOWN",
            "script_files_scanned": len(quest_files) + len(ai_files),
            "pattern_file_hits": dict(sorted(dynamic_counts.items())),
            "note": "Runtime spawns, variable template lookups, quest state branches, and DB/global-var gates require live/harness execution.",
        },
        "subsystem_dag": subsystem_dag,
        "subsystem_cycles": cycles,
        "stage_readiness": stage_readiness,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.cwd(), help="repository or Interlude module root")
    parser.add_argument("--json", type=Path, required=True, help="UTF-8 summary and evidence JSON")
    parser.add_argument("--registry", type=Path, required=True, help="UTF-8 one-row-per-NPC-declaration CSV")
    parser.add_argument("--dependency-graph", type=Path, default=None, help="Optional UTF-8 Stage 18.1 static dependency graph JSON")
    opts = parser.parse_args()
    if opts.json.resolve() == opts.registry.resolve():
        parser.error("--json and --registry must refer to different files")
    try:
        summary, rows = audit(opts.repo.resolve())
        for f in (opts.json, opts.registry):
            f.parent.mkdir(parents=True, exist_ok=True)
        opts.json.write_text(json.dumps(summary, sort_keys=True, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
        with opts.registry.open("w", encoding="utf-8", newline="") as out:
            writer = csv.DictWriter(out, fieldnames=CSV_FIELDS, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        if opts.dependency_graph is not None:
            dep_graph = build_dependency_graph(opts.repo.resolve(), summary, rows)
            opts.dependency_graph.parent.mkdir(parents=True, exist_ok=True)
            opts.dependency_graph.write_text(json.dumps(dep_graph, sort_keys=True, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
        print(json.dumps({"totals":summary["totals"], "finding_counts":summary["finding_counts"]}, sort_keys=True))
    except (OSError, ValueError) as err:
        parser.exit(2, f"{err}\n")
    return int(bool(summary["xml_errors"]))


if __name__ == "__main__":
    sys.exit(main())
