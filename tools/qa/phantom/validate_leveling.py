#!/usr/bin/env python3
"""Validate the Dot leveling plan (config/phantom/kb/leveling) against the Interlude datapack.

Usage: validate_leveling.py <leveling_dir> <dist_dir> [--write]
Reads leveling_31_classes.csv (558 rows) and popular_spots.csv (102 rows); with --write writes
validation.csv (per-row status + resolved runtime data) and VALIDATION.md.
Status: matched / mismatched / unknown. Only 'matched' rows may be used at runtime.

Checks per row:
- class names / ids (target 3rd class, current profession) exist in PlayerClass and agree with each other;
- mob ids exist, their level equals the listed level, and the name equals the datapack name;
- skill ids in the rotation/available-skills column exist and belong to the current class's skill tree
  (including parent classes) and are learnable by the end of the band;
- item names in the consumables column resolve to datapack item ids;
- spot coordinates: a spawn of at least one listed mob lies within 2000 (territory polygon or fixed spawn).
"""
import csv, glob, os, re, sys, math, collections
import xml.etree.ElementTree as ET

LV, DIST = sys.argv[1], sys.argv[2]
WRITE = "--write" in sys.argv
DATA = os.path.join(DIST, "game/data")
NEAR = 2000

def norm(s):
    s = (s or "").lower().replace("\u2019", "'").replace("\u2018", "'").replace("\u2013", "-").replace("\u2014", "-")
    return re.sub(r"\s+", " ", s.replace("'", "")).strip()

npcs = {}
for f in glob.glob(DATA + "/stats/npcs/*.xml"):
    for m in re.finditer(r'<npc id="(\d+)" level="(\d+)" type="([^"]+)" name="([^"]*)"', open(f, encoding="utf-8").read()):
        npcs[int(m.group(1))] = dict(level=int(m.group(2)), type=m.group(3), name=m.group(4))

skills = {}
skill_by_name = collections.defaultdict(set)
for f in glob.glob(DATA + "/stats/skills/*.xml"):
    for m in re.finditer(r'<skill id="(\d+)" levels="(\d+)" name="([^"]*)"', open(f, encoding="utf-8").read()):
        skills[int(m.group(1))] = m.group(3)
        skill_by_name[norm(m.group(3))].add(int(m.group(1)))

items = {}
for f in glob.glob(DATA + "/stats/items/*.xml"):
    for m in re.finditer(r'<item id="(\d+)"[^>]*? name="([^"]*)"', open(f, encoding="utf-8").read()):
        items[int(m.group(1))] = m.group(2)

spawn_pts = collections.defaultdict(list)
spawn_terr = collections.defaultdict(list)
for f in glob.glob(DATA + "/spawns/**/*.xml", recursive=True):
    try:
        root = ET.parse(f).getroot()
    except Exception:
        continue
    for sp in root.iter("spawn"):
        terr = sp.find("territory")
        nodes, zmin, zmax = [], None, None
        if terr is not None:
            nodes = [(int(n.get("x")), int(n.get("y"))) for n in terr.findall("node")]
            zmin, zmax = int(terr.get("minZ", "-16000")), int(terr.get("maxZ", "16000"))
        for n in sp.findall("npc"):
            i = int(n.get("id"))
            if n.get("x") is not None:
                spawn_pts[i].append((int(n.get("x")), int(n.get("y")), int(n.get("z"))))
            elif nodes:
                cx = sum(p[0] for p in nodes) // len(nodes)
                cy = sum(p[1] for p in nodes) // len(nodes)
                spawn_pts[i].append((cx, cy, (zmin + zmax) // 2))
                spawn_terr[i].append((nodes, zmin, zmax))

trees = {}
for f in glob.glob(DATA + "/stats/players/skillTrees/**/*.xml", recursive=True):
    try:
        root = ET.parse(f).getroot()
    except Exception:
        continue
    for t in root.iter("skillTree"):
        if t.get("classId") is None:
            continue
        cid = int(t.get("classId"))
        d = trees.setdefault(cid, {"parent": None, "sk": {}})
        if t.get("parentClassId") is not None:
            d["parent"] = int(t.get("parentClassId"))
        for s in t.findall("skill"):
            sid, gl = int(s.get("skillId")), int(s.get("getLevel"))
            d["sk"][sid] = min(gl, d["sk"].get(sid, 999))

def class_skills(cid):
    out, c, seen = {}, cid, set()
    while c is not None and c in trees and c not in seen:
        seen.add(c)
        for k, v in trees[c]["sk"].items():
            out[k] = min(v, out.get(k, 999))
        c = trees[c]["parent"]
    return out

pc_name, pc_parent = {}, {}
pc_path = os.path.normpath(os.path.join(DIST, "../java/org/l2jmobius/gameserver/entity/actor/enums/player/PlayerClass.java"))
PC_RE = r"^\s*([A-Z][A-Z_0-9]+)\((\d+),\s*(?:true|false),\s*(?:(?:true|false),\s*)?Race\.\w+,\s*(\w+)\)"
pc_text = open(pc_path, encoding="utf-8").read()
for m in re.finditer(PC_RE, pc_text, re.M):
    pc_name[int(m.group(2))] = m.group(1)
name_to_id = {v: k for k, v in pc_name.items()}
for m in re.finditer(PC_RE, pc_text, re.M):
    if m.group(3) != "null":
        pc_parent[int(m.group(2))] = name_to_id.get(m.group(3))
CLASS_ALIAS = {"human knight": 4, "human mystic": 10, "human wizard": 11, "elven mystic": 25, "dark mystic": 38, "orc mystic": 49, "dwarf fighter": 53, "dwarven fighter": 53, "elven oracle": 29, "human fighter": 0, "dark fighter": 31, "dark elf fighter": 31, "elven elder": 30, "evas templar": 99, "evas saint": 105,
               "shillien templar": 106, "shillien saint": 112, "sword singer": 21, "swordsinger": 21, "orc monk": 47, "monk": 47}

def class_id_by_name(name):
    n = norm(name)
    if n in CLASS_ALIAS:
        return CLASS_ALIAS[n]
    key = n.replace(" ", "").replace("_", "").replace("-", "")
    for i, e in pc_name.items():
        if e.replace("_", "").lower() == key:
            return i
    return None

def ancestors(cid):
    out, c = [], cid
    while c is not None and c not in out:
        out.append(c)
        c = pc_parent.get(c)
    return out

def dseg(p, a, b):
    ax, ay = a; bx, by = b; px, py = p[0], p[1]
    dx, dy = bx - ax, by - ay
    l2 = dx * dx + dy * dy
    t = 0 if l2 == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / l2))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))

def inside(p, poly):
    x, y = p[0], p[1]; c = False
    for i in range(len(poly)):
        x1, y1 = poly[i]; x2, y2 = poly[i - 1]
        if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
            c = not c
    return c

def mob_distance(i, p):
    best = min([math.hypot(p[0] - q[0], p[1] - q[1]) for q in spawn_pts.get(i, [])] or [1e9])
    for poly, _, _ in spawn_terr.get(i, []):
        if inside(p, poly):
            return 0.0
        for k in range(len(poly)):
            best = min(best, dseg(p, poly[k], poly[k - 1]))
    return best

def anchor_for(ids, p):
    """Nearest real spawn point (fixed spawn or territory centre) of the listed mobs within 3000 and the same floor; else p."""
    cand = [q for i in ids for q in spawn_pts.get(i, []) if math.hypot(q[0] - p[0], q[1] - p[1]) <= 3000 and abs(q[2] - p[2]) <= 1500]
    if cand:
        return min(cand, key=lambda q: math.hypot(q[0] - p[0], q[1] - p[1]))
    return p

COORD_B = re.compile(r"Граница X Y (-?\d+) (-?\d+); Z (-?\d+)\u2026(-?\d+)")
COORD_F = re.compile(r"Фикс\.: (-?\d+) (-?\d+) (-?\d+)")

def parse_coord(v):
    m = COORD_B.search(v or "")
    if m:
        return (int(m.group(1)), int(m.group(2)), (int(m.group(3)) + int(m.group(4))) // 2)
    m = COORD_F.search(v or "")
    if m:
        return (int(m.group(1)), int(m.group(2)), int(m.group(3)))
    return None

MOB = re.compile(r"([^;()]+?) \(ур\. (\d+); ID (\d+)")
ALT_MOB = re.compile(r"([^;()]+?) \((\d+)\) \(#(\d+)\)")
SKILL = re.compile(r"^(.*?) \[(\d+)\](?: с (\d+))?$")

def check_mobs(text, alt=False):
    mobs = [(m[0].strip(), int(m[1]), int(m[2])) for m in (ALT_MOB if alt else MOB).findall(text or "")]
    bad, unk = [], []
    for name, lv, i in mobs:
        if i not in npcs:
            unk.append("mob id %d not in datapack" % i)
            continue
        if npcs[i]["level"] != lv:
            bad.append("mob %s (%d) level %d, datapack %d" % (name, i, lv, npcs[i]["level"]))
        if norm(npcs[i]["name"]) != norm(name):
            bad.append("mob id %d is '%s', listed '%s'" % (i, npcs[i]["name"], name))
    return mobs, bad, unk

def check_spot(ids, p):
    if p is None:
        return "unknown", "no coordinates parsed", None
    if not ids:
        return "unknown", "no mob ids", None
    spawned = [i for i in ids if spawn_pts.get(i) or spawn_terr.get(i)]
    if not spawned:
        return "unknown", "listed mobs have no spawn in datapack", None
    d = min(mob_distance(i, p) for i in spawned)
    if d > NEAR:
        return "mismatched", "no spawn of listed mobs within %d of (%d, %d); nearest %.0f" % (NEAR, p[0], p[1], d), d
    return "matched", "spawn of listed mobs %.0f from coordinates" % d, d

def consumable_items(text):
    t = text or ""
    out, unresolved = [], []
    grade_ss = {"NG": 1835, "D": 1463, "C": 1464, "B": 1465, "A": 1466, "S": 1467}
    grade_sps = {"NG": 2509, "D": 2510, "C": 2511, "B": 2512, "A": 2513, "S": 2514}
    grade_bss = {"NG": 3947, "D": 3948, "C": 3949, "B": 3950, "A": 3951, "S": 3952}
    for m in re.finditer(r"\b(BSS|BSpS|SPS|SS)-(NG|[DCBAS])\b", t):
        out.append({"BSS": grade_bss, "BSpS": grade_bss, "SPS": grade_sps, "SS": grade_ss}[m.group(1)][m.group(2)])
    if "Beast SS" in t:
        out.append(6645)
    if "BSpS" in t and "Beast" in t:
        out.append(6647)
    if re.search(r"HP банк", t):
        out.append(1061)
    if re.search(r"\bSOE\b", t):
        out.append(736)
    if "Spirit Ore" in t:
        out.append(3031)
    if "Soul Ore" in t:
        out.append(1785)
    if "стрел" in t:
        out.append(17)
    res = []
    for i in out:
        if i in items and i not in res:
            res.append(i)
        elif i not in items:
            unresolved.append(i)
    return res, unresolved

BUFF_ALIAS = {"ww": "wind walk", "dw": "death whisper", "vr": "vampiric rage", "cov": "chant of victory"}

def buff_skills(text):
    t = norm(text)
    found = []
    for name, ids in skill_by_name.items():
        if len(name) >= 5 and re.search(r"(?<![a-z])" + re.escape(name) + r"(?![a-z])", t):
            found.append(min(ids))
    for a, full in BUFF_ALIAS.items():
        if re.search(r"(?<![a-z])" + a + r"(?![a-z])", t) and full in skill_by_name:
            found.append(min(skill_by_name[full]))
    return sorted(set(found))

def party_templates(text):
    raw = text or ""
    t = norm(raw)
    out = []
    solo = "соло" in t
    if "маг-пати" in t or ("nuker" in t and "пати" in t):
        out.append("MAGE_PARTY")
    if re.search(r"физ\. пати|пати: танк|пати: полер|пати лучников|пати 3-5|клановая группа|пати: 2-4", t):
        out.append("WARRIOR_PARTY")
    if "destroyer" in t or "паровоз" in t:
        out.append("DESTROYER_TRAIN")
    if "пати 3-5" in t:
        out.append("LEVELING_TRIO")
    if "дуо" in t:
        out.append("LEVELING_DUO")
    if not out and "пати" in t:
        out.append("LEVELING_TRIO")
    res = []
    for x in out:
        if x not in res:
            res.append(x)
    return ("SOLO" if solo else "PARTY"), res

def crowd_score(text):
    t = norm(text)
    if "высок" in t and "средн" in t:
        return 0.75
    if "высок" in t:
        return 0.9
    if "средн" in t:
        return 0.55
    if "низк" in t:
        return 0.25
    return 0.5

results = collections.OrderedDict()

def add(section, row, status, reason, **extra):
    results.setdefault(section, []).append(dict(row=row, status=status, reason=reason, **extra))

def rows_of(fn):
    with open(os.path.join(LV, fn), encoding="utf-8", newline="") as fh:
        return list(csv.reader(fh))

spot_rows = rows_of("popular_spots.csv")
crowd_by_xy = {}
for r in spot_rows[1:]:
    p = parse_coord(r[3])
    if p:
        crowd_by_xy[(p[0], p[1])] = crowd_score(r[6])

lv_rows = rows_of("leveling_31_classes.csv")
skill_stats = collections.Counter()
item_stats = collections.Counter()
class_bad = 0
for idx, r in enumerate(lv_rows[1:], 1):
    target, cur = r[0].strip(), r[1].strip()
    bad, unk, notes = [], [], []
    tid = class_id_by_name(target)
    m = re.match(r"^(.*?)\s*\((\d+)\)\s*$", cur)
    cid = int(m.group(2)) if m else None
    cname = m.group(1) if m else cur
    cb = []
    if tid is None:
        unk.append("target class not resolved: " + target)
    if cid is None or cid not in pc_name:
        unk.append("current class id not resolved: " + cur)
    elif class_id_by_name(cname) != cid:
        cb.append("current class '%s' does not match id %d (%s)" % (cname, cid, pc_name[cid]))
    if tid is not None and cid is not None and cid not in ancestors(tid):
        cb.append("current class %d is not on the path to %s (%d)" % (cid, target, tid))
    if cb:
        class_bad += 1
    bad += cb
    try:
        lo_i, hi_i = int(float(r[2])), int(float(r[3]))
    except ValueError:
        lo_i, hi_i = None, None
        unk.append("level band not parsed")
    mobs, mb, mu = check_mobs(r[6])
    bad += mb; unk += mu
    ids = [x[2] for x in mobs]
    p = parse_coord(r[5])
    st, why, d = check_spot(ids, p)
    if st == "mismatched":
        bad.append(why)
    elif st == "unknown":
        unk.append(why)
    avail = class_skills(cid) if cid is not None else {}
    ok_skills = []
    for part in [x.strip() for x in r[10].split(";") if x.strip()]:
        ms = SKILL.match(part)
        if not ms:
            unk.append("skill not parsed: " + part)
            continue
        sid = int(ms.group(2))
        if sid not in skills:
            bad.append("skill id %d not in datapack" % sid); skill_stats["missing"] += 1
        elif sid not in avail:
            bad.append("skill %s [%d] not in skill tree of class %d" % (ms.group(1), sid, cid)); skill_stats["not_in_tree"] += 1
        elif hi_i is not None and avail[sid] > hi_i:
            bad.append("skill %s [%d] learned at %d, after band end %d" % (ms.group(1), sid, avail[sid], hi_i)); skill_stats["after_band"] += 1
        else:
            learn = avail[sid]
            if ms.group(3) and int(ms.group(3)) != learn:
                notes.append("skill %d listed from %s, tree %d" % (sid, ms.group(3), learn))
            ok_skills.append((sid, learn))
            skill_stats["ok"] += 1
    its, unres = consumable_items(r[13])
    item_stats["resolved"] += len(its); item_stats["unresolved"] += len(unres)
    if unres:
        bad.append("consumable item ids missing: %s" % unres)
    buffs = buff_skills(r[11])
    mode, templates = party_templates(r[8])
    alt = None
    amobs, amb, amu = check_mobs(r[7], alt=True)
    ap = parse_coord(r[7])
    if amobs and ap is not None and not amb and not amu:
        ast, _, _ = check_spot([x[2] for x in amobs], ap)
        if ast == "matched":
            alt = (anchor_for([x[2] for x in amobs], ap), [x[2] for x in amobs], r[7].split(";")[0].strip())
    status = "mismatched" if bad else ("unknown" if unk else "matched")
    reason = "; ".join(bad or unk) if (bad or unk) else "%d mobs ok; %s; %d skills ok for class %s; items %s" % (len(mobs), why, len(ok_skills), cname, ",".join(map(str, its)))
    if notes and status == "matched":
        reason += "; note: " + "; ".join(notes[:3])
    anchor = anchor_for(ids, p) if p else None
    crowd = crowd_by_xy.get((p[0], p[1]), 0.5) if p else 0.5
    add("leveling", idx, status, reason, target_class_id=tid if tid is not None else "", class_id=cid if cid is not None else "",
        from_lv=lo_i if lo_i is not None else "", to_lv=hi_i if hi_i is not None else "", spot=r[4].strip(),
        x=anchor[0] if anchor else "", y=anchor[1] if anchor else "", z=anchor[2] if anchor else "",
        mob_ids=";".join(map(str, ids)), skill_ids=";".join("%d:%d" % s for s in ok_skills), buff_skill_ids=";".join(map(str, buffs)),
        item_ids=";".join(map(str, its)), party_mode=mode, party_templates=";".join(templates), crowd="%.2f" % crowd,
        alt_spot=alt[2] if alt else "", alt_x=alt[0][0] if alt else "", alt_y=alt[0][1] if alt else "", alt_z=alt[0][2] if alt else "",
        alt_mob_ids=";".join(map(str, alt[1])) if alt else "")

for idx, r in enumerate(spot_rows[1:], 1):
    bad, unk = [], []
    band = re.findall(r"\d+", r[0])
    if len(band) < 1:
        unk.append("level band not parsed")
    b0 = int(band[0]) if band else None
    b1 = int(band[1]) if len(band) > 1 else b0
    mobs, mb, mu = check_mobs(r[2])
    bad += mb; unk += mu
    ids = [x[2] for x in mobs]
    p = parse_coord(r[3])
    st, why, d = check_spot(ids, p)
    if st == "mismatched":
        bad.append(why)
    elif st == "unknown":
        unk.append(why)
    status = "mismatched" if bad else ("unknown" if unk else "matched")
    reason = "; ".join(bad or unk) if (bad or unk) else "%d mobs ok; %s" % (len(mobs), why)
    anchor = anchor_for(ids, p) if p else None
    add("spots", idx, status, reason, target_class_id="", class_id="", from_lv=b0 if b0 is not None else "", to_lv=b1 if b1 is not None else "",
        spot=r[1].strip(), x=anchor[0] if anchor else "", y=anchor[1] if anchor else "", z=anchor[2] if anchor else "",
        mob_ids=";".join(map(str, ids)), crowd="%.2f" % crowd_score(r[6]))

COLS = ["section", "row", "status", "reason", "target_class_id", "class_id", "from_lv", "to_lv", "spot", "x", "y", "z", "mob_ids",
        "skill_ids", "buff_skill_ids", "item_ids", "party_mode", "party_templates", "crowd", "alt_spot", "alt_x", "alt_y", "alt_z", "alt_mob_ids"]
summary = []
for sec, fn in (("leveling", "leveling_31_classes.csv"), ("spots", "popular_spots.csv")):
    rs = results.get(sec, [])
    c = collections.Counter(x["status"] for x in rs)
    summary.append((sec, fn, len(rs), c["matched"], c["mismatched"], c["unknown"]))
    print(sec, len(rs), dict(c))
print("skills", dict(skill_stats), "items", dict(item_stats), "class problems", class_bad, "classes", len(pc_name))

if WRITE:
    with open(os.path.join(LV, "validation.csv"), "w", encoding="utf-8", newline="") as fh:
        w = csv.writer(fh, lineterminator="\n")
        w.writerow(COLS)
        for sec in ("leveling", "spots"):
            for x in results.get(sec, []):
                w.writerow([sec, x["row"], x["status"], x["reason"]] + [x.get(k, "") for k in COLS[4:]])
    lv = results["leveling"]
    alt_ok = sum(1 for x in lv if x["alt_spot"])
    tmpl = collections.Counter(t for x in lv for t in (x["party_templates"].split(";") if x["party_templates"] else []))
    buffed = sum(1 for x in lv if x["buff_skill_ids"])
    L = []
    L.append("# Validation of the Dot leveling plan against the datapack\n")
    L.append("Generated by tools/qa/phantom/validate_leveling.py (datapack: L2J_Mobius_CT_0_Interlude/dist/game/data). Only rows with status matched in validation.csv are used at runtime.\n")
    L.append("| Section | File | Rows | Matched | Mismatched | Unknown |\n|---|---|---:|---:|---:|---:|")
    tot = [0, 0, 0, 0]
    for sec, fn, n, a, b, c in summary:
        L.append("| %s | %s | %d | %d | %d | %d |" % (sec, fn, n, a, b, c))
        tot = [tot[0] + n, tot[1] + a, tot[2] + b, tot[3] + c]
    L.append("| total | | %d | %d | %d | %d |\n" % tuple(tot))
    L.append("## What is checked\n")
    L.append("- Classes: target 3rd class name and current profession name/ID resolve to PlayerClass, the name agrees with the ID, and the current class lies on the path to the target.")
    L.append("- Mobs: every listed mob ID exists, its datapack level equals the listed level, and its name equals the datapack name.")
    L.append("- Skills: every skill ID in the available-skills column exists and is in the skill tree of the current class (or a parent class), learnable by the end of the band. Skills learned inside the band are kept with their learn level (id:learnLevel); the runtime only uses a skill once the phantom's level reaches it.")
    L.append("- Items: consumable names (SS/BSS/SPS by grade, Beast SS, HP potions, SOE, Spirit Ore, arrows) resolve to datapack item IDs.")
    L.append("- Coordinates: a spawn of at least one listed mob (spawn territory polygon or fixed spawn) lies within %d of the listed coordinates.\n" % NEAR)
    L.append("Skill references checked: %s. Consumable item references resolved: %d, unresolved: %d.\n" % (dict(skill_stats), item_stats["resolved"], item_stats["unresolved"]))
    L.append("Leveling rows with a validated alternative spot: %d. Leveling rows with at least one buff name resolved to a skill ID: %d.\n" % (alt_ok, buffed))
    L.append("Party template mapping (leveling rows, a row may map to several): %s.\n" % dict(tmpl))
    L.append("The runtime anchor (x, y, z) is the nearest real spawn point of the listed mobs within 3000 of the listed coordinates (same floor), so the phantom walks to where the mobs actually stand.\n")
    for sec in ("leveling", "spots"):
        bad = [x for x in results[sec] if x["status"] != "matched"]
        L.append("## %s: rows not matched (%d)\n" % (sec, len(bad)))
        if not bad:
            L.append("None.\n")
        for x in bad:
            L.append("- row %d: %s - %s" % (x["row"], x["status"], x["reason"]))
        L.append("")
    with open(os.path.join(LV, "VALIDATION.md"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(L) + "\n")
