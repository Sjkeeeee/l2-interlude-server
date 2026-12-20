#!/usr/bin/env python3
"""Inventory scope classifications; never claim coverage from a static manifest."""
import csv
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1])
writer = csv.writer(sys.stdout)
writer.writerow(("npc_id", "name", "type", "historical", "active_named", "commented_named",
                 "direct_4091", "raw_xml", "stratum", "first_wave"))
special = {20554:"representative", 22009:"representative", 21261:"native_polymorph_start",
           21262:"polymorph_intermediate_only", 21263:"polymorph_intermediate_only",
           21264:"native_polymorph_final", 20552:"negative_grow_control"}
for p in sorted(root.glob("*.xml")):
    start = int(p.stem.split("-")[0]) if p.stem.split("-")[0].isdigit() else 0
    historical = (20000 <= start <= 21800 or 22000 <= start <= 22200)
    tree = ET.parse(p, parser=ET.XMLParser(target=ET.TreeBuilder(insert_comments=True)))
    for n in tree.findall("npc"):
        i = int(n.get("id"))
        active = any(s.get("name", "").casefold().startswith("selfbuff")
                     for s in n.findall("./parameters/skill"))
        commented = False
        for comment in (s for s in n.iter() if s.tag is ET.Comment):
            for raw in re.findall(r"<skill\b[^>]*?/>", comment.text or "", re.I):
                try:
                    commented |= ET.fromstring(raw).get("name", "").casefold().startswith("selfbuff")
                except ET.ParseError:
                    pass
        direct = any(s.get("id") == "4091" for s in n.findall("./skillList/skill"))
        if not (active or commented or direct or i in special): continue
        category = "active_named" if active else "commented_named" if commented else "direct_4091_only" if direct else "control"
        writer.writerow((i,n.get("name"),n.get("type"),int(historical),int(active),int(commented),int(direct),p.name,category,special.get(i,"deferred")))
