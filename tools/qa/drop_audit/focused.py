#!/usr/bin/env python3
"""Focused stage 4 loot/spoil audit; use the existing nominal-x1 comparator."""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from decimal import Decimal as D
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from audit import ACIS_NPCS, MOBIUS_NPCS, changed, read_npcs, verify_acis, write_csv

ZONES = {
    "catacombs": "Catacombs/*.xml",
    "toi": "Aden/TowerOfInsolence.xml",
    "fog": "Goddard/ForgeOfGods.xml",
    "it": "Goddard/ImperialTomb.xml",
    "varka": "Goddard/VarkaSlenosOutpost.xml",
    "ketra": "Goddard/KetraOrcOutpost.xml",
    "primeval": "Rune/PrimevalIsle.xml",
}
GRADES = {"C", "B", "A", "S"}
BOOK_NAME = re.compile(r"spellbook|tactical manual|amulet:|blueprint:", re.I)


def templates(directory, tag):
    return {int(e.attrib["id"]): e for f in directory.glob("*.xml")
            for e in ET.parse(f).getroot().findall(tag)}


def item_scope(data, items):
    roles = defaultdict(set)
    for recipe in ET.parse(data / "Recipes.xml").getroot().findall("item"):
        product = items.get(int(recipe.find("production").attrib["id"]))
        crystal = product.find("./set[@name='crystal_type']") if product is not None else None
        grade = crystal.get("val") if crystal is not None else None
        if grade not in GRADES:
            continue
        recipe_item = int(recipe.attrib["recipeId"])
        roles[recipe_item].add("recipe:" + grade)
        for ingredient in recipe.findall("ingredient"):
            iid = int(ingredient.attrib["id"])
            if iid != recipe_item:
                roles[iid].add("component:" + grade)
    for iid, item in items.items():
        name = item.get("name", "")
        if BOOK_NAME.search(name):
            roles[iid].add("book")
    return roles


def spawned(files, npcs):
    ids = set()
    for path in files:
        root = ET.parse(path).getroot()
        if root.get("enabled", "true").lower() == "true":
            ids.update(int(e.attrib["id"]) for e in root.iter("npc"))
    queue = list(ids & npcs.keys())
    while queue:
        for e in npcs[queue.pop()].findall("./parameters/minions/npc"):
            mid = int(e.attrib["id"])
            if mid in npcs and mid not in ids:
                ids.add(mid)
                queue.append(mid)
    return ids


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mobius", required=True, type=Path)
    parser.add_argument("--acis", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    verify_acis(args.acis)
    npath = args.mobius / MOBIUS_NPCS
    data = npath.parent.parent
    m, mw = read_npcs(npath, "mobius")
    a, _ = read_npcs(args.acis / ACIS_NPCS, "acis")
    items = templates(data / "stats/items", "item")
    roles = item_scope(data, items)
    npcs = templates(npath, "npc")
    zones = {}
    for zone, pattern in ZONES.items():
        files = list((data / "spawns").glob(pattern))
        if not files:
            raise ValueError(f"no spawn files for {zone}")
        zones[zone] = {i for i in spawned(files, npcs)
                       if i in m and (m[i].items or (i in a and a[i].items))}
    known = set.union(*zones.values())
    all_spawns = spawned((data / "spawns").rglob("*.xml"), npcs)
    zones["other_spoil_40+"] = {
        i for i in all_spawns & m.keys() - known
        if m[i].type == "Monster" and int(npcs[i].get("level", "0")) >= 40
        and any(ch == "spoil" and iid in roles
                for n in (m.get(i), a.get(i)) if n for ch, iid in n.items)
    }
    sources = defaultdict(set)
    for i, n in m.items():
        for (_, iid), profile in n.items.items():
            if profile.chance_pct > 0 and not profile.invalid_amount:
                sources[iid].add(i)
    fields = ("zone", "npc_id", "name", "channel", "item_id", "item", "roles", "status",
              "mobius_pct", "acis_pct", "mobius_amount", "acis_amount", "mobius_templates",
              "mobius_spawned_templates")
    rows = []
    summary = []
    for zone, ids in zones.items():
        counts = Counter(npcs=len(ids), paired=len(ids & a.keys()))
        for i in sorted(ids):
            left, right = m[i].items, a[i].items if i in a else {}
            for channel, iid in sorted(left.keys() | right.keys()):
                if iid not in roles:
                    continue
                lp, rp = left.get((channel, iid)), right.get((channel, iid))
                if lp is None:
                    status = "only_acis"
                elif rp is None:
                    status = "only_l2dex"
                elif lp.invalid_amount or rp.invalid_amount:
                    status = "invalid_amount"
                elif changed(lp, rp):
                    status = "delta_gt_10"
                else:
                    counts["within_10"] += 1
                    continue
                counts[status] += 1
                rows.append(dict(zip(fields, (
                    zone, i, m[i].name, channel, iid, items[iid].get("name", ""),
                    " ".join(sorted(roles[iid])), status,
                    lp.chance_pct if lp else "", rp.chance_pct if rp else "",
                    f"{lp.min_on_success}-{lp.max_on_success}" if lp else "",
                    f"{rp.min_on_success}-{rp.max_on_success}" if rp else "",
                    len(sources[iid]), len(sources[iid] & all_spawns),
                ))))
        summary.append(zone + " " + " ".join(f"{k}={counts[k]}" for k in (
            "npcs", "paired", "within_10", "delta_gt_10", "only_acis", "only_l2dex", "invalid_amount")))
    scope = set.union(*zones.values())
    issues = [row for row in mw if row[2] in scope]
    raw_entries = raw_groups = 0
    for i in sorted(scope):
        for block in npcs[i].findall("dropLists"):
            for channel in block:
                for e in channel:
                    group = e.tag == "group"
                    b = e.findall("item") if group else [e]
                    raw_groups += int(group)
                    raw_entries += len(b)
                    location = m[i].location
                    if group and not b:
                        issues.append(("mobius", location, i, "", "empty_group"))
                    for row in b:
                        iid = int(row.attrib["id"])
                        if iid not in items:
                            issues.append(("mobius", location, i, iid, "unknown_item"))
                        if D(row.attrib["chance"]) > 100:
                            issues.append(("mobius", location, i, iid, "weight_above_100"))
    summary.append(f"unique_npcs={len(scope)} drop_groups={raw_groups} rows={raw_entries} warnings={len(issues)}")
    args.out.mkdir(parents=True, exist_ok=True)
    write_csv(args.out / "loot-deltas.csv", fields, rows)
    issue_fields = ("side", "file", "npc", "item", "reason")
    write_csv(args.out / "loot-warnings.csv", issue_fields, [dict(zip(issue_fields, r)) for r in issues])
    text = "\n".join(summary) + "\n"
    (args.out / "summary.txt").write_text(text, encoding="utf-8")
    print(text, end="")


if __name__ == "__main__":
    main()
