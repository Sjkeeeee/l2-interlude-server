#!/usr/bin/env python3
"""Validate the Dot phantom knowledge base against the Interlude datapack.

Usage: validate.py <kb_dir> <dist_dir> [--write]
Reads <kb_dir>/*.csv, writes <kb_dir>/validation.csv (per-row status) and <kb_dir>/VALIDATION.md.
Status: matched / mismatched / unknown. Only 'matched' rows may be used at runtime.
"""
import csv, glob, os, re, sys, math, collections
import xml.etree.ElementTree as ET

KB, DIST = sys.argv[1], sys.argv[2]
WRITE = "--write" in sys.argv
DATA = os.path.join(DIST, "game/data")

def norm(s):
    s = (s or "").lower().replace("\u2019", "'").replace("\u2018", "'").replace("\u2013", "-").replace("\u2014", "-")
    s = s.replace("'", "").replace("\u0451", "\u0435")
    return re.sub(r"\s+", " ", s).strip()

# ---------------- datapack ----------------
npcs = {}
for f in glob.glob(DATA + "/stats/npcs/*.xml"):
    for m in re.finditer(r'<npc id="(\d+)" level="(\d+)" type="([^"]+)" name="([^"]*)"', open(f, encoding="utf-8").read()):
        npcs[int(m.group(1))] = dict(level=int(m.group(2)), type=m.group(3), name=m.group(4))
npc_by_name = collections.defaultdict(list)
for i, n in npcs.items():
    npc_by_name[norm(n["name"])].append(i)

skills = {}
skill_by_name = collections.defaultdict(set)
for f in glob.glob(DATA + "/stats/skills/*.xml"):
    for m in re.finditer(r'<skill id="(\d+)" levels="(\d+)" name="([^"]*)"', open(f, encoding="utf-8").read()):
        skills[int(m.group(1))] = (m.group(3), int(m.group(2)))
        skill_by_name[norm(m.group(3))].add(int(m.group(1)))

items = {}
item_by_name = collections.defaultdict(set)
for f in glob.glob(DATA + "/stats/items/*.xml"):
    for m in re.finditer(r'<item id="(\d+)"[^>]*? name="([^"]*)"', open(f, encoding="utf-8").read()):
        items[int(m.group(1))] = m.group(2)
        item_by_name[norm(m.group(2))].add(int(m.group(1)))

# spawns: npc id -> list of (x, y, z)
spawns = collections.defaultdict(list)
for f in glob.glob(DATA + "/spawns/**/*.xml", recursive=True):
    try:
        root = ET.parse(f).getroot()
    except Exception:
        continue
    for sp in root.iter("spawn"):
        terr = sp.find("territory")
        if terr is not None:
            nodes = [(int(n.get("x")), int(n.get("y"))) for n in terr.findall("node")]
            if not nodes:
                continue
            cx = sum(p[0] for p in nodes) // len(nodes)
            cy = sum(p[1] for p in nodes) // len(nodes)
            cz = (int(terr.get("minZ", "0")) + int(terr.get("maxZ", "0"))) // 2
            for n in sp.findall("npc"):
                if n.get("x") is None:
                    spawns[int(n.get("id"))].append((cx, cy, cz))
                else:
                    spawns[int(n.get("id"))].append((int(n.get("x")), int(n.get("y")), int(n.get("z"))))
        else:
            for n in sp.findall("npc"):
                if n.get("x") is not None:
                    spawns[int(n.get("id"))].append((int(n.get("x")), int(n.get("y")), int(n.get("z"))))

raid = {}
rb_sql = os.path.join(DIST, "db_installer/sql/game/raidboss_spawnlist.sql")
for m in re.finditer(r"\((\d+),(-?\d+),(-?\d+),(-?\d+),", open(rb_sql, encoding="utf-8").read()):
    raid.setdefault(int(m.group(1)), (int(m.group(2)), int(m.group(3)), int(m.group(4))))

zones = []  # (key, en, ru, min, max, x, y, z)
for line in open(DATA + "/phantom/zones.tsv", encoding="utf-8"):
    if line.startswith("#") or not line.strip():
        continue
    f = line.rstrip("\n").split("\t")
    if len(f) < 6:
        continue
    x, y, z = [int(v) for v in f[5].split(",")]
    zones.append((f[0], f[1], f[2], int(f[3]), int(f[4]), x, y, z))

def zone_by_name(name):
    n = norm(name)
    if not n or n == "?":
        return None
    for z in zones:
        if n in (norm(z[1]), norm(z[2])):
            return z
    # loose: containment either way, prefer longest
    best = None
    for z in zones:
        zn = norm(z[1])
        if len(zn) >= 6 and (zn in n or (len(n) >= 6 and n in zn)):
            if best is None or len(zn) > len(norm(best[1])):
                best = z
    return best

def dist2(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])

# ---------------- helpers ----------------
def rows_of(fn):
    with open(os.path.join(KB, fn), encoding="utf-8", newline="") as fh:
        return list(csv.reader(fh))

results = {}   # section -> list of dict(row, status, reason, extra)
counts = {}

def add(section, row, status, reason, **extra):
    results.setdefault(section, []).append(dict(row=row, status=status, reason=reason, **extra))

# ---------------- 1. locations ----------------
loc_rows = rows_of("1_locations.csv")
for idx, r in enumerate(loc_rows[1:], 1):
    band, zone, sub, mobs = r[0], r[1], r[2], r[3]
    m = re.match(r"\s*(.+?)\s*\((\d+)\)\s*$", mobs)
    if not m:
        add("locations", idx, "unknown", "mob name/level not parsed: " + mobs)
        continue
    mob_name, mob_lv = m.group(1), int(m.group(2))
    ids = npc_by_name.get(norm(mob_name), [])
    mon = [i for i in ids if npcs[i]["type"] in ("Monster", "RaidBoss")]
    if not mon:
        add("locations", idx, "unknown", "mob not found in npc XML: " + mob_name)
        continue
    lvl_ok = [i for i in mon if npcs[i]["level"] == mob_lv]
    if not lvl_ok:
        add("locations", idx, "mismatched", "mob %s level %d in KB, datapack %s" % (mob_name, mob_lv, "/".join(str(npcs[i]["level"]) for i in mon)), npc=mon[0])
        continue
    nid = lvl_ok[0]
    pts = spawns.get(nid, [])
    if not pts:
        add("locations", idx, "unknown", "mob %s (%d) has no spawn in datapack" % (mob_name, nid), npc=nid)
        continue
    # zone: prefer subzone, then zone
    z = None
    zname = None
    for cand in (sub, zone):
        if cand and cand.strip() != "?":
            zz = zone_by_name(cand)
            if zz:
                z, zname = zz, cand
                break
    if z is None:
        # anchor on the mob's own spawns: largest cluster of spawn points
        best = None
        for p in pts:
            near = [q for q in pts if dist2(p, q) <= 4000]
            if best is None or len(near) > len(best[1]):
                best = (p, near)
        p = best[0]
        add("locations", idx, "matched", "mob %s (%d) lv %d spawned (%d spawn areas); zone name not in zones.tsv, anchor = mob spawn" % (mob_name, nid, mob_lv, len(pts)),
            npc=nid, x=p[0], y=p[1], zz=p[2], zonekey="", spot="kb_" + re.sub(r"[^a-z0-9]+", "_", norm(sub if sub and sub != "?" else zone)).strip("_"))
        continue
    near = [p for p in pts if dist2(p, (z[5], z[6])) <= 8000 and abs(p[2] - z[7]) <= 3000]
    if not near:
        d = min(dist2(p, (z[5], z[6])) for p in pts)
        add("locations", idx, "mismatched", "mob %s (%d) exists but no spawn within 8000 of zone '%s' (%s); nearest spawn %.0f away" % (mob_name, nid, zname, z[0], d), npc=nid)
        continue
    p = min(near, key=lambda q: dist2(q, (z[5], z[6])))
    add("locations", idx, "matched", "mob %s (%d) lv %d spawned near zone '%s' (%s)" % (mob_name, nid, mob_lv, zname, z[0]),
        npc=nid, x=p[0], y=p[1], zz=p[2], zonekey=z[0], spot=z[0])

# ---------------- 2. raid bosses ----------------
rb_rows = rows_of("2_raid_bosses.csv")
for idx, r in enumerate(rb_rows[1:], 1):
    lvl_s, name, loc, status = r[0], r[1], r[2], r[9]
    mid = re.search(r"ID (\d+)", status)
    nid = int(mid.group(1)) if mid else None
    if nid is None:
        ids = npc_by_name.get(norm(name), [])
        nid = ids[0] if ids else None
    if nid is None or nid not in npcs:
        add("raid_bosses", idx, "unknown", "boss id not found: " + name)
        continue
    n = npcs[nid]
    try:
        lvl = int(float(lvl_s))
    except ValueError:
        lvl = None
    if norm(n["name"]) != norm(name) and norm(name) not in norm(n["name"]) and norm(n["name"]) not in norm(name):
        add("raid_bosses", idx, "mismatched", "id %d is '%s' in datapack, KB says '%s'" % (nid, n["name"], name), npc=nid)
        continue
    if lvl is None:
        add("raid_bosses", idx, "unknown", "level not parsed", npc=nid)
        continue
    if n["level"] != lvl:
        add("raid_bosses", idx, "mismatched", "id %d %s: KB level %d, datapack level %d" % (nid, n["name"], lvl, n["level"]), npc=nid)
        continue
    mx = re.search(r"main xyz (-?\d+), (-?\d+), (-?\d+)", loc)
    sp = raid.get(nid)
    if mx and sp:
        p = (int(mx.group(1)), int(mx.group(2)), int(mx.group(3)))
        if dist2(p, sp) > 3000 or abs(p[2] - sp[2]) > 1500:
            add("raid_bosses", idx, "mismatched", "id %d xyz %s differs from raidboss_spawnlist %s" % (nid, p, sp), npc=nid)
            continue
    # skill refs like (4177/2)
    bad = []
    for sid, slv in re.findall(r"\((\d{3,5})/(\d+)\)", r[5]):
        sid, slv = int(sid), int(slv)
        if sid not in skills:
            bad.append("%d missing" % sid)
        elif slv > skills[sid][1]:
            bad.append("%d/%d > max %d" % (sid, slv, skills[sid][1]))
    if bad:
        add("raid_bosses", idx, "mismatched", "skill refs: " + ", ".join(bad), npc=nid)
        continue
    note = "id %d %s lv %d ok" % (nid, n["name"], lvl) + ("" if sp else "; no raidboss_spawnlist entry") + ("" if mx else "; no xyz in KB")
    add("raid_bosses", idx, "matched", note, npc=nid)

# ---------------- skill / item name extraction ----------------
def skill_names_in(text):
    t = norm(text)
    found = set()
    for nm, ids in skill_by_name.items():
        if len(nm) < 4:
            continue
        if re.search(r"(?<![a-z])" + re.escape(nm) + r"(?![a-z])", t):
            found.add(nm)
    return found

def item_names_in(text):
    t = norm(text)
    found = set()
    for nm in item_by_name:
        if len(nm) < 5:
            continue
        if re.search(r"(?<![a-z0-9])" + re.escape(nm) + r"(?![a-z0-9])", t):
            found.add(nm)
    return found

# ---------------- 3. party and buffs ----------------
CLASS_WORDS = {}
pb_rows = rows_of("3_party_buffs.csv")
for idx, r in enumerate(pb_rows[1:], 1):
    text = " ".join(r[2:6])
    sk = skill_names_in(text)
    # buff abbreviations used by the sheet
    abbr = {"vr": "vitality regeneration", "ww": "wind walk"}
    for a, full in abbr.items():
        if re.search(r"\b" + a + r"\b", norm(text)) and full in skill_by_name:
            sk.add(full)
    DANCE = {"fire": "dance of fire", "fury": "dance of fury", "warrior": "dance of the warrior", "vampire": "dance of the vampire",
             "hunter": "song of hunter", "earth": "song of earth", "warding": "song of warding", "wind": "song of wind", "water": "song of water",
             "battle": "chant of battle", "predator": "chant of predator"}
    dances = r[4]
    for w, full in DANCE.items():
        if re.search(r"\b" + w + r"\b", norm(dances)) and full in skill_by_name:
            sk.add(full)
    latin = re.findall(r"[A-Za-z][A-Za-z' ]{3,}", text)
    if sk:
        add("party_buffs", idx, "matched", "skills found in datapack: " + ", ".join(sorted(sk)), skills=";".join(str(min(skill_by_name[s])) for s in sorted(sk)))
    else:
        add("party_buffs", idx, "unknown", "no skill name resolvable to a datapack skill id")

# ---------------- 4. professions ----------------
def class_enum_names():
    p = os.path.join(DIST, "game/../java/org/l2jmobius/gameserver/entity/actor/enums/player/PlayerClass.java")
    p = os.path.normpath(p)
    if not os.path.exists(p):
        p = os.path.join(DIST, "../java/org/l2jmobius/gameserver/entity/actor/enums/player/PlayerClass.java")
    names = set()
    if os.path.exists(p):
        for m in re.finditer(r"^\s*([A-Z][A-Z_0-9]+)\s*[,(]", open(p, encoding="utf-8").read(), re.M):
            names.add(m.group(1).replace("_", "").lower())
    return names
classes = class_enum_names()
ALIAS = {"overlord": "overlord", "warcryer": "warcryer", "inspector": "inspector", "warsmith": "warsmith", "bountyhunter": "bountyhunter",
         "elvenelder": "elder", "eva's templar": "evatemplar", "eva's saint": "evasaint", "swordmuse": "swordmuse", "sword singer": "swordsinger", "eva's saint": "evasaint", "evas saint": "evasaint",
         "shillien saint": "shilliensaint", "eva's templar": "evatemplar", "shillien templar": "shillientemplar", "fortune seeker": "fortuneseeker", "maestro": "maestro"}
CLASS_ALIAS = {"evas templar": "evatemplar", "evas saint": "evasaint", "elven elder": "elder", "shillien templar": "shillientemplar", "shillien saint": "shilliensaint"}
def class_ok(name):
    n = norm(name).replace("'", "")
    n2 = CLASS_ALIAS.get(n, n).replace(" ", "").replace("_", "")
    return n2 in classes

pr_rows = rows_of("4_professions.csv")
for idx, r in enumerate(pr_rows[1:], 1):
    c2, c3 = r[0], r[1]
    probs = []
    unk = []
    for c in (c2, c3):
        if not class_ok(c):
            unk.append("class not resolved: " + c)
    sk = skill_names_in(r[2] + " " + r[3])
    gear = set()
    for col in r[4:9]:
        gear |= item_names_in(col)
    if unk:
        add("professions", idx, "unknown", "; ".join(unk))
    elif not sk:
        add("professions", idx, "unknown", "no skill name resolved")
    else:
        add("professions", idx, "matched", "classes ok; skills: %d (%s); gear items resolved: %d" % (len(sk), ", ".join(sorted(sk)[:6]), len(gear)),
            skills=";".join(str(min(skill_by_name[s])) for s in sorted(sk)))

# ---------------- 5. pvp ----------------
pv_rows = rows_of("5_pvp.csv")
for idx, r in enumerate(pv_rows[1:], 1):
    text = " ".join(r[1:5])
    sk = skill_names_in(text)
    ids = [int(x) for x in re.findall(r"\bID (\d+)", text)]
    bad = [i for i in ids if i not in skills and i not in items and i not in npcs]
    if bad:
        add("pvp", idx, "mismatched", "unknown ids: " + ",".join(map(str, bad)))
    elif sk or ids:
        add("pvp", idx, "matched", "resolved skills: " + ", ".join(sorted(sk)) if sk else "ids ok")
    else:
        add("pvp", idx, "unknown", "no datapack id or skill name to check (scenario text)")

# ---------------- 6. economy ----------------
ec_rows = rows_of("6_economy.csv")
for idx, r in enumerate(ec_rows[1:], 1):
    name = r[1]
    ids = [int(x) for x in re.findall(r"\bID (\d+)", " ".join(r))]
    it = item_names_in(name)
    exact = norm(name) in item_by_name
    if ids and any(i not in items for i in ids):
        add("economy", idx, "mismatched", "item id not in datapack")
    elif exact or it or ids:
        add("economy", idx, "matched", "item resolved: " + (", ".join(sorted(it)) if it else name))
    else:
        add("economy", idx, "unknown", "item/resource not resolved to an item id: " + name[:60])

# ---------------- 7. chat & culture ----------------
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
cu_rows = rows_of("7_chat_culture.csv")

SLURS = ["хуй", "хуе", "хуё", "пизд", "ебат", "ебан", "ёбан", "ебал", "блят", "бляд", "сука", "суки", "мудак", "мудил", "пидор", "пидар", "пидр", "гандон", "залуп",
         "жоп", "сран", "срать", "дерьм", "говно", "говна", "долбо", "уеб", "уёб", "шлюх", "мраз", "ублюд", "чмо", "дебил", "даун", "идиот", "тупор", "сыкун", "позорищ",
         "negr", "нигер", "ниггер", "хач", "чурк", "хохол", "хохл", "пидр", "fag", "fuck", "shit", "bitch", "dick", "cunt", "retard", "nigg"]
LINK = re.compile(r"(https?://|www\.|\.(ru|com|net|org|ua|info)\b|discord|skype|icq|telegram|vk\.com)", re.I)
RMT = re.compile(r"(кол[ыа]?\b|\bcol\b|\bews\b|вебмани|webmoney|qiwi|киви|руб\b|рубл|\$|долл|реал|real money|донат|платн|за вознагражд|цена|\bцены\b|оплат|прохождени[ея] .{0,20}проф|кач для|продам акк|куплю акк|аккаунт)", re.I)
CONTACT = re.compile(r"(\bпм\b|\bлс\b|\bpm\b|в приват|пиши|пишите|писать|обращ|тимспик|\bтс\d?\b|teamspeak|форум)", re.I)
FORUM = re.compile(r"(^ап\b|^up\b|ап ап|сабж|актуальн|тема|топик|закрыт|~~|=>|#|\?\?\?|\.\.\.\.|подписк)", re.I)
AD = re.compile(r"(набор в|открыт набор|вед[её]тся набор|продолжается набор|набор продолж|приглаша|требуется|требуются|распродаж|гарантированно|получите|о нас:|коротко о клане|от клана вы получите|велком)", re.I)
NAMES = ["mas0ns", "asgard", "skyrim", "enclave", "mugivars", "mercenaries", "the destiny", "destiny", "desteny", "winter", "delirium", "mephistodreams", "lastmemories",
         "dark riders", "overgods", "3dtex", "renaissance", "utopia", "river sharks", "redline", "blackforest", "eagleheart", "cerberus", "mirinda", "mighty",
         "bella", "ryzen", "figar0", "twoface", "mars1", "duncanthetall", "mare", "st1morol", "gembala", "39ika", "newcomb", "kolipso", "crompus", "porthos",
         "blacksepia", "negrone", "oqoiilludp", "даблдемедж", "найтфьюри"]

def culture_filter(text, kind, situation):
    t = norm(text)
    reasons = []
    if kind == "Толкование (парафраз)":
        pass
    if any(s in t for s in SLURS) or re.search(r"(?<![а-яa-z])жид", t):
        reasons.append("slur/profanity")
    if LINK.search(text):
        reasons.append("link")
    if RMT.search(text):
        reasons.append("rmt/price")
    if CONTACT.search(text):
        reasons.append("contact/pm")
    if FORUM.search(t):
        reasons.append("forum meta")
    if AD.search(t):
        reasons.append("ad/recruitment")
    if any(re.search(r"(?<![a-z0-9])" + re.escape(n) + r"(?![a-z0-9])", t) for n in NAMES):
        reasons.append("clan/player name")
    if re.search(r"[A-Za-z]*\d[A-Za-z]*[A-Za-z]", text) and re.search(r"\b(?=[A-Za-z0-9]*\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{4,}\b", text):
        reasons.append("nickname-like token")
    if "\\" in text or "|" in text:
        reasons.append("list fragment")
    if len(t) > 90:
        reasons.append("too long")
    if len(t) < 2:
        reasons.append("too short")
    if text.rstrip().endswith(":"):
        reasons.append("list fragment")
    if situation == "Торговля":
        reasons.append("trade post")
    if re.search(r"\d+\s*(кк|ккк)\b", t):
        reasons.append("price")
    return reasons

for idx, r in enumerate(cu_rows[1:], 1):
    situation, text, meaning, kind = r[0], r[1], r[2], r[3]
    is_term = kind == "Толкование (парафраз)"
    if is_term:
        # Terms are vocabulary, not chat posts: only slurs and links disqualify them.
        reasons = [x for x in culture_filter(text, kind, "") if x in ("slur/profanity", "link")]
    else:
        reasons = culture_filter(text, kind, situation)
    if reasons:
        add("chat_culture", idx, "mismatched", "filtered: " + ", ".join(sorted(set(reasons))), kind="term" if is_term else "line")
    else:
        add("chat_culture", idx, "matched", "usable " + ("term" if is_term else "line"), kind="term" if is_term else "line")

# ---------------- output ----------------
SECTIONS = [("locations", "1_locations.csv", 81), ("raid_bosses", "2_raid_bosses.csv", 208), ("party_buffs", "3_party_buffs.csv", 28),
            ("professions", "4_professions.csv", 62), ("pvp", "5_pvp.csv", 46), ("economy", "6_economy.csv", 78), ("chat_culture", "7_chat_culture.csv", 488)]
summary = []
for sec, fn, expect in SECTIONS:
    rs = results.get(sec, [])
    c = collections.Counter(x["status"] for x in rs)
    summary.append((sec, fn, len(rs), c["matched"], c["mismatched"], c["unknown"]))
    print(sec, len(rs), dict(c))

if WRITE:
    with open(os.path.join(KB, "validation.csv"), "w", encoding="utf-8", newline="") as fh:
        w = csv.writer(fh, lineterminator="\n")
        w.writerow(["section", "row", "status", "reason", "npc_id", "x", "y", "z", "zone_key", "skill_ids", "kind"])
        for sec, fn, _ in SECTIONS:
            for x in results.get(sec, []):
                w.writerow([sec, x["row"], x["status"], x["reason"], x.get("npc", ""), x.get("x", ""), x.get("y", ""), x.get("zz", ""), x.get("zonekey", ""), x.get("skills", ""), x.get("kind", "")])
