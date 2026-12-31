#!/usr/bin/env python3
"""Validate the Dot loot / trade / farm routine reference against this Interlude datapack.

Usage: validate_loot.py <loot_kb_dir> <dist_dir> --source <dir with Dot CSV exports> [--write]
Without --write, exits nonzero if the generated files differ from the committed ones.

Inputs (Dot export): income.csv, loot.csv, routine.csv, budget.csv, market.csv.
Outputs in <loot_kb_dir>:
  loot_rules.csv    one row per item: decision class, flags (sellable/tradeable/droppable/depositable/quest), craft/quest links
  income_spots.csv  one row per spot: level band, anchor, mob ids, scenario net profit per hour (solo/party, with/without spoil)
  routine.csv       farm routine, town order, warehouse rules and NPC ids
  budget.csv        gear budget per archetype/grade, reserve rule, enchant scrolls and safe limits
  market.csv        market mechanics, where/when, phantom trade policy (chat templates and 2007 prices kept for reference)
  validation.csv    per source row: status, sha256 of the stored row, notes
Drop tables are NOT stored: they are read from the datapack at runtime. Only 'matched' rows are loaded, and only while
unchanged since validation. "?" market prices are not stored as prices; runtime uses the x1 price chain of #248.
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
        return int(float(str(s).strip().replace(" ", "").replace("\u00a0", "")))
    except Exception:
        return None

def to_float(s):
    try:
        return float(str(s).strip().replace(" ", "").replace("\u00a0", ""))
    except Exception:
        return None

# ---------------- datapack ----------------
items = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/items/*.xml"))):
    for it in ET.parse(f).getroot().iter("item"):
        d = {s.get("name"): s.get("val") for s in it.findall("set")}
        items[int(it.get("id"))] = dict(name=(it.get("name") or "").strip(), type=it.get("type"), etc=d.get("etcitem_type"),
            price=to_int(d.get("price")) or 0, sell=d.get("is_sellable", "true"), trade=d.get("is_tradable", "true"),
            drop=d.get("is_dropable", "true"), destroy=d.get("is_destroyable", "true"), deposit=d.get("is_depositable", "true"),
            quest=d.get("is_questitem", "false"), crystal=d.get("crystal_type", ""), bodypart=d.get("bodypart", ""))

npcs = {}
drop = collections.defaultdict(set)
spoil = collections.defaultdict(set)
adena_ev = {}
for f in glob.glob(os.path.join(DATA, "stats/npcs/**/*.xml"), recursive=True):
    for n in ET.parse(f).getroot().findall("npc"):
        nid = int(n.get("id"))
        npcs[nid] = dict(name=n.get("name") or "", level=to_int(n.get("level")) or 0, type=n.get("type") or "")
        ev = 0.0
        for dl in n.iter("drop"):
            for g in dl:
                gc = float(g.get("chance", "100")) / 100.0
                for x in g.iter("item"):
                    drop[int(x.get("id"))].add(nid)
                    if int(x.get("id")) == 57:
                        ev += gc * float(x.get("chance", "100")) / 100.0 * (float(x.get("min", "1")) + float(x.get("max", "1"))) / 2.0
        adena_ev[nid] = ev
        for sl in n.iter("spoil"):
            for x in sl.iter("item"):
                spoil[int(x.get("id"))].add(nid)

recipes = {}
ingredients = set()
for it in ET.parse(os.path.join(DATA, "Recipes.xml")).getroot().iter("item"):
    recipes[int(it.get("recipeId"))] = it
    for x in it.findall("ingredient"):
        ingredients.add(int(x.get("id")))

buys = collections.defaultdict(set)
for f in sorted(glob.glob(os.path.join(DATA, "buylists/*.xml"))):
    root = ET.parse(f).getroot()
    ns = [int(n.text) for n in root.iter("npc") if n.text and n.text.strip().isdigit()]
    for it in root.iter("item"):
        buys[int(it.get("id"))].update(ns)

quest_dirs = {}
qroot = os.path.join(DATA, "scripts/quests")
for d in os.listdir(qroot):
    m = re.match(r"Q0*(\d+)_", d)
    if m:
        quest_dirs[int(m.group(1))] = os.path.join(qroot, d)

def quest_text(qid):
    d = quest_dirs.get(qid)
    if not d:
        return None
    txt = ""
    for f in glob.glob(os.path.join(d, "*")):
        if os.path.isfile(f):
            txt += open(f, encoding="utf-8", errors="replace").read()
    return txt

enchant_scrolls = set()
ep = os.path.join(DATA, "EnchantItemData.xml")
if os.path.exists(ep):
    for e in ET.parse(ep).getroot().iter():
        if e.get("id") and e.tag.lower().endswith("scroll"):
            enchant_scrolls.add(int(e.get("id")))

validation = []
stats = collections.OrderedDict()
outputs = {}

def record(section, row, status, stored_row, note):
    validation.append([section, row, status, digest(stored_row) if stored_row is not None else "", note])
    stats.setdefault(section, collections.Counter())[status] += 1

def bracket_ids(text):
    return [int(x) for x in re.findall(r"\[(\d+)\]", text or "")]

def ids_exist(text, probs, what="item"):
    for i in bracket_ids(text):
        if i not in items and i not in npcs:
            probs.append("%s %d missing" % (what, i))

# ---------------- loot ----------------
DEC = [
    ("Сравнить с собственной ролью", "GEAR"),
    ("Изучить при нужном рецепте", "RECIPE"),
    ("Сохранить целевой запас для крафта", "CRAFT_MATERIAL"),
    ("Сохранить для нужного будущего навыка", "SPELLBOOK"),
    ("Сопоставить назначение и спрос", "OTHER"),
    ("Не продавать NPC; сдавать", "QUEST_TURNIN"),
    ("Оставить нужный расходник", "CONSUMABLE"),
    ("Сохранить для плановой заточки", "ENCHANT_SCROLL"),
    ("Поднять и использовать эффект", "HERB"),
    ("Оставить для Seven Signs", "CURRENCY"),
    ("Ивентовый предмет", "EVENT"),
    ("Оставить. Это денежный доход", "ADENA"),
    ("Сохранить для клана", "CLAN"),
]
loot = read(os.path.join(SRC, "loot.csv"))
loot_out = [["item_id", "name", "kind", "decision", "npc_sell", "store_ok", "sellable", "tradeable", "droppable", "destroyable",
             "depositable", "quest_item", "craft_use", "quest_ids", "recipe_ids", "source_row"]]
loot_dec = collections.Counter()
count_diff = 0
for idx, r in enumerate(loot[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    probs = []
    notes = []
    iid = to_int(r[0])
    it = items.get(iid)
    if it is None:
        record("loot", idx, "mismatched", None, "item %s missing" % r[0])
        continue
    if it["name"].lower() != r[1].strip().lower():
        probs.append("name '%s' != '%s'" % (r[1], it["name"]))
    ref = to_float(r[10])
    if ref is not None and int(ref) != it["price"]:
        probs.append("reference price %s != %d" % (r[10], it["price"]))
    sell = to_float(r[11])
    if sell is not None and int(sell) != it["price"] // 2:
        probs.append("npc sell %s != %d" % (r[11], it["price"] // 2))
    quest_row = r[2].startswith("Квестовый")
    # listed drop/spoil examples must be real sources in the NPC templates
    ex = 0
    for m in re.finditer(r"(drop|spoil): [^\[\n]+\[(\d+)\]", r[8]):
        ex += 1
        nid = int(m.group(2))
        if nid not in (drop[iid] if m.group(1) == "drop" else spoil[iid]):
            probs.append("%s example NPC %d does not list item" % (m.group(1), nid))
    if not quest_row:
        dc, sc = to_int(r[5]) or 0, to_int(r[6]) or 0
        if dc != len(drop[iid]) or sc != len(spoil[iid]):
            count_diff += 1
            notes.append("npc counts sheet %d/%d vs all templates %d/%d (sheet counts lv<=76 sources)" % (dc, sc, len(drop[iid]), len(spoil[iid])))
        if dc + sc > 0 and ex == 0 and not drop[iid] and not spoil[iid]:
            probs.append("no datapack source")
    decision = None
    for pre, code in DEC:
        if r[18].startswith(pre):
            decision = code
            break
    if decision is None:
        probs.append("unknown decision text")
    qids = []
    if quest_row or decision == "QUEST_TURNIN":
        for q in re.findall(r"Q0*(\d+)_", r[16]):
            q = int(q)
            txt = quest_text(q)
            if txt is None:
                probs.append("quest %d script missing" % q)
            elif not re.search(r"\b%d\b" % iid, txt):
                probs.append("item not referenced in quest %d script" % q)
            else:
                qids.append(q)
        for n in bracket_ids(r[16]):
            if n not in npcs:
                probs.append("quest NPC %d missing" % n)
        if not qids and not probs:
            probs.append("quest turn-in without quest id")
    craft_use = ""
    rids = []
    if decision == "RECIPE":
        rids = [x for x in [iid] if x in recipes]
        if not rids:
            probs.append("recipe item not in Recipes.xml")
    if decision == "CRAFT_MATERIAL":
        craft_use = "ingredient" if iid in ingredients else ""
        if iid not in ingredients:
            notes.append("material not used by any recipe in Recipes.xml")
    if decision == "ENCHANT_SCROLL" and enchant_scrolls and iid not in enchant_scrolls:
        probs.append("not an enchant scroll in EnchantItemData.xml")
    kind = it["type"] + ("/" + it["etc"] if it["etc"] else "")
    store_ok = "1" if r[12].startswith("Да") else "0"
    stored = [iid, it["name"], kind, decision or "", sell if sell is not None else "", store_ok,
              "0" if it["sell"] == "false" else "1", "0" if it["trade"] == "false" else "1", "0" if it["drop"] == "false" else "1",
              "0" if it["destroy"] == "false" else "1", "0" if it["deposit"] == "false" else "1", "1" if it["quest"] == "true" else "0",
              craft_use, ";".join(map(str, qids)), ";".join(map(str, rids)), idx]
    status = "matched" if not probs else "mismatched"
    if status == "matched":
        loot_out.append(stored)
        loot_dec[decision] += 1
    record("loot", idx, status, stored if status == "matched" else None, "; ".join(probs + notes))
outputs["loot_rules.csv"] = loot_out

# ---------------- income ----------------
inc = read(os.path.join(SRC, "income.csv"))
inc_out = [["spot_id", "level_from", "level_to", "calc_level", "stage", "name", "x", "y", "z", "mob_ids", "classes",
            "solo_cost_h", "party_cost_h", "solo_income_h", "solo_net_h", "solo_net_spoil_h", "party_income_h", "party_net_h",
            "party_net_spoil_h", "spoil_extra_solo_h", "source_row"]]
mob_rows = collections.defaultdict(list)
adena_checked = adena_bad = 0
for idx, r in enumerate(inc[1:], start=2):
    if r[1] == "Моб":
        mob_rows[r[0]].append((idx, r))
spots_seen = set()
for idx, r in enumerate(inc[1:], start=2):
    if not any(c.strip() for c in r) or r[1] != "Спот":
        continue
    probs, notes = [], []
    spots_seen.add(r[0])
    lv = re.findall(r"\d+", r[2])
    lf, lt = (int(lv[0]), int(lv[1])) if len(lv) >= 2 else ((int(lv[0]), int(lv[0])) if lv else (0, 0))
    m = re.search(r"(?:X Y|Фикс\.:)\s*(-?\d+)\s+(-?\d+)", r[6])
    mz = re.search(r"Z (-?\d+)", r[6]) or re.search(r"Фикс\.:\s*-?\d+\s+-?\d+\s+(-?\d+)", r[6])
    if not m:
        probs.append("no coordinates")
    x, y = (int(m.group(1)), int(m.group(2))) if m else (0, 0)
    z = int(mz.group(1)) if mz else 0
    mobs = []
    for mm in re.finditer(r"\[(\d+)\] ур\.(\d+)", r[7]):
        nid, nl = int(mm.group(1)), int(mm.group(2))
        if nid not in npcs:
            probs.append("mob %d missing" % nid)
        else:
            if npcs[nid]["level"] != nl:
                probs.append("mob %d level %d != %d" % (nid, nl, npcs[nid]["level"]))
            mobs.append(nid)
    if not mobs:
        probs.append("no mobs")
    # mob link rows of this spot
    linked = []
    for midx, mr in mob_rows.get(r[0], []):
        mm = re.search(r"\[(\d+)\] ур\.(\d+)", mr[7])
        if not mm:
            continue
        nid = int(mm.group(1))
        linked.append(nid)
        if nid not in mobs:
            notes.append("linked mob %d not in spot composition" % nid)
        ev = to_float(mr[9])
        if ev is not None and nid in npcs:
            adena_checked += 1
            if abs(ev - adena_ev.get(nid, 0.0)) > max(0.05, 0.02 * max(ev, 1)):
                adena_bad += 1
                notes.append("mob %d adena EV %.2f vs datapack %.2f" % (nid, ev, adena_ev.get(nid, 0.0)))
    vals = [to_float(r[c]) for c in (33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43)]
    if any(v is None for v in vals[:8]):
        probs.append("scenario numbers missing")
    stored = [r[0], lf, lt, to_float(r[3]) or 0, r[4], r[5], x, y, z, ";".join(map(str, mobs)), r[8],
              vals[0] if vals[0] is not None else "", vals[1] if vals[1] is not None else "",
              (vals[2] or 0) + (vals[3] or 0) if vals[2] is not None else "",
              vals[4] if vals[4] is not None else "", vals[5] if vals[5] is not None else "",
              (vals[6] or 0) + (vals[7] or 0) if vals[6] is not None else "",
              vals[8] if vals[8] is not None else "", vals[9] if vals[9] is not None else "",
              vals[10] if vals[10] is not None else "", idx]
    status = "matched" if not probs else "mismatched"
    if status == "matched":
        inc_out.append(stored)
    record("income", idx, status, stored if status == "matched" else None, "; ".join(probs + notes))
for idx, r in enumerate(inc[1:], start=2):
    if r[1] != "Моб":
        continue
    probs = []
    mm = re.search(r"\[(\d+)\] ур\.(\d+)", r[7])
    if not mm:
        probs.append("mob not parsed")
    else:
        nid, nl = int(mm.group(1)), int(mm.group(2))
        if nid not in npcs:
            probs.append("mob %d missing" % nid)
        elif npcs[nid]["level"] != nl:
            probs.append("mob %d level %d != %d" % (nid, nl, npcs[nid]["level"]))
    if r[0] not in spots_seen:
        probs.append("spot %s missing" % r[0])
    record("income_mob", idx, "matched" if not probs else "mismatched", r if not probs else None, "; ".join(probs))
outputs["income_spots.csv"] = inc_out

# ---------------- routine / budget / market ----------------
def generic(section, fname, id_cols, out_name, transform=None):
    rows = read(os.path.join(SRC, fname))
    out = [rows[0] + ["source_row"]]
    for idx, r in enumerate(rows[1:], start=2):
        if not any(c.strip() for c in r):
            continue
        probs = []
        for c in id_cols:
            if c < len(r):
                for i in bracket_ids(r[c]):
                    if i not in items and i not in npcs:
                        # skill ids in routine are fine; check skills separately below
                        probs.append("id %d not an item or NPC" % i)
        stored = list(r) + [idx]
        if transform:
            transform(r, stored, probs)
        status = "matched" if not probs else "mismatched"
        if status == "matched":
            out.append(stored)
        record(section, idx, status, stored if status == "matched" else None, "; ".join(probs))
    outputs[out_name] = out

skills = set()
for f in glob.glob(os.path.join(DATA, "stats/skills/*.xml")):
    for s in ET.parse(f).getroot().iter("skill"):
        skills.add(int(s.get("id")))

def routine_fix(r, stored, probs):
    # routine ids may be skills (buff durations) or items/NPCs
    for p in list(probs):
        i = int(re.search(r"\d+", p).group(0))
        if i in skills:
            probs.remove(p)

generic("routine", "routine.csv", [4], "routine.csv", routine_fix)

ARCH = {"Тяжёлый танк": "tank", "Лук": "archer", "Кинжал": "dagger", "Маг-нюкер": "nuker", "Саммонер": "summoner",
        "Хилер": "healer", "Баффер": "buffer", "Гном": "dwarf"}

budget = read(os.path.join(SRC, "budget.csv"))
bud_out = [["section", "archetype", "grade", "level_from", "level_to", "variant", "weapon_id", "item_ids", "npc_total", "reserve",
            "buy_first", "source_row"]]
for idx, r in enumerate(budget[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    probs, notes = [], []
    ids = []
    for c in (4, 6, 7, 11):
        for i in bracket_ids(r[c]):
            if i not in items and i not in npcs:
                probs.append("item %d missing" % i)
            elif i not in ids:
                ids.append(i)
    sec = r[0]
    arch = ARCH.get(r[1], r[1])
    grade, lf, lt = "", 0, 0
    m = re.match(r"(\w+) / (\d+)[–-](\d+)", r[2])
    if m:
        grade, lf, lt = m.group(1), int(m.group(2)), int(m.group(3))
    variant = "rich" if r[3].startswith("Для богатых") else ("economy" if r[3].startswith("Народный") else r[3])
    weapon = bracket_ids(r[4])[0] if bracket_ids(r[4]) else 0
    if sec == "Бюджет экипировки" and weapon and weapon in items and items[weapon]["type"] != "Weapon":
        probs.append("weapon %d is not a weapon" % weapon)
    npc_total = to_int(r[8])
    if npc_total is None:
        notes.append("NPC total unknown (not sold by NPC); runtime uses price chain")
    reserve = to_float(r[12])
    order = r[5]
    first_armor = bool(re.match(r"\s*(Сначала щит|Роба|MP/роба|Дробящее \+ расходники → защита)", order))
    buy_first = "armor" if first_armor else "weapon"
    if sec == "Бюджет экипировки" and r[1] in ("Хилер", "Баффер", "Тяжёлый танк"):
        buy_first = "armor"
    stored = [sec, arch, grade, lf, lt, variant, weapon, ";".join(map(str, ids)), npc_total if npc_total is not None else "",
              reserve if reserve is not None else "", buy_first, idx]
    status = "matched" if not probs else "mismatched"
    if status == "matched":
        bud_out.append(stored)
    record("budget", idx, status, stored if status == "matched" else None, "; ".join(probs + notes))
outputs["budget.csv"] = bud_out

market = read(os.path.join(SRC, "market.csv"))
mk_out = [market[0] + ["source_row"]]
for idx, r in enumerate(market[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    probs = []
    for i in bracket_ids(r[3]):
        if i not in items:
            probs.append("item %d missing" % i)
    stored = list(r) + [idx]
    status = "matched" if not probs else "mismatched"
    if status == "matched":
        mk_out.append(stored)
    record("market", idx, status, stored if status == "matched" else None, "; ".join(probs))
outputs["market.csv"] = mk_out

outputs["validation.csv"] = [["section", "row", "status", "sha256", "note"]] + validation

def render(rows):
    s = io.StringIO()
    csv.writer(s, lineterminator="\n").writerows(rows)
    return s.getvalue()

changed = []
for name, rows in outputs.items():
    text = render(rows)
    path = os.path.join(KB, name)
    if WRITE:
        os.makedirs(KB, exist_ok=True)
        with open(path, "w", encoding="utf-8", newline="") as f:
            f.write(text)
    else:
        old = open(path, encoding="utf-8").read() if os.path.exists(path) else None
        if old != text:
            changed.append(name)

for sec, c in stats.items():
    print(sec, dict(c), "total", sum(c.values()))
print("loot decisions", dict(loot_dec))
print("loot npc-count differences (informational)", count_diff)
print("mob adena EV checked", adena_checked, "differing", adena_bad)
if changed:
    print("DIFFERS:", changed)
    sys.exit(1)
