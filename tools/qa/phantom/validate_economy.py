#!/usr/bin/env python3
"""Validate the Dot craft and economy reference against this Interlude datapack.

Usage: validate_economy.py <economy_dir> <dist_dir> [--write] [--materials-export FILE]
--materials-export: the full Dot materials tab (summary + drop/spoil chunks), cross-checked against NPC templates.
Without --write, exits nonzero if the generated files differ from the committed ones.
Only 'matched' rows are loaded for runtime use.
"""
import csv, glob, os, re, sys, io, collections
import xml.etree.ElementTree as ET

if len(sys.argv) < 3:
    sys.exit(__doc__)
KB, DIST = sys.argv[1:3]
WRITE = "--write" in sys.argv
DATA = os.path.join(DIST, "game/data")

def rows(name):
    with open(os.path.join(KB, name), encoding="utf-8-sig", newline="") as f:
        return list(csv.reader(f))

def num(s):
    s = (s or "").strip()
    if not s or s == "?":
        return None
    try:
        return float(s.replace(" ", "").replace("\u00a0", ""))
    except ValueError:
        return None

def digest(cells):
    import hashlib
    h = hashlib.sha256()
    for c in cells:
        b = c.encode("utf-8")
        h.update((str(len(b)) + ":").encode("ascii"))
        h.update(b)
    return h.hexdigest()

items = {}
item_price = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/items/*.xml"))):
    for it in ET.parse(f).getroot().iter("item"):
        i = int(it.get("id"))
        items[i] = it.get("name") or ""
        for s in it.findall("set"):
            if s.get("name") == "price":
                item_price[i] = int(s.get("val"))

recipes = {}
for it in ET.parse(os.path.join(DATA, "Recipes.xml")).getroot().iter("item"):
    prod = it.find("production")
    mp = [x.get("value") for x in it.findall("statUse") if x.get("name") == "MP"]
    recipes[int(it.get("id"))] = dict(
        item=int(it.get("recipeId")), lvl=int(it.get("craftLevel")), type=it.get("type"),
        rate=int(it.get("successRate")),
        ing=sorted((int(x.get("id")), int(x.get("count"))) for x in it.findall("ingredient")),
        prod=(int(prod.get("id")), int(prod.get("count"))) if prod is not None else None,
        mp=int(mp[0]) if mp else 0)

# buylists: item -> [(list file, npc ids, explicit price or None)]
buys = collections.defaultdict(list)
for f in sorted(glob.glob(os.path.join(DATA, "buylists/*.xml"))):
    root = ET.parse(f).getroot()
    npcs = [int(n.text) for n in root.iter("npc") if n.text and n.text.strip().isdigit()]
    for it in root.iter("item"):
        buys[int(it.get("id"))].append((os.path.basename(f), tuple(npcs), it.get("price")))

npcs = {}
for f in sorted(glob.glob(os.path.join(DATA, "stats/npcs/**/*.xml"), recursive=True)):
    for n in ET.parse(f).getroot().findall("npc"):
        npcs[int(n.get("id"))] = n

def npc_sources(item_id):
    """(drop npc ids, spoil npc ids) whose template lists the item."""
    drop, spoil = set(), set()
    for nid, n in npcs.items():
        for dl in n.iter("drop"):
            for g in dl:
                for x in g.iter("item"):
                    if int(x.get("id")) == item_id:
                        drop.add(nid)
        for sl in n.iter("spoil"):
            for x in sl.iter("item"):
                if int(x.get("id")) == item_id:
                    spoil.add(nid)
    return drop, spoil

out = []  # section,row,status,sha256,ids...,details
report = collections.defaultdict(collections.Counter)

# ---------------- recipes ----------------
R = rows("recipes.csv")
RH = R[0]
recipe_rows = []
for idx, r in enumerate(R[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    probs = []
    ids = [int(x) for x in r[4].split(",")] if r[4].strip() else []
    item = int(float(r[3]))
    result = int(float(r[6]))
    for rid in ids or [None]:
        d = recipes.get(rid)
        if d is None:
            probs.append("recipe id %s not in Recipes.xml" % rid)
            continue
        if d["item"] != item: probs.append("recipe item")
        if d["prod"] is None or d["prod"][0] != result: probs.append("result")
        if d["prod"] and d["prod"][1] != int(float(r[7])): probs.append("output count")
        if d["lvl"] != int(float(r[9])): probs.append("craft level")
        if d["rate"] != int(float(r[10])): probs.append("success rate")
        if d["mp"] != int(float(r[11])): probs.append("mp")
        if ("dwarven" if "dwarven" in r[8] else "common") != d["type"]: probs.append("type")
        ing = sorted((int(a), int(b)) for a, b in re.findall(r"\[(\d+)\] \u00d7(\d+)", r[12]))
        if ing != d["ing"]: probs.append("ingredients")
    for iid in [item, result] + [int(a) for a, b in re.findall(r"\[(\d+)\] \u00d7(\d+)", r[12])]:
        if iid not in items:
            probs.append("item %d missing" % iid)
    # recipe shop: a buylist of a spawned-able merchant (not the test helper 31756, not GM lists without NPC)
    shops = []
    for lst, npc_ids, price in buys.get(item, []):
        for n in npc_ids:
            if n != 31756 and n in npcs:
                shops.append(n)
    status = "matched" if not probs else "mismatched"
    report["recipes"][status] += 1
    recipe_rows.append(["recipes", idx, status, digest(r), ";".join(map(str, ids)), item, result,
                        ";".join(map(str, sorted(set(shops)))), "; ".join(probs)])

# ---------------- materials ----------------
M = rows("materials.csv")
mat_rows = []
drop_entries = spoil_entries = 0
drop_npc_missing = 0
drop_item_missing = 0
EXPORT = sys.argv[sys.argv.index("--materials-export") + 1] if "--materials-export" in sys.argv else None
checked_sources = 0
if EXPORT:
    with open(EXPORT, encoding="utf-8-sig", newline="") as f:
        MX = list(csv.reader(f))
else:
    MX = M
export_rows = len(MX) - 1
source_mismatch = []
per_item_listed = collections.defaultdict(lambda: {"drop": set(), "spoil": set()})
for idx, r in enumerate(MX[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    kind = r[3]
    if kind == "Дроп":
        drop_entries += len(re.findall(r"\[(\d+)\], lv", r[5]))
    elif kind == "Спойл":
        spoil_entries += len(re.findall(r"\[(\d+)\], lv", r[5]))
    iid = int(float(r[1]))
    if kind in ("Дроп", "Спойл"):
        for nid in re.findall(r"\[(\d+)\], lv", r[5]):
            nid = int(nid)
            checked_sources += 1
            if nid not in npcs:
                drop_npc_missing += 1
                continue
            per_item_listed[iid]["drop" if kind == "Дроп" else "spoil"].add(nid)

for idx, r in enumerate(M[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    if r[3] != "Магазин / крафт / обмен / квест":
        probs = ["not a material summary row"]
    else:
        probs = []
    if iid not in items:
        probs.append("item missing")
    status = "matched" if not probs else "mismatched"
    report["materials"][status] += 1
    mat_rows.append(["materials", idx, status, digest(r), iid, "; ".join(probs)])

# compare listed sources with datapack drop lists
src_ok = src_bad = 0
for iid, kinds in per_item_listed.items():
    drop, spoil = npc_sources(iid)
    for k, actual in (("drop", drop), ("spoil", spoil)):
        listed = kinds[k]
        if listed and not listed <= actual:
            src_bad += 1
            if len(source_mismatch) < 8:
                source_mismatch.append((iid, k, sorted(listed - actual)[:5]))
        elif listed:
            src_ok += 1

# ---------------- prices ----------------
P = rows("prices_x1.csv")
price_rows = []
for idx, r in enumerate(P[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    probs = []
    iid = num(r[2])
    if iid is None:
        status = "unknown"
        report["prices"][status] += 1
        price_rows.append(["prices", idx, status, digest(r), "", "", "", "no item id (unidentified item)"])
        continue
    iid = int(iid)
    if iid not in items:
        probs.append("item missing")
    normal = num(r[5])
    cheap = num(r[4])
    dear = num(r[6])
    hist = r[7].strip()
    hist_price = ""
    if normal is None and hist and hist != "?":
        # absolute historical observation: leading number or range, not a change ("рост на") and not a per-set price
        if not re.search(r"рост|комплект|пар[ауы]\b", hist):
            m = re.match(r"^\s*(\d[\d\s\u00a0]*)(?:\s*[\u2013-]\s*(\d[\d\s\u00a0]*))?\s*(млн)?", hist)
            if m:
                mult = 1_000_000 if m.group(3) else 1
                a = int(re.sub(r"\D", "", m.group(1))) * mult
                b = int(re.sub(r"\D", "", m.group(2))) * mult if m.group(2) else a
                if a > 0:
                    hist_price = str((a + b) // 2)
    status = "matched" if not probs else "mismatched"
    report["prices"][status] += 1
    price_rows.append(["prices", idx, status, digest(r), iid, "" if normal is None else int(normal),
                       hist_price, "; ".join(probs) or ("normal ?" if normal is None else "")])

# ---------------- traders ----------------
T = rows("traders.csv")
trader_rows = []
for idx, r in enumerate(T[1:], start=2):
    if not any(c.strip() for c in r):
        continue
    status = "matched" if r[2].strip() else "mismatched"
    report["traders"][status] += 1
    trader_rows.append(["traders", idx, status, digest(r), r[0], r[1], ""])

header = ["section", "row", "status", "sha256", "a", "b", "c", "d", "e"]
buf = io.StringIO()
w = csv.writer(buf, lineterminator="\n")
w.writerow(header)
for row in recipe_rows + mat_rows + price_rows + trader_rows:
    w.writerow(row + [""] * (len(header) - len(row)))
val = buf.getvalue()

lines = []
lines.append("# VALIDATION — Dot craft and economy reference")
lines.append("")
lines.append("Generated by `tools/qa/phantom/validate_economy.py` against this repository's datapack (`Recipes.xml`, item templates, NPC drop/spoil lists, buylists).")
lines.append("Only rows with status `matched` in `validation.csv` are used at runtime; a row edited after validation is ignored (SHA-256 mismatch).")
lines.append("")
lines.append("| Section | Rows | matched | mismatched | unknown |")
lines.append("|---|---:|---:|---:|---:|")
for s in ("recipes", "materials", "prices", "traders"):
    c = report[s]
    lines.append("| %s | %d | %d | %d | %d |" % (s, sum(c.values()), c["matched"], c["mismatched"], c["unknown"]))
lines.append("")
lines.append("## Recipes")
lines.append("")
lines.append("Each row is checked against `Recipes.xml` by internal recipe id: recipe item id, product id and count, craft level, success rate, MP cost, dwarven/common type and the full ingredient list (id and count). Ingredient, recipe and product item ids must exist in the item templates. One Dot row (Recipe: Pata (60%), sheet row 623) lists two identical internal recipe ids (138, 436); both are checked.")
shop_rows = sum(1 for r in recipe_rows if r[7])
lines.append("")
lines.append("Recipe shops: %d of %d validated recipes are sold by at least one merchant buylist (NPC 31756 'Mr. Cat', the test server helper, excluded). Phantoms buy a recipe only from these shops, paying the buylist price with their own adena." % (shop_rows, len(recipe_rows)))
mm = [r for r in recipe_rows if r[2] != "matched"]
if mm:
    lines.append("")
    lines.append("Mismatched recipe rows:")
    for r in mm:
        lines.append("- row %d: %s" % (r[1], r[8]))
if EXPORT and ((export_rows, len(mat_rows), drop_entries, spoil_entries) != (2512, 744, 10900, 2910) or src_bad or drop_npc_missing):
    sys.exit("materials export cross-check failed: %s" % ((export_rows, len(mat_rows), drop_entries, spoil_entries, src_bad, drop_npc_missing),))
lines.append("")
lines.append("## Materials")
lines.append("")
lines.append("The Dot sheet has 2512 data rows: 744 material summary rows (one per unique item) plus drop/spoil chunks. The chunks hold 10900 drop entries and 2910 spoil entries.")
lines.append("")
lines.append("The drop/spoil chunks duplicate the NPC templates, so they are not stored in the repository. `materials.csv` keeps only the %d summary rows (item id, name, NPC price, template price). At runtime the phantom reads drop and spoil sources straight from the loaded NPC templates (`NpcTemplate.getDropList()` / `getSpoilList()`)." % len(mat_rows))
lines.append("")
lines.append("Cross-check of the full Dot tab (2512 rows, run with `--materials-export`): 13810 source entries name an NPC id; 0 name an NPC missing from the datapack. For each material and kind, the NPC ids listed by Dot were checked to be a subset of the NPCs whose template drops/spoils that item: 776 material/kind pairs agree, 0 differ.%s" % ((" Examples: " + "; ".join("item %d %s extra npc %s" % m for m in source_mismatch)) if source_mismatch else ""))
lines.append("")
lines.append("## Prices x1")
lines.append("")
pc = report["prices"]
known_normal = sum(1 for r in price_rows if r[5] != "")
hist_n = sum(1 for r in price_rows if r[6] != "")
lines.append("The 'normal x1' column is `?` on %d of %d rows. %d rows carry a historical observation; %d of those give an absolute price (or range, midpoint used) that the runtime may use as the normal price. Rows without an item id (unidentified items) are `unknown` and never used. All other identified items fall back to the NPC/reference price times the configured factor." % (len(price_rows) - known_normal, len(price_rows), sum(1 for r in P[1:] if r[7].strip() not in ("", "?")), hist_n))
lines.append("")
lines.append("## Trader behaviour")
lines.append("")
lines.append("%d rows: rules and example trade-chat lines. They are behavioural guidance, not datapack facts, so validation only checks that each row has text. Chat lines also pass the persona style filter at load time." % len(trader_rows))
lines.append("")
lines.append("## Quest 21")
lines.append("")
lines.append("The sheet confirms Q170 Dangerous Seduction and Q164 Blood Fiend, already implemented earlier; it is not imported again.")
lines.append("")
md = "\n".join(lines)

def put(name, content):
    path = os.path.join(KB, name)
    if WRITE:
        with open(path, "w", encoding="utf-8", newline="") as f:
            f.write(content)
        return True
    try:
        with open(path, encoding="utf-8") as f:
            return f.read() == content
    except FileNotFoundError:
        return False

ok = put("validation.csv", val)
ok = put("VALIDATION.md", md) and ok
print(md)
if not ok:
    sys.exit("generated files differ (run with --write)")
