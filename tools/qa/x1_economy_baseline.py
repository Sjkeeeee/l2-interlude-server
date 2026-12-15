#!/usr/bin/env python3
"""Read-only, nominal x1 prices and loot for the benchmark in docs/QA_X1_ECONOMY.md."""
from decimal import Decimal
from pathlib import Path
import xml.etree.ElementTree as ET

GAME = Path(__file__).resolve().parents[2] / "L2J_Mobius_CT_0_Interlude/dist/game"
DATA = GAME / "data"
MOBS = (
    (20131, "TalkingIsland/TalkingIslandMonsters.xml", None),
    (20103, "TalkingIsland/TalkingIslandMonsters.xml", None),
    (20248, "Giran/GorgonFlowerGarden.xml", 1865),
    (20249, "Giran/GorgonFlowerGarden.xml", 1865),
)
SHOPS = (
    (30004, 2, "3000400", (1835, 1060, 736)),
    (30001, 2, "3000100", (66,)),
    (30084, 0, "3008400", (172, 293)),
)


def one(node, path):
    matches = node.findall(path)
    if len(matches) != 1:
        raise ValueError(f"{path}: expected one entry, got {len(matches)}")
    return matches[0]


def stat(folder, kind, object_id):
    start = object_id // 100 * 100
    root = ET.parse(DATA / "stats" / folder / f"{start:05}-{start + 99:05}.xml")
    return one(root, f"./{kind}[@id='{object_id}']")


def expected(drop, group_chance=Decimal(100)):
    low, high = int(drop.get("min")), int(drop.get("max"))
    chance = Decimal(drop.get("chance"))
    if not (0 <= low <= high and 0 <= chance <= 100 and 0 <= group_chance <= 100):
        raise ValueError("outside supported x1 calculation")
    return Decimal(low + high) / 2 * chance * group_chance / 10000


def props(path):
    return dict((key.strip(), value.strip()) for raw in path.read_text(encoding="utf-8-sig").splitlines()
                if (line := raw.strip()) and not line.startswith(("#", "!")) and "=" in line
                for key, value in [line.split("=", 1)])


def main():
    conf = GAME / "config"
    for path in (conf / "Rates.ini", conf / "presets/x1/Rates.ini"):
        values = props(path)
        for key in ("DeathDropAmountMultiplier", "DeathDropChanceMultiplier",
                    "SpoilDropAmountMultiplier", "SpoilDropChanceMultiplier"):
            if Decimal(values[key]) != 1:
                raise ValueError(f"{path.name}: {key} must be x1")
        for key in ("DropAmountMultiplierByItemId", "DropChanceMultiplierByItemId"):
            entries = dict(part.split(",", 1) for part in values[key].split(";") if part)
            if any(Decimal(entries.get(str(item), "1")) != 1 for item in (57, 1865)):
                raise ValueError(f"{path.name}: selected items must be x1")
    stage = props(conf / "Custom/ServerStage.ini")
    phantom = props(conf / "Custom/Phantom.ini")
    if (stage["Enabled"].lower(), stage["StartStage"], phantom["Enabled"].lower()) != ("true", "D", "false"):
        raise ValueError("expected stage D and phantoms off")
    print(f"D level cap: {stage['LevelCaps'].split(',')[0].strip()}")
    print("NPC | level | adena/kill (nominal) | Varnish/spoiled kill (nominal)")
    for npc_id, spawn, spoil_id in MOBS:
        npc = stat("npcs", "npc", npc_id)
        if ET.parse(DATA / "spawns" / spawn).find(f".//npc[@id='{npc_id}']") is None:
            raise ValueError(f"NPC {npc_id} missing from {spawn}")
        groups = [g for g in npc.findall("./dropLists/drop/group") if g.find("./item[@id='57']") is not None]
        if len(groups) != 1 or len(groups[0].findall("item")) != 1:
            raise ValueError("expected a single group containing only adena")
        adena = expected(one(groups[0], "./item[@id='57']"), Decimal(groups[0].get("chance")))
        spoil = "n/a"
        if spoil_id is not None:
            spoil_row = one(npc, f"./dropLists/spoil/item[@id='{spoil_id}']")
            spoil = f"{expected(spoil_row):.4f}"
        print(f"{npc.get('name')} ({npc_id}) | {npc.get('level')} | {adena:.2f} | {spoil}")
    print("NPC | item | unit base price | unit price with town tax only")
    price_configs = ET.parse(DATA / "MerchantPriceConfig.xml")
    for npc_id, tax_id, list_id, items in SHOPS:
        npc = stat("npcs", "npc", npc_id)
        buylist = ET.parse(DATA / "buylists" / f"{list_id}.xml")
        if str(npc_id) not in [n.text.strip() for n in buylist.findall("./npcs/npc")]:
            raise ValueError(f"buylist {list_id} does not list merchant {npc_id}")
        tax = Decimal(one(price_configs, f"./priceConfig[@id='{tax_id}']").get("baseTax"))
        for item_id in items:
            entry = one(buylist, f"./item[@id='{item_id}']")
            item = stat("items", "item", item_id)
            reference = int(one(item, "./set[@name='price']").get("val"))
            if entry.get("price") is not None:
                raise ValueError("shop override outside nominal benchmark")
            # BuyList.java casts a binary double to int (e.g. 400 × 1.15 becomes 459).
            print(f"{npc.get('name')} | {item.get('name')} ({item_id}) | {reference} | "
                  f"{int(reference * (1 + float(tax) / 100))}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, ET.ParseError, ArithmeticError) as exc:
        raise SystemExit(f"Baseline unavailable: {exc}") from exc
