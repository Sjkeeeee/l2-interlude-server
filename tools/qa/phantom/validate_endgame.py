#!/usr/bin/env python3
"""Validate the Dot endgame reference against this Interlude datapack.

Usage: validate_endgame.py <endgame_dir> <dist_dir> [--write]
Without --write, exits nonzero if the generated files differ from the committed ones.
Only 'matched' rows are loaded for runtime use.
"""
import csv, glob, os, re, sys, math, hashlib, collections, io
import xml.etree.ElementTree as ET

if len(sys.argv) < 3:
    sys.exit(__doc__)
KB, DIST = sys.argv[1:3]
WRITE = "--write" in sys.argv
DATA = os.path.join(DIST, "game/data")
SERVER = os.path.dirname(os.path.abspath(DIST))
JAVA = os.path.join(SERVER, "java/org/l2jmobius/gameserver")

TABS = [
    ("sieges", "Осады замков и КХ"),
    ("olympiad", "Олимпиада"),
    ("seven_signs", "Seven Signs"),
    ("epics", "Эпики"),
]

def norm(s):
    s = (s or "").lower().replace("’", "'").replace("‘", "'").replace("–", "-")
    return re.sub(r"\s+", " ", s).strip()

def read(path):
    with open(path, encoding="utf-8-sig") as f:
        return f.read()

def xml(path):
    return ET.parse(path).getroot()

def load(kind, tag):
    out = {}
    for f in sorted(glob.glob(os.path.join(DATA, "stats", kind, "**/*.xml"), recursive=True)):
        for e in xml(f).iter(tag):
            if e.get("id"):
                out[int(e.get("id"))] = e
    return out

npcs = load("npcs", "npc")
items = load("items", "item")
skills = load("skills", "skill")

def index(table):
    out = collections.defaultdict(list)
    for i, e in table.items():
        n = norm(e.get("name"))
        if n:
            out[n].append(i)
        t = norm(e.get("title"))
        if t and t != n:
            out.setdefault(t, [])
    return out

npc_names, item_names, skill_names = index(npcs), index(items), index(skills)

pc, pc_alias = {}, {}
by_enum = {}
pc_src = read(os.path.join(JAVA, "entity/actor/enums/player/PlayerClass.java"))
entries = re.findall(r"^\s*([A-Z][A-Z_0-9]+)\((\d+),\s*(?:true|false),\s*(?:(?:true|false),\s*)?Race\.\w+,\s*(\w+)\)", pc_src, re.M)
for name, cid, parent in entries:
    by_enum[name] = int(cid)
for name, cid, parent in entries:
    pc[int(cid)] = (name, by_enum.get(parent))
    pc_alias[name.replace("_", "").lower()] = int(cid)
for alias, cid in {"Eva's Templar": 99, "Eva's Saint": 105, "Elven Elder": 30,
                   "Swordsinger": 21, "Sword Singer": 21}.items():
    pc_alias[alias.replace("'", "").replace(" ", "").lower()] = cid

def class_id(name):
    k = norm(name).replace("'", "").replace(" ", "").replace("_", "")
    return pc_alias.get(k)

def ancestors(cid):
    out = []
    while cid is not None and cid not in out:
        out.append(cid)
        cid = pc.get(cid, ("", None))[1]
    return out

trees = {}
for f in glob.glob(os.path.join(DATA, "stats/players/skillTrees/**/*.xml"), recursive=True):
    for t in xml(f).iter("skillTree"):
        if t.get("classId") is None:
            continue
        cid = int(t.get("classId"))
        s = trees.setdefault(cid, set())
        for sk in t.findall("skill"):
            s.add(int(sk.get("skillId")))

# Existing phantom spot keys are preserved so the dedicated catacomb routes remain identifiable.
DUNGEONS = {
 # sheet name: key, spawn file, entrance NPC, exit NPC, teleporter comment
 "Necropolis of Sacrifice": ("necro-sacrifice", "NecropolisOfSacrifice", 31095, 31103, "Sacrifice"),
 "Pilgrim's Necropolis": ("necro-pilgrims", "NecropolisOfThePilgrims", 31096, 31104, "Pilgrims"),
 "Necropolis of Worship": ("necro-worshipers", "NecropolisOfWorship", 31097, 31105, "Worshippers"),
 "Patriot's Necropolis": ("necro-patriots", "NecropolisOfThePatriots", 31098, 31106, "Patriots"),
 "Necropolis of Devotion (Ascetic's)": ("necro-devotion", "NecropolisOfDevotion", 31099, 31107, "Ascetics"),
 "Necropolis of Martyrdom": ("necro-martyrs", "NecropolisOfMartyrdom", 31100, 31108, "Martyrs"),
 "Saint's Necropolis": ("necro-saints", "NecropolisOfTheSaints", 31102, 31110, "Saints"),
 "Disciple's Necropolis": ("necro-disciples", "NecropolisOfTheDisciples", 31101, 31109, "Disciples"),
 "Catacomb of the Heretic": ("cata-heretic", "CatacombOfTheHeretic", 31114, 31120, "Heretics"),
 "Catacomb of the Branded": ("cata-branded", "CatacombOfTheBranded", 31115, 31121, "Branded"),
 "Catacomb of the Apostate": ("cata-apostate", "CatacombOfTheApostate", 31116, 31122, "Apostate"),
 "Catacomb of the Witch": ("cata-witch", "CatacombOfTheWitch", 31117, 31123, "Witch"),
 "Catacomb of Dark Omens": ("cata-dark-omens", "CatacombOfDarkOmens", 31118, 31124, "Dark Omen"),
 "Catacomb of the Forbidden Path": ("cata-forbidden-path", "CatacombOfTheForbiddenPath", 31119, 31125, "Forbidden Path"),
}
DUNGEONS = {norm(k): v for k, v in DUNGEONS.items()}

gates = {}
for f in sorted(glob.glob(os.path.join(DATA, "spawns/SevenSigns/*.xml"))):
    for n in xml(f).iter("npc"):
        if n.get("x") is not None:
            gates[int(n.get("id"))] = tuple(int(n.get(k)) for k in ("x", "y", "z"))

def teleport(npc):
    p = os.path.join(DATA, "teleporters/dungeon", f"{npc}.xml")
    if not os.path.exists(p):
        return None, ""
    s = read(p)
    l = xml(p).find("npc/teleport/location")
    if l is None:
        return None, s
    return tuple(int(l.get(k)) for k in ("x", "y", "z")), s

def zones(filename):
    return [z.get("name", "") for z in xml(os.path.join(DATA, "zones", filename)).iter("zone")]

CASTLES = {
 "Gludio": "gludio", "Dion": "dion", "Giran": "giran", "Oren": "oren", "Aden": "aden",
 "Innadril": "innadrile", "Goddard": "godad", "Rune": "rune", "Schuttgart": "schuttgart",
}
HALLS = {
 "Resistance": "partisan_agit001", "Fortress of Resistance": "partisan_agit001",
 "Bandit Stronghold": "bandits'_stronghold", "Devastated Castle": "devastated_castle",
 "Wild Beast Reserve": "beast_farm_guildhall", "Fortress of the Dead": "fortress_of_restless",
 "Rainbow Springs Chateau": "rainbow_spring", "Rainbow Springs": "rainbow_spring",
}
EPICS = {
 "Антарас": ("Antharas", 29019), "Валакас": ("Valakas", 29028), "Баюм": ("Baium", 29020),
 "Закен": ("Zaken", 29022), "Королева муравьёв": ("QueenAnt", 29001), "Frintezza": ("Frintezza", 29045),
}
EPIC_NPC_NAMES = {
 13001: "Heart of Warding", 29019: "Antharas", 29066: "Antharas", 29067: "Antharas", 29068: "Antharas",
 29069: "Behemoth Dragon", 29028: "Valakas", 29020: "Baium", 31862: "Angelic Vortex", 29025: "Baium",
 29021: "Archangel", 29022: "Zaken", 29023: "Doll Blader", 29024: "Vale Master",
 29026: "Pirate Zombie Captain", 29027: "Pirate Zombie", 29001: "Queen Ant", 29002: "Queen Ant Larva",
 29003: "Nurse Ant", 29045: "Frintezza", 29046: "Scarlet van Halisha", 29047: "Scarlet van Halisha",
 32011: "Imperial Tomb Guide", 29048: "Evil Spirit", 29049: "Evil Spirit",
}
# Aliases preserve the wording used by the sheet while still checking the expected datapack identity.
ITEM_EXPECTED = {
 6388: "Lord of the Manor's Certificate of Approval",
 5575: "Ancient Adena", 5707: "Record of Seven Signs",
 6360: "Blue Seal Stone", 6361: "Green Seal Stone", 6362: "Red Seal Stone",
 5901: "Blood Offering", 6651: "Noblesse Gate Pass",
 3865: "Portal Stone", 6656: "Earring of Antharas", 7267: "Floating Stone",
 6657: "Necklace of Valakas", 4295: "Blooded Fabric", 6658: "Ring of Baium",
 6659: "Earring of Zaken", 6660: "Ring of Queen Ant",
 8073: "Frintezza's Magic Force Field Removal Scroll", 8192: "Breaking Arrow",
 8556: "Dewdrop of Destruction", 8191: "Necklace of Frintezza",
}
ITEM_MENTIONS = {
 6388: "Certificate of Approval 6388", 6360: "Blue Seal Stone 6360",
 6361: "Green Seal Stone 6361", 6362: "Red Seal Stone 6362", 5901: "Blood Offering 5901",
 6651: "Noblesse Gate Pass (6651)", 3865: "Portal Stone 3865", 6656: "Earring of Antharas 6656",
 7267: "Floating Stone 7267", 6657: "Necklace of Valakas 6657", 4295: "Blooded Fabric 4295",
 6658: "Ring of Baium 6658", 6659: "Zaken's Earring 6659", 6660: "Ring of Queen Ant 6660",
 8073: "Magic Force Field Removal Scroll 8073", 8192: "Breaking Arrow 8192",
 8556: "Dewdrop 8556", 8191: "Frintezza's Necklace 8191",
}

def const(src, name):
    m = re.search(r"\b" + re.escape(name) + r"\s*=\s*(-?\d+)", src)
    return int(m.group(1)) if m else None

ss_src = read(os.path.join(JAVA, "mechanics/sevensigns/SevenSigns.java"))

def phrase(name, text):
    return re.search(r"(?<![A-Za-z0-9])" + re.escape(norm(name)) + r"(?![A-Za-z0-9])", text) is not None

class Row:
    def __init__(self, tab, number, header, cells):
        self.tab, self.number = tab, number
        self.cells = cells
        self.d = dict(zip(header, cells))
        self.status_col = header.index("Статус")
        self.source_status = cells[self.status_col]
        self.text = " | ".join(cells[:self.status_col]).replace("’", "'")
        self.ok, self.bad, self.notes = [], [], []
        self.ids = {"npc": set(), "item": set(), "skill": set()}
        self.extra = {}

    def check(self, condition, good, bad=None):
        (self.ok if condition else self.bad).append(good if condition else (bad or good))
        return bool(condition)

    def npc(self, i, expected=None, level=None):
        e = npcs.get(i)
        if e is None:
            self.bad.append(f"NPC {i} missing")
            return
        name, lv = e.get("name", ""), int(e.get("level", "0"))
        if expected and norm(name) != norm(expected):
            self.bad.append(f"NPC {i}: sheet says {expected}, datapack is {name}")
            return
        if level is not None and lv != level:
            self.bad.append(f"NPC {i} {name}: sheet level {level}, datapack level {lv}")
            return
        self.ids["npc"].add(i)
        self.ok.append(f"NPC {i} {name} ({lv})")

    def item(self, i, expected=None):
        e = items.get(i)
        if e is None:
            self.bad.append(f"item {i} missing")
        elif expected and norm(e.get("name")) != norm(expected):
            self.bad.append(f"item {i}: expected {expected}, datapack is {e.get('name')}")
        else:
            self.ids["item"].add(i)
            self.ok.append(f"item {i} {e.get('name')}")

    def skill(self, i, expected=None):
        e = skills.get(i)
        if e is None:
            self.bad.append(f"skill {i} missing")
        elif expected and norm(e.get("name")) != norm(expected):
            self.bad.append(f"skill {i}: expected {expected}, datapack is {e.get('name')}")
        else:
            self.ids["skill"].add(i)
            self.ok.append(f"skill {i} {e.get('name') or '(unnamed)'}")

    def named_npc(self, name):
        ids = npc_names.get(norm(name), [])
        if not ids:
            # Titles identify service NPCs such as Priest of Dawn.
            ids = [i for i, e in npcs.items() if norm(e.get("title")) == norm(name)]
        if ids:
            self.npc(ids[0])
            return ids
        self.bad.append(f"NPC named {name} missing")
        return []

    def named_item(self, name):
        ids = item_names.get(norm(name), [])
        if ids:
            self.item(ids[0])
        else:
            self.bad.append(f"item named {name} missing")

def drops(e, kind):
    out = []
    dl = e.find("dropLists")
    if dl is None:
        return out
    for section in dl.findall(kind):
        for child in section:
            if child.tag == "item":
                out.append((child, float(child.get("chance", "0"))))
            elif child.tag == "group":
                for it in child.findall("item"):
                    out.append((it, float(child.get("chance", "0")) * float(it.get("chance", "0")) / 100))
    return out

MOB = re.compile(r"([A-Z][A-Za-z']*(?: [A-Z][A-Za-z']*)*)\s*(2\d{4})\((\d+)\)")

def dungeon(r):
    c = r.cells
    name = norm(c[1])
    spec = DUNGEONS.get(name)
    if not spec:
        r.bad.append(f"unknown Seven Signs dungeon {c[1]}")
        return
    key, fn, entry, ex, label = spec
    necro = key.startswith("necro-")
    r.check(necro == (c[0] == "Некрополи"), f"dungeon type {key}")
    landing, ts = teleport(entry)
    surface, xs = teleport(ex)
    for npc, pos in ((entry, landing), (ex, surface)):
        r.npc(npc, "Gatekeeper Ziggurat")
        r.check(pos is not None and npc in gates, f"gate {npc} spawn and teleport exist")
    r.check(label + " Entrance" in ts and label + " Exit" in xs, f"teleporter names match {c[1]}")
    for npc, cmd in ((entry, "necro 0" if necro else "cata 0"), (ex, "exit 0")):
        p = os.path.join(DATA, "html/teleporter", f"{npc}.htm")
        r.check(os.path.exists(p) and cmd in read(p), f"gate {npc} command {cmd}")
    path = os.path.join(DATA, "spawns/Catacombs", fn + ".xml")
    if not os.path.exists(path):
        r.bad.append(f"spawn file {fn}.xml missing")
        return
    spawns = []
    for sp in xml(path).iter("spawn"):
        for t in sp.findall("territory"):
            ns = t.findall("node")
            if not ns:
                continue
            pts = [(int(n.get("x")), int(n.get("y"))) for n in ns]
            center = (sum(p[0] for p in pts) // len(pts), sum(p[1] for p in pts) // len(pts),
                      (int(t.get("minZ")) + int(t.get("maxZ"))) // 2)
            spawns.append((sp.get("zone", ""), center, pts, {int(n.get("id")) for n in sp.findall("npc")}))
    present = set().union(*(s[3] for s in spawns)) if spawns else set()
    primary = []
    for col in (3, 4):
        for m in MOB.finditer(c[col].replace("’", "'")):
            i, lv = int(m.group(2)), int(m.group(3))
            r.npc(i, m.group(1), lv)
            r.check(i in present, f"NPC {i} spawns in {fn}.xml")
            if col == 3:
                primary.append(i)
    # Named monsters described without an ID: resolve against monsters of this dungeon.
    for m in re.finditer(r"\b(Purgatory Gargoyle|Crypt Inquisitor|Tomb Inquisitor|Crypt Sage|Guardian Spirit|Lesser Ancient Warrior)\s*(\d+)", r.text):
        aliases = {"Guardian Spirit": "Guardian Spirit of Ancient Holy Ground"}
        expected_name = aliases.get(m.group(1), m.group(1))
        ids = [i for i in present if i in npcs and norm(npcs[i].get("name")) == norm(expected_name)]
        good = [i for i in ids if int(npcs[i].get("level")) == int(m.group(2))]
        if good:
            r.npc(min(good), expected_name, int(m.group(2)))
        else:
            actual = ", ".join(f"{i} ({npcs[i].get('level')})" for i in sorted(ids)) or "not spawned here"
            r.bad.append(f"{m.group(1)} level {m.group(2)}: datapack {actual}")
    band = re.match(r"(\d+)\s*[–-]\s*(\d+)", c[2])
    if not band:
        r.bad.append(f"unreadable level band {c[2]}")
        return
    lo, hi = int(band.group(1)), int(band.group(2))
    r.check(1 <= lo <= hi <= 80, f"level band {lo}-{hi}")
    if primary:
        levels = [int(npcs[i].get("level")) for i in primary if i in npcs]
        r.check(bool(levels) and all(lo <= lv <= hi for lv in levels), "primary monsters are within the level band")
    else:
        r.bad.append("no primary monsters resolved")
    if landing is None or not spawns or surface is None:
        return
    candidates = [s for s in spawns if s[3].intersection(primary)]
    if not candidates:
        r.bad.append("no spawn territory for the primary monsters")
        return
    ordered = sorted(candidates, key=lambda s: (math.dist(s[1][:2], landing[:2]), s[0]))
    # Keep the rooms used by the dedicated catacomb routes (PR #224 and the existing Branded route) free.
    dedicated = {
        "cata-heretic": (-51028, -249533), "cata-branded": (49040, 170300),
        "cata-apostate": (-20208, -249052), "cata-witch": (141875, 79688),
        "cata-dark-omens": (-16733, 13822), "cata-forbidden-path": (13680, -247040),
    }
    if key in dedicated:
        separate = [s for s in ordered if math.dist(s[1][:2], dedicated[key]) >= 1200]
        if not separate:
            r.bad.append("no hunting room separate from the dedicated catacomb route")
            return
        ordered = separate
    chosen = ordered[0]
    anchor = (chosen[1][0], chosen[1][1], landing[2])
    allpts = [p for s in spawns for p in s[2]]
    minx, maxx = min(p[0] for p in allpts), max(p[0] for p in allpts)
    miny, maxy = min(p[1] for p in allpts), max(p[1] for p in allpts)
    margin = 2500
    for what, p in (("landing", landing), ("exit gate", gates.get(ex)), ("anchor", anchor)):
        near = p is not None and minx-margin <= p[0] <= maxx+margin and miny-margin <= p[1] <= maxy+margin
        r.check(near and abs(p[2]-chosen[1][2]) <= 1000, f"{what} {p} is inside dungeon bounds" if p else f"{what} missing")
    # Use an interior point if the centroid of a non-rectangular territory falls outside.
    def inside(p, poly):
        flag = False
        for k in range(len(poly)):
            x1, y1 = poly[k]; x2, y2 = poly[k-1]
            if (y1 > p[1]) != (y2 > p[1]) and p[0] < (x2-x1)*(p[1]-y1)/(y2-y1)+x1:
                flag = not flag
        return flag
    r.check(inside(anchor, chosen[2]), f"anchor {anchor} inside spawn zone {chosen[0]}")
    minx, maxx = min(minx, landing[0], gates.get(ex, landing)[0]), max(maxx, landing[0], gates.get(ex, landing)[0])
    miny, maxy = min(miny, landing[1], gates.get(ex, landing)[1]), max(maxy, landing[1], gates.get(ex, landing)[1])
    r.extra.update({
        "key": key, "kind": "necropolis" if necro else "catacomb", "min_level": lo, "max_level": hi,
        "x": anchor[0], "y": anchor[1], "z": anchor[2], "zone": chosen[0],
        "min_x": minx-300, "max_x": maxx+300, "min_y": miny-300, "max_y": maxy+300,
        "entry_npc": entry, "exit_npc": ex,
        "entry_xyz": xyz(gates.get(entry)), "landing_xyz": xyz(landing),
        "exit_xyz": xyz(gates.get(ex)), "surface_xyz": xyz(surface),
    })

def xyz(p):
    return ";".join(str(v) for v in p) if p is not None else ""

def common_items(r):
    t = r.text
    for i, mention in ITEM_MENTIONS.items():
        if phrase_id(t, i) and (r.tab in ("epics", "seven_signs", "olympiad")):
            # Only explicit item references listed above, plus bare references to previously defined IDs in the same tab.
            if (r.tab == "epics" and i in (3865,6656,7267,6657,4295,6658,6659,6660,8073,8192,8556,8191)) or \
               (r.tab == "seven_signs" and i in (6388,6360,6361,6362,5901)) or \
               (r.tab == "olympiad" and i == 6651):
                r.item(i, ITEM_EXPECTED[i])
    if r.tab == "seven_signs":
        if re.search(r"\bAA\b|Ancient Adena", t):
            r.item(5575, "Ancient Adena")
            r.check(const(ss_src, "SEAL_STONE_BLUE_ID") == 6360, "SevenSigns item constants exist")
        if "Record of Seven Signs" in t:
            r.item(5707, "Record of Seven Signs")
            r.check(const(ss_src, "RECORD_SEVEN_SIGNS_ID") == 5707 and const(ss_src, "RECORD_SEVEN_SIGNS_COST") == 500,
                    "Record of Seven Signs ID and 500 adena cost")
        if "Seal Stones" in t or c_is_dungeon(r) or r.cells[0] == "Подсчёт":
            for i in (6360,6361,6362):
                r.item(i, ITEM_EXPECTED[i])

def c_is_dungeon(r):
    return r.cells[0] in ("Некрополи","Катакомбы")

def phrase_id(t, i):
    return re.search(r"(?<![\d.,])" + str(i) + r"(?![\d])", t) is not None

def find_classes(text):
    """Full class names only; generic short words are avoided."""
    found = []
    for cid, (name, _) in pc.items():
        if cid < 2:
            continue
        label = name.replace("_", " ").title()
        if phrase(label, text):
            found.append(cid)
    for label, cid in (("Eva's Templar",99),("Eva's Saint",105),("Elven Elder",30)):
        if phrase(label,text):
            found.append(cid)
    return sorted(set(found))

# Abbreviations used by the sheet.
ABBR = {
 "PP":17, "ПП":17, "EE":30, "ЕЕ":30, "SE":43, "BD":34, "SWS":21, "WC":52, "OL":51,
 "WL":3, "Necro":13,
}
GROUPS = {
 "archers": [9,24,37,92,102,109],
 "tanks": [5,6,20,33,90,91,99,106],
 "daggers": [8,23,36,93,101,108],
 "healers": [16,30,43,97,105,112],
 "casters": [12,13,27,40,94,95,103,110],
 "summoners": [14,28,41,96,104,111],
}

def opponent_classes(s):
    out=set()
    s=s.replace("’","'")
    low=norm(s)
    for cid,(name,_) in pc.items():
        if cid>=2 and phrase(name.replace("_"," "),low):
            out.add(cid)
    for ab,cid in ABBR.items():
        if re.search(r"(?<![\w])"+re.escape(ab)+r"(?![\w])",s):
            out.add(cid)
    patterns=[
       (r"лучник|лук", "archers"),
       (r"танк", "tanks"),
       (r"кинжаль|даггер", "daggers"),
       (r"(?<![а-я])хил", "healers"),
       (r"(?<![а-я])маг", "casters"),
       (r"суммон|summoner(?!\s+bane)|слуга", "summoners"),
    ]
    for pat,g in patterns:
        if re.search(pat,low):
            out.update(GROUPS[g])
    # Include the corresponding second/third profession of every resolved class.
    expanded=set(out)
    for cid in list(out):
        parent=pc[cid][1]
        if cid>=88 and parent is not None:
            expanded.add(parent)
        for other,(_,par) in pc.items():
            if par==cid and other>=88:
                expanded.add(other)
    return sorted(expanded)

def named_skills(r, text, allowed=None, required=False):
    low=norm(text)
    found=[]
    for name, ids in skill_names.items():
        if len(name)<5 or name in {"peace","sleep mode"}:
            continue
        if not phrase(name,low):
            continue
        choices=[i for i in ids if allowed is None or i in allowed]
        if choices:
            found.append(min(choices))
    for i in sorted(set(found)):
        r.skill(i)
    return found

def validate(r):
    c=r.cells
    t=r.text
    common_items(r)
    # Explicit typed IDs, should later edits add them.
    for m in re.finditer(r"(?i)\b(npc|skill|item)\s*(?:id)?\s*[:=#]\s*(\d+)",t):
        kind,i=m.group(1).lower(),int(m.group(2))
        getattr(r,kind)(i)

    if r.tab=="seven_signs":
        if c[0] in ("Некрополи","Катакомбы"):
            dungeon(r)
        if c[0]=="Фарм":
            m=re.fullmatch(r"(.+?)\s+(2\d{4})",c[1])
            if m:
                i=int(m.group(2))
                r.npc(i,m.group(1),int(c[2]))
                if i in npcs:
                    e=npcs[i]
                    ac=e.find("acquire")
                    for label,attr in (("EXP","exp"),("SP","sp")):
                        mm=re.search(label+r"(\d+)",t)
                        if mm:
                            r.check(ac is not None and int(float(ac.get(attr)))==int(mm.group(1)),
                                    f"NPC {i} {label} {mm.group(1)}",
                                    f"NPC {i} {label}: sheet {mm.group(1)}, datapack {ac.get(attr) if ac is not None else None}")
                    for mm in re.finditer(r"(Blue|Green|Red)(\d+)[–-](\d+)\s*@(\d+(?:\.\d+)?)%",t):
                        iid={"Blue":6360,"Green":6361,"Red":6362}[mm.group(1)]
                        r.item(iid,ITEM_EXPECTED[iid])
                        expected=(int(mm.group(2)),int(mm.group(3)),float(mm.group(4)))
                        actual=[(int(it.get("min")),int(it.get("max")),ch) for it,ch in drops(e,"drop") if int(it.get("id"))==iid]
                        r.check(any(a[0]==expected[0] and a[1]==expected[1] and abs(a[2]-expected[2])<.001 for a in actual),
                                f"NPC {i} drop {iid} {expected}",f"NPC {i} drop {iid}: sheet {expected}, datapack {actual}")
        if c[0]=="Камни":
            for color in ("BLUE","GREEN","RED"):
                iid=const(ss_src,f"SEAL_STONE_{color}_ID")
                if iid and c[1].endswith(str(iid)):
                    mm=re.search(r"(\d+) оч[а-я]* вклада и (\d+) AA",t)
                    if mm:
                        a,b=int(mm.group(1)),int(mm.group(2))
                        actual=(const(ss_src,color+"_CONTRIB_POINTS"),const(ss_src,f"SEAL_STONE_{color}_VALUE"))
                        r.check((a,b)==actual,f"{color} contribution/Ancient Adena {a}/{b}",
                                f"{color}: sheet contribution/AA {(a,b)}, server {actual}")
                    else:
                        r.bad.append("could not read seal stone values")
        if c[0] in ("Цикл","Доступ","Регистрация"):
            r.named_npc("Gatekeeper Ziggurat") if c[0]=="Доступ" else r.named_npc("Priest of Dawn")
            if c[0]!="Доступ" and ("Dusk" in t):
                r.named_npc("Priest of Dusk")
        if c[0]=="Печати":
            for n in ("Merchant of Mammon","Blacksmith of Mammon","Orator of Revelations","Preacher of Doom"):
                if n in t: r.named_npc(n)
        if c[1]=="Black Marketeer of Mammon":
            r.npc(const(ss_src,"MAMMON_MARKETEER_ID"),"Black Marketeer of Mammon")
            # The official 1:1 conversion is not itself proof of this server's exchange.
            r.notes.append("The 1:1 Ancient Adena conversion is not verified; no automatic conversion is performed.")
        if c[1]=="Yoke of the Past":
            r.item(5902, "Scroll of Ancient Magic"); r.item(5965, "Blank Scroll")
        if c[1]=="In Search of Fragments of Dimension":
            ids=[i for i,e in npcs.items() if norm(e.get("name")) in ("dimension keeper","dimensional keeper")]
            if ids: r.npc(ids[0])
            else:
                r.npc(31494, "Dimensional Gate Keeper")
                r.item(7079, "Dimensional Fragment")
        if "Lilith/Anakim" in t:
            r.npc(25283,"Lilith"); r.npc(25286,"Anakim")

    elif r.tab=="olympiad":
        if c[0]=="Матчапы":
            m=re.fullmatch(r"(.+?)\s*\((.+)\)",c[1])
            if not m:
                r.bad.append("unreadable matchup class")
                return
            a,b=class_id(m.group(1)),class_id(m.group(2))
            good=a is not None and b is not None and pc[a][1]==b
            r.check(good,f"class {a} {m.group(1)}; parent {b} {m.group(2)}",f"class pair does not match PlayerClass: {c[1]}")
            if good:
                allowed=set().union(*(trees.get(x,set()) for x in ancestors(a)))
                found=named_skills(r,c[4],allowed)
                fav=opponent_classes(c[2]); dif=opponent_classes(c[3])
                r.extra.update(key=f"olympiad-{a}",kind="matchup",class_id=a,parent_class_id=b,
                               favorable=";".join(map(str,fav)),difficult=";".join(map(str,dif)))
                r.notes.append("Qualitative tactical hypothesis; only classes, opponents and full skill names are checked.")
        else:
            if "Grand Olympiad Manager" in t: r.named_npc("Grand Olympiad Manager")
            if "Monument of Heroes" in t: r.named_npc("Monument of Heroes")
            if "Wings of Destiny Circlet" in t: r.named_item("Wings of Destiny Circlet")
            if "Barakiel 70" in t:
                ids=[i for i in npc_names if "barakiel" in i]
                good=[(n,i) for n in ids for i in npc_names[n] if npcs[i].get("level")=="70"]
                if good: r.npc(good[0][1],None,70)
                else: r.bad.append("Barakiel level 70 missing")

    elif r.tab=="sieges":
        castle_z=zones("castle_siege.xml")
        if c[0]=="Замки" or (c[0]=="Расписание" and any(phrase(k,norm(c[1]+" "+c[3])) for k in CASTLES)):
            text=c[1] if c[0]=="Замки" else c[1]+" "+c[3]
            resolved=[]
            for name,z in CASTLES.items():
                if phrase(name,norm(text)):
                    zn=z+"_castle_battlefield_territory"
                    if r.check(zn in castle_z,f"castle {name}: zone {zn}"):
                        resolved.append(zn)
            if resolved:
                r.extra["zone"]=";".join(resolved)
        if c[0]=="КХ":
            candidates=c[3].rstrip(".").split(", ") if c[1].startswith("6 ") else [c[1].split(":")[0]]
            hz=zones("clan_hall_siege.xml")
            resolved=[]
            for name in candidates:
                if name in HALLS:
                    z=HALLS[name]
                    if r.check(z in hz,f"clan hall {name}: zone {z}"):
                        resolved.append(z)
            if resolved: r.extra["zone"]=";".join(resolved)
        m=re.fullmatch(r"(.+?)\s*\((\d+)\)",c[1])
        if m and c[0]=="Механика":
            r.skill(int(m.group(2)),m.group(1))
        if c[1] in ("Life Control Towers","Flame Control Towers"):
            r.named_npc(c[1][:-1])
        for n in ("Siege Golem","Wild Hog Cannon","Swoop Cannon"):
            if n in t: r.named_npc(n)
        for label,pattern in (
            ("Benom",r"\bbenom\b"),("Bloody Lord Nurka",r"bloody lord nurka"),
        ):
            if label in t:
                ids=[i for i,e in npcs.items() if re.search(pattern,norm(e.get("name")))]
                if ids:r.npc(ids[0])
                else:r.bad.append(f"NPC {label} missing")
        if "Gemstone C" in t:r.named_item("Gemstone C")
        if "Build Headquarters" in t:
            ids=skill_names.get("build headquarters",[])
            if ids:r.skill(ids[0])
            else:r.bad.append("skill Build Headquarters missing")
        if c[0]=="Роли":
            cls=find_classes(norm(c[1]))
            for ab,cid in ABBR.items():
                if re.search(r"(?<![\w])"+re.escape(ab)+r"(?![\w])",c[1]):cls.append(cid)
            for cid in sorted(set(cls)):r.ok.append(f"class {cid} {pc[cid][0]}")
            if cls:r.extra["class_id"]=sorted(set(cls))[0] if len(set(cls))==1 else max(cls)
            allowed=set()
            for cid in cls:
                for root in ancestors(cid):
                    allowed.update(trees.get(root,set()))
                for other in pc:
                    if cid in ancestors(other):allowed.update(trees.get(other,set()))
            named_skills(r,c[3],allowed if cls else None)

    elif r.tab=="epics":
        epic=EPICS.get(c[0])
        if epic:
            r.extra["key"]=epic[0].lower()
            r.extra["kind"]="epic"
        boss_ids=set()
        for m in re.finditer(r"(?<![\d.,])(1[23]\d{3}|29\d{3}|31\d{3}|32\d{3})(?!\d)",t):
            i=int(m.group(1))
            if i in EPIC_NPC_NAMES or 29000<=i<=29999:
                boss_ids.add(i)
        for m in re.finditer(r"(?<!\d)(29\d{3})\s*[–-]\s*(29\d{3})(?!\d)",t):
            boss_ids.update(range(int(m.group(1)),int(m.group(2))+1))
        for i in sorted(boss_ids):
            expected=EPIC_NPC_NAMES.get(i)
            if expected is None:
                r.bad.append(f"unrecognized boss NPC reference {i}")
            else:
                r.npc(i,expected)
        if c[1]=="Локация / ID" and epic:
            lv=re.search(r"(?:lvl|\()(\d+)",c[3])
            if epic[0]=="Frintezza":
                for i,l in re.findall(r"(29045|29046/29047)\s*\((\d+)\)",c[3]):
                    for n in i.split("/"):r.npc(int(n),EPIC_NPC_NAMES[int(n)],int(l))
            elif lv:
                for i in sorted(boss_ids):
                    if i in npcs and npcs[i].get("type")=="GrandBoss":
                        r.npc(i,EPIC_NPC_NAMES.get(i),int(lv.group(1)))
        for m in re.finditer(r"Archangel (29021) lvl(\d+)",t):
            r.npc(int(m.group(1)),"Archangel",int(m.group(2)))
        skill_ids=set()
        for m in re.finditer(r"(?i)(?:native |Пассив Antharas |уровни эффекта |Регены |опасный удар |отмена |Умения |музыка)(\d{4}(?:/\d{4})*)",t):
            skill_ids.update(int(x) for x in m.group(1).split("/"))
        if "Disrupting Arrow 2234" in t:
            skill_ids.add(2234)
            r.skill(2234,"Disrupting Arrow")
        for i in sorted(skill_ids):
            r.skill(i)
        if skill_ids and epic:
            same={
              "Antharas":[29019,29066,29067,29068],"Valakas":[29028],"Baium":[29020,29021,29025],
              "Zaken":[29022],"QueenAnt":[29001],"Frintezza":[29045,29046,29047]
            }[epic[0]]
            known=set()
            for i in same:
                if i in npcs:
                    for sk in npcs[i].iter("skill"):
                        if sk.get("id"):known.add(int(sk.get("id")))
            folder=os.path.join(DATA,"scripts/ai/bosses",epic[0])
            script="\n".join(read(f) for f in glob.glob(os.path.join(folder,"**/*.java"),recursive=True))
            for i in sorted(skill_ids):
                if i==2234:continue
                r.check(i in known or re.search(r"(?<!\d)"+str(i)+r"(?!\d)",script) is not None,
                        f"skill {i} belongs to {epic[0]}",
                        f"skill {i} not found in {epic[0]} NPC skills or AI")
        for m in re.finditer(r"Дверь (\d+)",t):
            did=m.group(1)
            ds=[d for d in xml(os.path.join(DATA,"Doors.xml")).iter("door") if d.get("id")==did]
            r.check(bool(ds),f"door {did} exists")
        coords=re.findall(r"\(\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\)",t)
        for co in coords:
            p=tuple(map(int,co))
            if epic and epic[0]=="QueenAnt":
                s=read(os.path.join(DATA,"scripts/ai/bosses/QueenAnt/QueenAnt.java"))
                actual=tuple(const(s,"QUEEN_NEST_"+k) for k in "XYZ")
                r.check(p==actual,f"Queen Ant coordinates {p}",f"Queen Ant coordinates: sheet {p}, server {actual}")
                r.extra.update(x=p[0],y=p[1],z=p[2],zone="Ant Nest")
            else:
                r.bad.append(f"unverified explicit coordinates {p}")
        if c[1]=="Вайп / награда" or c[1] in ("Награда","Награда / выход"):
            reward=[i for i in r.ids["item"]]
            if epic:
                possible=[29019,29066,29067,29068] if epic[0]=="Antharas" else ([29046,29047] if epic[0]=="Frintezza" else [epic[1]])
                for iid in reward:
                    present=any(int(it.get("id"))==iid for n in possible if n in npcs for it,_ in drops(npcs[n],"drop"))
                    r.check(present,f"reward item {iid} drops from {epic[0]}")
                    if present:
                        mm=re.search(r"группа\s*(\d+)%",t)
                        if mm:
                            chances=[ch for n in possible if n in npcs for it,ch in drops(npcs[n],"drop") if int(it.get("id"))==iid]
                            r.check(any(abs(ch-float(mm.group(1)))<.001 for ch in chances),
                                    f"reward item {iid} drop chance {mm.group(1)}%",
                                    f"reward item {iid}: sheet {mm.group(1)}%, datapack {chances}")
        # Named zone references in encounter location rows.
        if c[1]=="Локация / ID" and epic:
            folder=os.path.join(DATA,"scripts/ai/bosses",epic[0])
            r.check(os.path.isdir(folder),f"{epic[0]} encounter AI exists")
            if epic[0] in ("Antharas",):
                r.check(any("Antharas" in read(f) for f in glob.glob(os.path.join(DATA,"mapregion/*.xml"))),
                        "Antharas Lair map region exists")


    # Check concrete server settings where the sheet states them.
    if r.tab == "seven_signs":
        if c[1] == "L2Dex расписание":
            r.check((const(ss_src,"PERIOD_START_HOUR"),const(ss_src,"PERIOD_MINOR_LENGTH")) == (18,900000)
                    and "PERIOD_START_DAY = Calendar.MONDAY" in ss_src,
                    "Seven Signs cycle starts Monday 18:00 with 15-minute transitions")
        if c[0] == "Регистрация":
            cfg=read(os.path.join(DIST,"game/config/Feature.ini"))
            fm=re.search(r"(?m)^SevenSignsJoinDawnFee\s*=\s*(\d+)",cfg)
            if c[1]=="Dawn":
                r.check(fm is not None and fm.group(1)=="50000" and "50000" in t,"Dawn join fee 50000 adena")
            if c[1].startswith("Certificate"):
                r.check(re.search(r"(?m)^SevenSignsManorsAgreementId\s*=\s*6388\s*$",cfg) is not None,
                        "SevenSignsManorsAgreementId = 6388")
        if c[0]=="Доступ":
            cfg=read(os.path.join(DIST,"game/config/Feature.ini"))
            r.check(re.search(r"(?m)^StrictSevenSigns\s*=\s*True\s*$",cfg) is not None,"StrictSevenSigns = True")

    if r.tab == "sieges" and c[0]=="Расписание":
        cfg=read(os.path.join(DIST,"game/config/Siege.ini"))
        if c[1]=="Замки C6":
            r.check(re.search(r"(?m)^SiegeCycle\s*=\s*2\s*$",cfg) is not None and
                    re.search(r"(?m)^SiegeLength\s*=\s*120\s*$",cfg) is not None,
                    "Siege.ini: two-week cycle, 120-minute siege")
        if c[1] in ("L2Dex: суббота","L2Dex: воскресенье"):
            day="SATURDAY" if "суббота" in c[1] else "SUNDAY"
            sched=list(xml(os.path.join(DIST,"game/config/SiegeSchedule.xml")).iter("schedule"))
            actual={e.get("castleName") for e in sched if e.get("day")==day and e.get("hour")=="18"}
            listed={name for name in CASTLES if phrase(name,norm(c[3]))}
            r.check(actual==listed and c[2].startswith("18:00"),f"SiegeSchedule.xml: {day} 18:00 {sorted(actual)}",
                    f"SiegeSchedule.xml: {day} sheet {sorted(listed)}, server {sorted(actual)}")

    # A row whose own source status reports
# conflict is not enabled.
    st=norm(r.source_status)
    if re.search(r"конфликт|расхождение",st):
        if r.tab=="seven_signs" and c[0]=="Камни" and not r.bad:
            r.notes.append("Historical guide conflict retained in the source; the listed value agrees with current server constants.")
        else:
            r.bad.append(f"source status reports conflicting data: {r.source_status}")

def digest(cells):
    # Length-prefixed UTF-8 avoids ambiguity between cell boundaries.
    h=hashlib.sha256()
    for c in cells:
        b=c.encode("utf-8")
        h.update(str(len(b)).encode("ascii")+b":"+b)
    return h.hexdigest()

FIELDS=["section","row","status","sha256","key","kind","min_level","max_level","x","y","z","zone",
        "min_x","max_x","min_y","max_y","entry_npc","exit_npc","entry_xyz","landing_xyz","exit_xyz","surface_xyz",
        "class_id","parent_class_id","favorable","difficult","npc_ids","item_ids","skill_ids","details"]

def unique(xs):
    return list(dict.fromkeys(xs))

def main():
    output=[]; summary={}; report=[]
    for tab,title in TABS:
        with open(os.path.join(KB,tab+".csv"),encoding="utf-8-sig",newline="") as f:
            data=list(csv.reader(f))
        header=data[0]
        counts=collections.Counter()
        report += [f"## {title} ({tab}.csv)", "",
                   "| Sheet row | Entry | Status | Evidence |", "|---:|---|---|---|"]
        for n,cells in enumerate(data[1:],2):
            if not cells:continue
            if len(cells)!=len(header):
                sys.exit(f"{tab}: row {n} has {len(cells)} columns, expected {len(header)}")
            r=Row(tab,n,header,cells[:-1])
            validate(r)
            status="mismatched" if r.bad else ("matched" if r.ok else "unknown")
            counts[status]+=1
            parts=unique(r.bad+r.ok+r.notes)
            details="; ".join(parts) if parts else "No concrete datapack entity or rule could be verified."
            row={k:"" for k in FIELDS}
            row.update(section=tab,row=n,status=status,sha256=digest(cells[:-1]),
                       npc_ids=";".join(map(str,sorted(r.ids["npc"]))),
                       item_ids=";".join(map(str,sorted(r.ids["item"]))),
                       skill_ids=";".join(map(str,sorted(r.ids["skill"]))),details=details)
            row.update(r.extra)
            output.append(row)
            evidence=unique(r.bad) if r.bad else unique(r.ok)
            if len(evidence)>8:
                evidence=evidence[:8]+[f"... {len(evidence)-8} more checks (see validation.csv)"]
            evidence+=r.notes
            label=(cells[0]+" / "+cells[1]).replace("|","/").replace("\n"," ")
            ev=("; ".join(evidence) if evidence else details).replace("|","/").replace("\n"," ")
            report.append(f"| {n} | {label} | {status} | {ev} |")
        report.append("")
        summary[tab]=(title,counts)
    buf=io.StringIO(newline="")
    w=csv.DictWriter(buf,fieldnames=FIELDS,lineterminator="\n")
    w.writeheader();w.writerows(output)
    md=["# Endgame reference validation","",
        "Generated by tools/qa/phantom/validate_endgame.py. Sheet row numbers include the header (first data row = 2).",
        "",
        "| Tab | Rows | matched | mismatched | unknown |","|---|---:|---:|---:|---:|"]
    total=collections.Counter()
    for tab,(title,c) in summary.items():
        total.update(c)
        md.append(f"| {title} | {sum(c.values())} | {c['matched']} | {c['mismatched']} | {c['unknown']} |")
        print(tab,sum(c.values()),dict(c))
    md.append(f"| **Total** | {sum(total.values())} | {total['matched']} | {total['mismatched']} | {total['unknown']} |")
    md += ["",
      "- **matched**: at least one concrete reference was verified against the datapack or server code, and no checked reference disagreed. Only these rows are loaded at runtime.",
      "- **mismatched**: a checked ID, name, level, location, drop or rule disagrees, or the source itself reports an unresolved conflict.",
      "- **unknown**: the row contains no concrete reference that this validator can verify (mostly general tactical advice).",
      "",
      "The sheet has no coordinate columns. Fourteen dungeon anchors, entrance and exit coordinates are derived from the datapack's named spawn files, Ziggurat spawns and teleporter data. The explicit Queen Ant coordinate is checked against its AI.",
      "A matched row does not verify every narrative claim, estimated time, reward rate or tactical recommendation. Original status values remain in the CSV files; Olympiad matchups remain qualitative hypotheses.",
      "Unconfirmed cell values (?) are preserved and are not converted into numbers.",
      ""]
    currency=["## Seven Signs currency","", "| Item | ID | Datapack name | Result |","|---|---:|---|---|"]
    for i in (6360,6361,6362,5575):
        actual=items[i].get("name") if i in items else "missing"
        currency.append(f"| {ITEM_EXPECTED[i]} | {i} | {actual} | {'matched' if actual==ITEM_EXPECTED[i] else 'mismatched'} |")
    currency.append("")
    content={ "validation.csv":buf.getvalue(),"VALIDATION.md":"\n".join(md+currency+report)}
    for fn,s in content.items():
        p=os.path.join(KB,fn)
        if WRITE:
            with open(p,"w",encoding="utf-8",newline="") as f:f.write(s)
        elif not os.path.exists(p) or read(p)!=s:
            sys.exit(f"{p} is out of date; rerun with --write")

if __name__=="__main__":
    main()
