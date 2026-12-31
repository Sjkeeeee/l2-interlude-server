#!/usr/bin/env python3
"""Validate the Dot gear / skills / buffs / consumables reference against this Interlude datapack.

Usage: validate_gear.py <gear_kb_dir> <dist_dir> --source <dir with Dot CSV exports> [--write]
Without --write, exits nonzero if the generated files differ from the committed ones.

Inputs (Dot export): skills.csv, gear.csv, buffs.csv, consumables.csv, min_kit.csv.
Outputs in <gear_kb_dir>:
  skill_priorities.csv  recommendations only (class, skill, level, priority); SP/books/levels come from the skill trees at runtime
  gear_sets.csv         archetype x grade x budget sets with parsed item ids
  buffs.csv             buffer buffs with per-archetype need, Newbie Guide buffs, solo items, decision matrix
  consumables.csv       catalog, hourly usage scenarios, NPC shops (one row per NPC)
  min_kit.csv           level band x archetype minimum kit
  validation.csv        per source row: status, sha256 of the stored row, notes
Only 'matched' rows are loaded at runtime, and only while unchanged since validation.
"""
import csv, glob, hashlib, io, os, re, sys, collections
import xml.etree.ElementTree as ET

args = sys.argv[1:]
WRITE = "--write" in args
args = [a for a in args if a != "--write"]
SRC = None
if "--source" in args:
    i = args.index("--source"); SRC = args[i + 1]; del args[i:i + 2]
if len(args) < 2:
    sys.exit(__doc__)
KB, DIST = args[:2]
DATA = os.path.join(DIST, "game/data")
SRC = SRC or KB

def read(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.reader(f))

def digest(cells):
    h = hashlib.sha256()
    for c in cells:
        b = str(c).encode("utf-8")
        h.update((str(len(b)) + ":").encode("ascii"))
        h.update(b)
    return h.hexdigest()

def to_int(s):
    try:
        return int(float((s or "").strip()))
    except ValueError:
        return None

def ids_in(text):
    return [int(x) for x in re.findall(r"\[(\d+)\]", text or "")]

items = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/items/*.xml"))):
    for it in ET.parse(f).getroot().iter("item"):
        d = {s.get("name"): s.get("val") for s in it.findall("set")}
        items[int(it.get("id"))] = dict(name=it.get("name") or "", type=it.get("type"), **d)

skills = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/skills/*.xml"))):
    for s in ET.parse(f).getroot().iter("skill"):
        skills[int(s.get("id"))] = (s.get("name") or "", int(s.get("levels") or 1))

trees = {}
parents = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/players/skillTrees/*/*.xml"))):
    for t in ET.parse(f).getroot().iter("skillTree"):
        if t.get("type") != "classSkillTree":
            continue
        cid = int(t.get("classId"))
        if t.get("parentClassId") is not None:
            parents[cid] = int(t.get("parentClassId"))
        trees.setdefault(cid, {})
        for sk_ in t.findall("skill"):
            key = (int(sk_.get("skillId")), int(sk_.get("skillLevel")))
            req = sorted((int(x.get("id")), int(x.get("count"))) for x in sk_.findall("item"))
            trees[cid][key] = dict(getLevel=int(sk_.get("getLevel")), sp=int(sk_.get("levelUpSp") or 0),
                                   items=req, auto=sk_.get("autoGet") == "true")

def full_tree(cid):
    out = {}
    chain = []
    c = cid
    while c is not None and c not in chain:
        chain.append(c)
        c = parents.get(c)
    for c in reversed(chain):
        out.update(trees.get(c, {}))
    return out

trainers = collections.defaultdict(set)
for n in ET.parse(os.path.join(DATA, "SkillLearn.xml")).getroot().iter("npc"):
    for c in n.findall("classId"):
        trainers[int(c.text)].add(int(n.get("id")))

buys = collections.defaultdict(list)
for f in sorted(glob.glob(os.path.join(DATA, "buylists/*.xml"))):
    r = ET.parse(f).getroot()
    npcs = tuple(int(n.text) for n in r.iter("npc") if n.text and n.text.strip().isdigit())
    for it in r.iter("item"):
        buys[int(it.get("id"))].append((npcs, it.get("price")))

multisell = collections.defaultdict(set)
for f in sorted(glob.glob(os.path.join(DATA, "multisell/*.xml"))):
    for it in ET.parse(f).getroot().findall("item"):
        for p in it.findall("production"):
            multisell[int(p.get("id"))].add(os.path.basename(f))

spawned = set()
for f in glob.glob(os.path.join(DATA, "spawns/**/*.xml"), recursive=True):
    try:
        for n in ET.parse(f).getroot().iter("npc"):
            spawned.add(int(n.get("id")))
    except ET.ParseError:
        pass

armorsets = set()
for f in glob.glob(os.path.join(DATA, "**/*armorset*"), recursive=True):
    if f.endswith(".xml"):
        for s in ET.parse(f).getroot().iter("set"):
            if s.get("id"):
                armorsets.add(int(s.get("id")))

def buy_npcs(item):
    out = set()
    for npcs, _ in buys.get(item, []):
        out.update(npcs)
    return out

def buy_price(item):
    ref = to_int(items.get(item, {}).get("price")) or 0
    best = None
    for npcs, p in buys.get(item, []):
        price = int(p) if p else ref
        best = price if best is None else min(best, price)
    return best

validation = []
stored = {}
stats = collections.OrderedDict()

def stat(section):
    return stats.setdefault(section, collections.Counter())

def record(section, row, status, stored_row, note):
    validation.append([section, row, status, digest(stored_row) if stored_row is not None else "", note])
    stat(section)[status] += 1

ARCH = {"Тяжёлый танк": "tank", "Лук": "archer", "Кинжал": "dagger", "Маг-нюкер": "nuker", "Саммонер": "summoner",
        "Хилер": "healer", "Баффер": "buffer", "Гном": "dwarf"}

# skills
sk = read(os.path.join(SRC, "skills.csv"))
PRIO = {"обязательно": "required", "желательно": "useful", "пропустить": "skip"}
skill_rows = []
tc = {}
skill_diff = collections.Counter()
for i, r in enumerate(sk[1:], start=2):
    cid, sid, slv, lvl, sp = to_int(r[1]), to_int(r[7]), to_int(r[8]), to_int(r[5]), to_int(r[9])
    prio = PRIO.get(r[16].strip())
    notes = []
    status = "matched"
    if cid not in trees:
        status = "mismatch"; notes.append("class tree missing")
    else:
        e = tc.setdefault(cid, full_tree(cid)).get((sid, slv))
        if e is None:
            status = "mismatch"; notes.append("skill not in class tree")
        else:
            if e["getLevel"] != lvl:
                notes.append("learn level differs"); skill_diff["level"] += 1
            if e["sp"] != (sp or 0):
                notes.append("SP differs"); skill_diff["sp"] += 1
            book = sorted(ids_in(r[11]))
            dbook = sorted(x[0] for x in e["items"])
            if book != dbook:
                notes.append("book differs"); skill_diff["book"] += 1
    if prio is None:
        status = "mismatch"; notes.append("unknown priority")
    if sid not in skills:
        status = "mismatch"; notes.append("skill id missing")
    auto = "auto" if r[10].startswith("Автоматически") else "npc"
    out = [cid, sid, slv, prio or "", r[3].strip(), auto]
    if status == "matched":
        skill_rows.append(out)
    record("skills", i, status, out if status == "matched" else None, "; ".join(notes))
stored["skill_priorities.csv"] = [["class_id", "skill_id", "skill_level", "priority", "role", "learn"]] + skill_rows

book_ids = set(b for t in trees.values() for e in t.values() for b, _ in e["items"])
book_sold = sum(1 for b in book_ids if buy_npcs(b))
book_ms = sum(1 for b in book_ids if b in multisell and not buy_npcs(b))

# gear
g = read(os.path.join(SRC, "gear.csv"))
gear_rows = []
gear_src = collections.Counter()
for i, r in enumerate(g[1:], start=2):
    notes = []
    status = "matched"
    arch = ARCH.get(r[0].strip())
    m = re.match(r"(\d+)\D+(\d+)", r[2])
    lf, lt = (int(m.group(1)), int(m.group(2))) if m else (None, None)
    budget = "rich" if r[3].startswith("Для богатых") else "economy"
    weapon = ids_in(r[4])
    armor = ids_in(r[5])
    jewels = []
    for part in r[6].split(";"):
        ids = ids_in(part)
        if ids:
            cnt = re.search(r"×(\d+)", part)
            jewels.append((ids[0], int(cnt.group(1)) if cnt else 1))
    setm = re.search(r"set ID (\d+)", r[5])
    setid = int(setm.group(1)) if setm else 0
    if arch is None or lf is None:
        status = "mismatch"; notes.append("archetype/level unparsed")
    for x in weapon[:1] + armor + [j[0] for j in jewels]:
        if x not in items:
            status = "mismatch"; notes.append(f"item {x} missing")
    if weapon and weapon[0] in items and items[weapon[0]]["type"] != "Weapon":
        status = "mismatch"; notes.append("weapon is not a weapon")
    if setid and armorsets and setid not in armorsets:
        notes.append("armor set not found")
    src_text = " | ".join([r[7], r[8], r[9]]) + " " + r[14]
    srcs = set()
    if "базовая цена" in src_text: srcs.add("shop")
    if "крафт" in src_text or "Recipe" in src_text: srcs.add("craft")
    if "Shadow" in src_text or "упон" in src_text: srcs.add("coupon")
    if "drop" in src_text or "дроп" in src_text: srcs.add("drop")
    if "Mammon" in src_text or "обмен" in src_text: srcs.add("exchange")
    for s_ in srcs: gear_src[s_] += 1
    w = weapon[0] if weapon else None
    if w is not None:
        if buy_npcs(w): gear_src["weapon_in_buylist"] += 1
        elif w in multisell: gear_src["weapon_in_multisell_or_recipe"] += 1
        else: gear_src["weapon_other_source"] += 1
    npc_total = 0
    for x, cnt in [(w, 1)] + [(a, 1) for a in armor] + jewels:
        if x is None: continue
        p = buy_price(x)
        if p: npc_total += p * cnt
    out = [arch or "", r[1].strip(), lf, lt, budget, w or "", " ".join(map(str, armor)),
           " ".join(f"{a}x{cnt}" for a, cnt in jewels), setid, "+".join(sorted(srcs)), npc_total]
    if status == "matched":
        gear_rows.append(out)
    record("gear", i, status, out if status == "matched" else None, "; ".join(notes))
stored["gear_sets.csv"] = [["archetype", "grade", "level_from", "level_to", "budget", "weapon", "armor", "jewels", "armor_set", "sources", "npc_total"]] + gear_rows

# buffs
b = read(os.path.join(SRC, "buffs.csv"))
buff_rows = []
SEC = {"Баффер / изучение": "buffer", "Newbie Guide": "newbie", "Без баффера: предмет": "solo_item",
       "Без баффера: кланхолл": "clanhall", "Без баффера: клановые навыки": "clan_skill", "Матрица решений": "matrix"}
for i, r in enumerate(b[1:], start=2):
    notes = []
    status = "matched"
    sec = SEC.get(r[0].strip(), "")
    sid, slv = to_int(r[6]), to_int(r[7])
    item = to_int(r[8].split("×")[0]) if r[8] else None
    if not sec:
        status = "mismatch"; notes.append("unknown section")
    if sid is None or sid not in skills:
        status = "mismatch"; notes.append("skill missing")
    elif slv and slv > skills[sid][1] and slv < 100:
        status = "mismatch"; notes.append("skill level too high")
    if item and item not in items:
        status = "mismatch"; notes.append(f"item {item} missing")
    lm = re.findall(r"\d+", r[4])
    lf = int(lm[0]) if lm else 0
    out = [sec, r[1].strip(), r[2].strip(), sid or "", slv or "", item or "", lf, r[4].strip(),
           r[14].strip(), r[15].strip(), r[16].strip(), r[17].strip(), r[11].strip()]
    if status == "matched":
        buff_rows.append(out)
    record("buffs", i, status, out if status == "matched" else None, "; ".join(notes))
stored["buffs.csv"] = [["section", "line", "provider", "skill_id", "skill_level", "item_id", "level_from", "level_text",
                      "warrior", "archer", "mage", "tank", "abnormal"]] + buff_rows

# consumables
c = read(os.path.join(SRC, "consumables.csv"))
cons_rows = []
shop_npcs = set()
for i, r in enumerate(c[1:], start=2):
    notes = []
    status = "matched"
    typ = r[0].strip()
    item_ids = [int(float(x)) for x in re.findall(r"\d+(?:\.\d+)?", r[4])]
    for x in item_ids:
        if x not in items:
            status = "mismatch"; notes.append(f"item {x} missing")
    npc = ""
    town = r[11].split("(")[0].split(":")[0].strip()
    if typ == "NPC-магазин":
        kind = "shop"
        m = re.search(r"\[(\d+)\]", r[12])
        npc = int(m.group(1)) if m else ""
        if npc == "":
            status = "mismatch"; notes.append("npc unparsed")
        else:
            shop_npcs.add(npc)
            if npc not in spawned:
                notes.append("npc not in spawn files"); stat("consumables")["npc_not_spawned"] += 1
            sold = [x for x in item_ids if npc in buy_npcs(x)]
            if item_ids and not sold:
                notes.append("npc sells none of the listed items"); stat("consumables")["shop_npc_no_buylist"] += 1
    elif typ.startswith("Сценарий"):
        kind = "scenario"
    elif typ.startswith("Каталог"):
        kind = "catalog"
    elif typ.startswith("Обмен"):
        kind = "multisell"
    else:
        kind = "formula"
    arch = ARCH.get(r[1].strip(), "any")
    gm = re.match(r"(NG|D|C|B|A|S)", r[2].strip())
    grade = gm.group(1) if gm else ""
    usage = ""
    if kind == "scenario":
        usage = " ".join(f"{m.group(1)}:{m.group(2)}-{m.group(3)}" for m in re.finditer(r"\[(\d+)\]\s*:?\s*(\d+)[–-](\d+)", r[7]))
    price = ""
    if item_ids and item_ids[0] in items and kind == "catalog":
        price = to_int(items[item_ids[0]].get("price")) or ""
    out = [kind, typ, arch, grade, r[2].strip(), " ".join(map(str, item_ids)), usage, npc, town, price]
    if status == "matched":
        cons_rows.append(out)
    record("consumables", i, status, out if status == "matched" else None, "; ".join(notes))
stored["consumables.csv"] = [["kind", "type", "archetype", "grade", "grade_text", "items", "usage_per_hour", "npc", "town", "npc_price"]] + cons_rows

# min kit
mk = read(os.path.join(SRC, "min_kit.csv"))
kit_rows = []
for i, r in enumerate(mk[1:], start=2):
    notes = []
    status = "matched"
    arch = ARCH.get(r[0].strip())
    lf, lt = to_int(r[1]), to_int(r[2])
    shots = ids_in(r[10])
    cons = ids_in(r[11])
    buffs = [int(x) for x in re.findall(r"\[(\d+):\d+\]", r[9])]
    newbie = [int(x) for x in re.findall(r"\[(\d+):\d+\]", r[8])]
    for x in shots + cons:
        if x not in items:
            status = "mismatch"; notes.append(f"item {x} missing")
    for x in buffs + newbie:
        if x not in skills:
            status = "mismatch"; notes.append(f"skill {x} missing")
    if arch is None or lf is None or lt is None:
        status = "mismatch"; notes.append("unparsed")
    out = [arch or "", lf, lt, " ".join(map(str, shots)), " ".join(map(str, cons)), " ".join(map(str, buffs)),
           " ".join(map(str, newbie)), r[5][:120].replace("\n", " ")]
    if status == "matched":
        kit_rows.append(out)
    record("min_kit", i, status, out if status == "matched" else None, "; ".join(notes))
stored["min_kit.csv"] = [["archetype", "level_from", "level_to", "shots", "consumables", "buffs", "newbie_buffs", "weapon_hint"]] + kit_rows

def csv_text(rows):
    buf = io.StringIO()
    csv.writer(buf, lineterminator="\n").writerows(rows)
    return buf.getvalue()

lines = ["# Validation: Dot gear, skills, buffs and consumables vs datapack\n",
         "Generated by `tools/qa/phantom/validate_gear.py`. Source: Dot sheet \"L2Dex — снаряжение, скиллы, бафы и расходники C6 x1\".\n",
         "| Section | Rows | Matched | Mismatch |", "|---|---:|---:|---:|"]
tot = collections.Counter()
for sec, cnt in stats.items():
    m_, mm = cnt["matched"], cnt["mismatch"]
    tot.update(rows=m_ + mm, matched=m_, mismatch=mm)
    lines.append(f"| {sec} | {m_ + mm} | {m_} | {mm} |")
lines.append(f"| **total** | {tot['rows']} | {tot['matched']} | {tot['mismatch']} |\n")
lines.append("## Notes\n")
lines.append(f"- Skill trees: {len(trees)} class trees; {len(trainers)} classes have trainers in SkillLearn.xml.")
lines.append("- Skill field differences (Dot vs datapack; the datapack value is used at runtime): " + (", ".join(f"{k} {v}" for k, v in skill_diff.items()) or "none") + ".")
lines.append(f"- Required books/items in skill trees: {len(book_ids)} distinct; sold in buylists: {book_sold}; multisell only: {book_ms}; neither: {len(book_ids) - book_sold - book_ms}.")
lines.append("- Gear sources: " + ", ".join(f"{k} {v}" for k, v in sorted(gear_src.items())) + ".")
lines.append(f"- Consumable shop NPCs: {len(shop_npcs)} distinct; not found in spawn files: {stats['consumables']['npc_not_spawned']}; without a matching buylist: {stats['consumables']['shop_npc_no_buylist']}.")
lines.append(f"- Armor sets parsed from datapack: {len(armorsets)}.")
lines.append("- \"?\" fields in the sheet mark unknown market prices or unmeasured usage; runtime uses datapack prices and the scenario ranges.")
bad = [v for v in validation if v[2] != "matched"]
if bad:
    lines.append("\n## Mismatched rows\n")
    for v in bad[:300]:
        lines.append(f"- {v[0]} row {v[1]}: {v[4]}")
notes_rows = [v for v in validation if v[2] == "matched" and v[4]]
lines.append(f"\nMatched rows with notes: {len(notes_rows)}.\n")
for k, v in collections.Counter(v[4] for v in notes_rows).most_common(30):
    lines.append(f"- {v} x {k}")

outputs = dict(stored)
outputs["validation.csv"] = [["section", "row", "status", "sha256", "note"]] + validation
outputs["VALIDATION.md"] = "\n".join(lines) + "\n"

changed = []
for name, content in outputs.items():
    text = content if isinstance(content, str) else csv_text(content)
    path = os.path.join(KB, name)
    old = open(path, encoding="utf-8").read() if os.path.exists(path) else None
    if old != text:
        changed.append(name)
        if WRITE:
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(text)
print(outputs["VALIDATION.md"])
if changed and not WRITE:
    print("DIFFERS:", changed)
    sys.exit(1)
