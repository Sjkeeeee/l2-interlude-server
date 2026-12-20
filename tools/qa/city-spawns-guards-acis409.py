#!/usr/bin/env python3
"""Compare fixed guards and territory declarations without equating aCis with retail."""
import argparse
import json
import math
import re
import unicodedata
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from pathlib import Path


def xml(directory):
    if not directory.is_dir():
        raise ValueError(f"Missing input: {directory}")
    for path in sorted(directory.rglob("*.xml")):
        root = ET.parse(path).getroot()
        if root.get("enabled", "true").lower() != "false":
            yield path, root


def templates(directory):
    out = {}
    for _, root in xml(directory):
        for npc in root.findall("npc"):
            kind = npc.get("type") or next(
                (p.get("val", "") for p in npc.findall("set") if p.get("name") == "type"), ""
            )
            out[int(npc.attrib["id"])] = (npc.get("name", ""), kind.removeprefix("L2").casefold(), npc.get("alias", ""))
    return out


def norm(name):
    return re.sub(r"[^\w]+", " ", unicodedata.normalize("NFKC", name).casefold()).strip()


def guard(template):
    return template[1] in {"guard", "defender", "guardnpc"}


def polygon(element, axis):
    return (
        element.get("name"), int(element.get("minZ")), int(element.get("maxZ")),
        [(int(n.get(axis[0])), int(n.get(axis[1]))) for n in element.findall("node")],
    )


def zone_for(x, y, z, scope):
    for name, low, high, vertices in scope:
        if not low <= z <= high:
            continue
        if len(vertices) == 2:
            if min(a[0] for a in vertices) <= x <= max(a[0] for a in vertices) and min(
                a[1] for a in vertices
            ) <= y <= max(a[1] for a in vertices):
                return name
        elif len(vertices) > 2:
            inside = False
            for (u, v), (q, w) in zip(vertices, vertices[1:] + vertices[:1]):
                if (q-u)*(y-v) == (w-v)*(x-u) and min(u, q) <= x <= max(u, q) and min(v, w) <= y <= max(v, w):
                    return name
                if (v > y) != (w > y) and x < (q-u)*(y-v)/(w-v)+u:
                    inside = not inside
            if inside:
                return name
    return None


def row(npc_id, position, heading, quantity, phase, path, spawn, template, zones):
    return dict(id=npc_id, xyz=position, heading=heading, quantity=quantity, phase=phase, path=path,
                spawn=spawn, zone=zone_for(*position, zones) if position else None,
                name=template[0], type=template[1], alias=template[2])


def mobius_rows(root, zones, include=guard):
    data = templates(root / "stats" / "npcs")
    fixed, areas = [], []
    files = 0
    for path, document in xml(root / "spawns"):
        files += 1
        for spawn in document.findall("spawn"):
            for npc in spawn.iter("npc"):
                npc_id = int(npc.attrib["id"])
                template = data.get(npc_id, ("", "", ""))
                if not include(template):
                    continue
                xyz = [npc.get(axis) for axis in ("x", "y", "z")]
                position = tuple(map(int, xyz)) if all(v is not None for v in xyz) else None
                heading = int(npc.get("heading")) if npc.get("heading") is not None else None
                (fixed if position else areas).append(row(
                    npc_id, position, heading, int(npc.get("count", "1")), npc.get("periodOfDay", "all").casefold(),
                    path.relative_to(root).as_posix(), spawn.get("name", ""), template, zones))
    return fixed, areas, files


def acis_rows(root, zones, include=guard):
    data = templates(root / "npcs")
    fixed, areas, geometry = [], [], {}
    for file, document in xml(root / "spawnlist"):
        path = file.relative_to(root).as_posix()
        geometry[path] = {t.get("name"): polygon(t, "xy") for t in document.findall("territory") if t.get("minZ") is not None}
        for spawn in document.findall("npcmaker"):
            ai = spawn.find("ai")
            phase = "all"
            if ai is not None:
                phase = next(("night" if v.get("val") == "1" else "day"
                              for v in ai.findall("set") if v.get("name") == "IsNight"), "all")
                if phase == "all" and ai.get("type") not in ("on_day_night_spawn", "default_maker", "default", "default_npc_maker"):
                    phase = "maker:" + ai.get("type", "unknown")
            for npc in spawn.findall("npc"):
                npc_id = int(npc.attrib["id"])
                template = data.get(npc_id, ("", "", ""))
                if not include(template):
                    continue
                pos = npc.get("pos", "").split(";")
                xyz, heading = (tuple(map(int, pos[:3])), int(pos[3])) if len(pos) == 4 else (None, None)
                record = row(npc_id, xyz, heading, int(npc.get("total", "1")), phase, path,
                             spawn.get("name", ""), template, zones)
                if not xyz:
                    record["territory"] = spawn.get("territory")
                (fixed if xyz else areas).append(record)
    return fixed, areas, geometry


def near(lhs, rhs):
    if lhs["phase"] != rhs["phase"] or (lhs["zone"] and rhs["zone"] and lhs["zone"] != rhs["zone"]):
        return False
    return abs(lhs["xyz"][2] - rhs["xyz"][2]) <= 32 and math.dist(lhs["xyz"][:2], rhs["xyz"][:2]) <= 80


def matches(mobius, acis):
    candidates = []
    generic = {"", "guard", "sentinel", "sentry", "defender", "watchman", "patrol"}
    for i, current in enumerate(mobius):
        for j, compare in enumerate(acis):
            same = current["id"] == compare["id"]
            exact = current["xyz"] == compare["xyz"]
            name = norm(current["name"])
            if not same and (name in generic or name != norm(compare["name"])):
                continue
            if not exact and not near(current, compare):
                continue
            candidates.append((0 if same and exact else 1 if same else 2 if exact else 3,
                               math.dist(current["xyz"], compare["xyz"]), i, j))
    m_count = Counter((k, i) for k, _, i, _ in candidates)
    a_count = Counter((k, j) for k, _, _, j in candidates)
    used_m, used_a, pairs = set(), set(), []
    for kind, dist, i, j in sorted(candidates):
        if i in used_m or j in used_a or (kind and (m_count[kind, i] != 1 or a_count[kind, j] != 1)):
            continue
        used_m.add(i)
        used_a.add(j)
        current, compare = mobius[i], acis[j]
        h, b = current["heading"], compare["heading"]
        pairs.append(dict(method=["id_xyz", "id_near", "specific_name_xyz", "specific_name_near"][kind],
                          dist=round(dist, 2), phase_match=current["phase"] == compare["phase"],
                          heading_delta=abs((h-b+32768) % 65536-32768) if h is not None and b is not None else None,
                          m=current, a=compare))
    return pairs, [x for i, x in enumerate(mobius) if i not in used_m], [x for j, x in enumerate(acis) if j not in used_a]


def audit(mobius, acis):
    zones = [polygon(z, "XY") for z in ET.parse(mobius / "zones" / "custom_town.xml").getroot().findall("zone")
             if z.get("type") == "TownZone"]
    mr, mp, files = mobius_rows(mobius, zones)
    ar, ap, geometry = acis_rows(acis, zones)
    pairs, unm, una = matches(mr, ar)
    keys, places = defaultdict(list), defaultdict(list)
    for record in mr:
        keys[record["id"], *record["xyz"]].append(record)
        if record["zone"]:
            places[record["zone"], *record["xyz"]].append(record)
    towns = []
    for name, *_ in zones:
        eligible = [p for p in pairs if p["m"]["zone"] == name]
        towns.append(dict(zone=name, m=sum(x["quantity"] for x in mr if x["zone"] == name),
                          a=sum(x["quantity"] for x in ar if x["zone"] == name),
                          match=Counter(p["method"] for p in eligible),
                          heading_exact=sum(p["heading_delta"] == 0 for p in eligible),
                          m_unmatched=sum(x["zone"] == name for x in unm),
                          a_unmatched=sum(x["zone"] == name for x in una)))
    territorial = [dict(m=x, candidates=[t for t in ap
                   if t["id"] == x["id"] and t["phase"] == x["phase"]
                   and (v := geometry[t["path"]].get(t["territory"])) and zone_for(*x["xyz"], [v])]) for x in unm]
    return dict(m_spawn_files=files, m_fixed_guard_rows=len(mr), a_fixed_guard_rows=len(ar),
                towns=towns, m_cityfile_counts=Counter(x["path"] for x in mr if x["path"].endswith("NPCs.xml")),
                match=pairs, m_unmatched=unm, a_unmatched=una, m_territory_guard=mp, a_territory_guard=ap,
                m_unmatched_inside_comparator_territory=territorial,
                exact_duplicate_candidates=[v for v in keys.values() if len(v) > 1 or sum(x["quantity"] for x in v) > 1],
                same_xyz_different_guard_id_in_town=[v for v in places.values() if len({x["id"] for x in v}) > 1],
                likely_custom_path_or_ID=[x for x in mr+mp if "custom" in x["path"].casefold()
                                          or "stage" in x["path"].casefold() or x["id"] >= 50000])


def civic_audit(mobius, acis):
    """Fixed civic service/content rows in shared L2Dex TownZone geometry."""
    zones = [polygon(z, "XY") for z in ET.parse(mobius / "zones" / "custom_town.xml").getroot().findall("zone")
             if z.get("type") == "TownZone"]
    excluded = {"guard", "defender", "guardnpc", "monster", "raidboss", "grandboss", "flyterrainobject"}

    def service(template):
        return bool(template[1]) and template[1] not in excluded

    mrows, _, _ = mobius_rows(mobius, zones, service)
    arows, areas, _ = acis_rows(acis, zones, service)
    mt = {int(n.attrib["id"]): f.relative_to(mobius / "stats" / "npcs").as_posix()
          for f, r in xml(mobius / "stats" / "npcs") for n in r.findall("npc")}
    at = templates(acis / "npcs")
    mr, ar = ([q for q in rows if q["zone"]] for rows in (mrows, arows))
    by_town_id, anywhere, by_town_name = defaultdict(list), defaultdict(list), defaultdict(list)
    aliases = {"warehousekeeper": "warehouse", "gatekeeper": "teleporter",
               "clanhallmanagernpc": "clanhallmanager", "olympiadmanagernpc": "olympiadmanager"}
    generic = {"", "guard", "patrol", "manager", "monument", "adventure guildsman", "adventurer guildsman",
               "newbie guide", "priest of dawn", "priestess of dusk", "warehouse keeper", "gatekeeper",
               "auctioneer", "broadcasting tower", "blacksmith", "pet manager", "fisherman",
               "event manager", "manor manager", "clan hall manager", "symbol maker", "christmas tree",
               "treasure chest", "grand olympiad manager"}

    def name_key(q):
        return q["zone"], norm(q["name"]), aliases.get(q["type"], q["type"])

    def event_hint(q):
        return ((q["phase"].startswith("maker:") and any(w in q["phase"] for w in
                 ("event", "christmas", "season", "festival")))
                or bool(set(norm(q["name"]).split()) & {"christmas", "santa", "trainee"}))

    def close_xyz(m, n):
        # Geometry only. Civic pairing additionally requires same phase and shared TownZone;
        # boundary candidates intentionally allow the comparator point just outside that polygon.
        return abs(m["xyz"][2] - n["xyz"][2]) <= 32 and math.dist(m["xyz"][:2], n["xyz"][:2]) <= 80

    def phase_close(m, n):
        return m["phase"] == n["phase"] and close_xyz(m, n)

    for j, q in enumerate(ar):
        by_town_id[q["zone"], q["id"]].append(j)
        if norm(q["name"]) not in generic:
            by_town_name[name_key(q)].append(j)
    for q in arows:
        anywhere[q["id"]].append(q)

    pairs, used = {}, set()

    def assign_step(label, candidates):
        proposed = {i: [j for j in candidates(m) if j not in used]
                    for i, m in enumerate(mr) if i not in pairs}
        demand = Counter(j for matches in proposed.values() for j in matches)
        for i, matches in proposed.items():
            if len(matches) == 1 and demand[matches[0]] == 1:
                j = matches[0]
                pairs[i] = label, ar[j]
                used.add(j)

    def same_id(m, check):
        return (j for j in by_town_id[m["zone"], m["id"]]
                if ar[j]["phase"] == m["phase"] and check(m, ar[j]))

    assign_step("same_id_xyz", lambda m: same_id(m, lambda x, y: x["xyz"] == y["xyz"]))
    assign_step("same_id_near", lambda m: same_id(m, close_xyz))
    assign_step("same_id_moved_same_town", lambda m: same_id(m, lambda x, y: True))
    assign_step("alternate_id_candidate", lambda m: (
        j for j in by_town_name[name_key(m)] if ar[j]["id"] != m["id"] and phase_close(m, ar[j])))

    result = []
    territorial_ids = {q["id"] for q in areas}
    for i, m in enumerate(mr):
        template, pool = mt[m["id"]], anywhere[m["id"]]
        candidates = []
        if i in pairs:
            label, n = pairs[i]
        else:
            n = None
            if template.startswith("custom/"):
                label = "local_custom_template"
            elif same_town := [q for q in pool if q["zone"] == m["zone"]]:
                label, candidates = "same_id_unpaired_same_town", same_town
            elif pool:
                outside = [q for q in pool if not q["zone"] and phase_close(m, q)]
                if outside:
                    label, candidates = "same_id_near_outside_town", outside
                else:
                    label, candidates = "same_id_fixed_elsewhere", pool
            elif m["id"] in territorial_ids:
                label = "same_id_territory_only"
                candidates = [q for q in areas if q["id"] == m["id"]]
            else:
                label = "template_exists_no_comparator_spawn" if m["id"] in at else "no_comparator_template_or_spawn"
        h, b = m["heading"], n["heading"] if n else None
        result.append(dict(status=label, m=m, a=n, comparator_candidates=candidates,
                           heading_delta=abs((h-b+32768) % 65536 - 32768) if h is not None and b is not None else None,
                           event_hint=event_hint(m), template=template))
    left = [q for j, q in enumerate(ar) if j not in used]
    towns = [dict(zone=z, m=sum(q["zone"] == z for q in mr), a=sum(q["zone"] == z for q in ar),
                  statuses=dict(Counter(q["status"] for q in result if q["m"]["zone"] == z)),
                  a_unmatched=sum(q["zone"] == z for q in left)) for z, *_ in zones]
    return dict(city_towns=towns, rows=result, a_unmatched=left,
                a_unmatched_event_hint=sum(map(event_hint, left)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mobius", type=Path)
    parser.add_argument("acis", type=Path)
    parser.add_argument("--civic", action="store_true", help="audit non-guard civic NPCs in TownZone polygons")
    args = parser.parse_args()
    selected = civic_audit if args.civic else audit
    print(json.dumps(selected(args.mobius, args.acis), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

