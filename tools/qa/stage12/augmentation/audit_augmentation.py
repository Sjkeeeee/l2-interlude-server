#!/usr/bin/env python3
"""Compare the released Mobius Life Stone option catalog with aCis rev409."""
from collections import Counter
import argparse
from decimal import Decimal
import json
from pathlib import Path
import xml.etree.ElementTree as ET


def child_value(element, name):
    return element.find(name).attrib["val"]


def unique(entries, label):
    result = {}
    for key, value in entries:
        if key in result:
            raise ValueError(f"{label}: repeated {key}")
        result[key] = value
    return result


def audit(mobius, acis):
    mm = unique(((int(x.attrib["id"]), (int(child_value(x, "skillId")),
                int(child_value(x, "skillLevel")), child_value(x, "type")))
                for x in ET.parse(mobius / "augmentation_skillmap.xml").getroot().findall("augmentation")), "Mobius skill map")
    aa = unique(((int(x.attrib["id"]), (int(x.attrib["skillId"]),
                int(x.attrib["skillLevel"]), x.attrib["type"]))
                for x in ET.parse(acis / "skills.xml").getroot().findall("augmentation")), "aCis skill map")
    options = unique(((int(x.attrib["id"]), x) for f in sorted((mobius / "options").glob("*.xml"))
                      for x in ET.parse(f).getroot().findall("option")), "loaded option XML")
    groups, used = [], set()
    for weapon in ET.parse(mobius / "retailchances.xml").getroot().findall("weapon"):
        for stone in weapon.findall("stone"):
            for variation in stone.findall("variation"):
                for cat in variation.findall("category"):
                    option_ids = [int(x.attrib["id"]) for x in cat.findall("augment")]
                    used.update(option_ids)
                    group_kinds = Counter()
                    for option_id in option_ids:
                        x = options.get(option_id)
                        if x is None:
                            group_kinds["unresolved"] += 1
                            continue
                        group_kinds.update({k.tag for k in x})
                    weights = [Decimal(x.attrib["chance"]) for x in cat.findall("augment")]
                    groups.append({
                        "weapon": weapon.attrib["type"], "stone": int(stone.attrib["id"]),
                        "variation": int(variation.attrib["id"]), "category": int(cat.attrib["probability"]),
                        "rows": len(option_ids), "duplicates": len(option_ids) - len(set(option_ids)),
                        "sum_xml_weights": str(sum(weights)), "option_tags": dict(sorted(group_kinds.items()))
                    })
    option_skill_differences = []
    for option_id, (skill, level, _color) in sorted(mm.items()):
        entries = [] if option_id not in options else [
            (int(x.attrib["id"]), int(x.attrib["level"])) for x in options[option_id]
            if x.tag in {"active_skill", "passive_skill", "attack_skill", "critical_skill", "magic_skill"}
        ]
        if entries != [(skill, level)]:
            option_skill_differences.append({"id": option_id, "legacy": [skill, level], "option": entries})
    return {"mobius_mappings": len(mm), "acis_mappings": len(aa), "exact_mappings": sum(v == aa.get(k) for k,v in mm.items()),
            "mobius_only": sorted(mm.keys() - aa.keys()), "acis_only": sorted(aa.keys() - mm.keys()),
            "changed_shared": sorted(k for k in mm.keys() & aa.keys() if mm[k] != aa[k]),
            "loaded_options": len(options), "retail_referenced_options": len(used),
            "unresolved": sorted(used - options.keys()), "option_skill_differences": option_skill_differences,
            "reachable_option_skill_differences": [x for x in option_skill_differences if x["id"] in used],
            "groups": groups}


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mobius", type=Path)
    p.add_argument("acis", type=Path)
    args = p.parse_args()
    print(json.dumps(audit(args.mobius, args.acis), indent=2))
