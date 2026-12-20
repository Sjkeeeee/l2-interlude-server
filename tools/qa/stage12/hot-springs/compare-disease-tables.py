#!/usr/bin/env python3
"""Compare the Hot Springs values against the open rev409 XML (not retail evidence)."""
from decimal import Decimal
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

l2dex, acis = [ET.parse(Path(arg)).getroot() for arg in sys.argv[1:]]
total = 0
for id_, suffix in zip(range(4551, 4555), "ABCD"):
    def skill(root):
        return root.find(f'./skill[@id="{id_}"]')
    def tables(element):
        return {
            t.get("name").lower().replace("#rcrit", "#critrate"): tuple(map(Decimal, t.text.split()))
            for t in element.findall("table")
            if t.get("name") not in {"#abnormalLevels", "#stackOrder"}
        }
    a, b = map(skill, (l2dex, acis))
    assert a.get("levels") == b.get("levels") == "10"
    assert a.findtext("abnormalTime") == b.find("./for/effect").get("time") == "3600"
    assert a.findtext("abnormalType").lower() == b.find("./for/effect").get("stackType") == f"spa_disease_{suffix.lower()}"
    assert tables(a) == tables(b), (id_, tables(a), tables(b))
    assert len(tables(a)) == 2 and all(len(v) == 10 for v in tables(a).values())
    total += sum(map(len, tables(a).values()))
    print(f"{id_} slot=SPA_DISEASE_{suffix} ranks=10 duration=3600 Lv4={[(name, str(v[3])) for name, v in tables(a).items()]}")
assert total == 80
print(f"matching_stat_values={total}")
