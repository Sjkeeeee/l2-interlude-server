#!/usr/bin/env python3
"""Compare nominal x1 NPC datapack drops against exact aCis 409."""
from __future__ import annotations

import argparse
import csv
from collections import Counter, defaultdict
from dataclasses import dataclass
from decimal import Decimal
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET


ACIS_SHA = "55ff8a4ec7e186d9816cd549246b4cf1f59c9f12"
MOBIUS_NPCS = Path("L2J_Mobius_CT_0_Interlude/dist/game/data/stats/npcs")
ACIS_NPCS = Path("aCis_datapack/data/xml/npcs")
D = Decimal
ZERO, ONE, HUNDRED = D(0), D(1), D(100)
THRESHOLD = D(10)
# Boss encounter forms; include stationary Frintezza and alternate Antharas templates.
EPIC_IDS = frozenset({29001, 29006, 29014, 29019, 29020, 29022, 29028, 29045,
                      29046, 29047, 29066, 29067, 29068})
KINDS = ("common", "raid", "epic")
METRICS = ("chance_pct", "min_on_success", "max_on_success", "mean_on_success")
ROW_FIELDS = ("status", "boss_class", "npc_id", "mobius_name", "acis_name", "kind", "item_id",
              "relative_delta_max_pct", "changed_metrics", "invalid_amount_side", "mobius_file", "acis_file",
              *(f"{side}_{metric}" for metric in METRICS for side in ("mobius", "acis")))
NPC_FIELDS = ("npc_id", "boss_class", "status", "mobius_name", "acis_name",
              "mobius_type", "acis_type", "mobius_file", "acis_file",
              "mobius_items", "acis_items", "difference_rows")


@dataclass(frozen=True)
class Item:
    id: int
    minimum: int
    maximum: int
    chance: Decimal  # % of one successful category roll


@dataclass(frozen=True)
class Result:
    chance: Decimal  # fraction, unconditional across categories for same item
    minimum: int
    maximum: int
    expected: Decimal  # unconditional expected units


@dataclass(frozen=True)
class Profile:
    chance_pct: Decimal
    min_on_success: int | None
    max_on_success: int | None
    mean_on_success: Decimal | None
    invalid_amount: bool = False


@dataclass(frozen=True)
class Npc:
    name: str
    type: str
    location: str
    items: dict[tuple[str, int], Profile]


def chance(element: ET.Element, default: str | None = None) -> Decimal:
    raw = element.get("chance", default)
    if raw is None:
        raise ValueError(f"{element.tag} does not have a chance")
    value = D(raw)
    if not value.is_finite() or value < 0:
        raise ValueError(f"invalid chance: {raw!r}")
    return value


def item(element: ET.Element, id_attr: str) -> Item:
    return Item(int(element.attrib[id_attr]), int(element.attrib["min"]),
                int(element.attrib["max"]), chance(element))


def combine(results: list[Result]) -> Result:
    """Combine independent draws (or already-marginalized independent categories)."""
    failure = ONE
    guaranteed_min, possible_max = 0, 0
    guaranteed = False
    optional_mins = []
    expected = ZERO
    for result in results:
        if result.chance == 0:
            continue
        failure *= ONE - result.chance
        possible_max += result.maximum
        expected += result.expected
        if result.chance == 1:
            guaranteed = True
            guaranteed_min += result.minimum
        else:
            optional_mins.append(result.minimum)
    return Result(ONE - failure, guaranteed_min if guaranteed else min(optional_mins, default=0),
                  possible_max, expected)


def category(items: list[Item], gate_pct: Decimal, exclusive: bool) -> dict[int, Result]:
    gate = min(gate_pct, HUNDRED) / HUNDRED
    outcomes = defaultdict(list)
    remaining = HUNDRED
    for entry in items:
        weight = min(entry.chance, remaining)
        if exclusive:
            remaining -= weight
        probability = weight / HUNDRED
        mean = (D(entry.minimum) + D(entry.maximum)) / 2
        outcomes[entry.id].append(Result(probability, entry.minimum, entry.maximum,
                                         probability * mean))
    results = {}
    for item_id, values in outcomes.items():
        if exclusive:
            possible = [value for value in values if value.chance > 0]
            merged = Result(sum((v.chance for v in possible), ZERO),
                            min((v.minimum for v in possible), default=0),
                            max((v.maximum for v in possible), default=0),
                            sum((v.expected for v in possible), ZERO))
        else:
            merged = combine(values)
        results[item_id] = Result(merged.chance * gate, merged.minimum, merged.maximum,
                                  merged.expected * gate)
    return results


def read_npcs(directory: Path, side: str) -> tuple[dict[int, Npc], list[tuple]]:
    """Collect every NPC template, including NPCs with no drop."""
    if not directory.is_dir():
        raise ValueError(f"missing NPC data directory: {directory}")
    npcs = {}
    warnings = []
    for path in sorted(directory.rglob("*.xml")):
        location = path.relative_to(directory).as_posix()
        root = ET.parse(path).getroot()
        if root.tag != "list":
            raise ValueError(f"{path}: expected list element")
        for npc in root.findall("npc"):
            try:
                npc_id = int(npc.attrib["id"])
                if npc_id in npcs:
                    raise ValueError(f"duplicate NPC ID {npc_id}")
                drops = defaultdict(list)
                invalid_amount = set()

                def add(specs, gate, exclusive, kind, ordered=False):
                    if ordered:
                        specs.sort(key=lambda i: i.chance)
                    total = sum((i.chance for i in specs), ZERO)
                    if gate > HUNDRED:
                        warnings.append((side, location, npc_id, "", f"category_gate_clipped_{gate}"))
                    if exclusive and total > HUNDRED + D("0.01"):
                        warnings.append((side, location, npc_id, "", f"category_weights_clipped_{total}"))
                    for spec in specs:
                        if spec.minimum <= 0 or spec.maximum < spec.minimum:
                            key = (kind, spec.id)
                            invalid_amount.add(key)
                            warnings.append((side, location, npc_id, spec.id,
                                             f"invalid_amount_{spec.minimum}_{spec.maximum}"))
                    for item_id, result in category(specs, gate, exclusive).items():
                        drops[kind, item_id].append(result)

                if side == "mobius":
                    npc_type = npc.get("type", "")
                    for block in npc.findall("dropLists"):
                        for group_list in block:
                            if group_list.tag not in {"drop", "spoil"}:
                                raise ValueError(f"unknown Mobius channel {group_list.tag}")
                            for group in group_list:
                                if group.tag == "group" and group_list.tag == "drop":
                                    if any(node.tag != "item" for node in group):
                                        raise ValueError("unexpected Mobius group entry")
                                    add([item(node, "id") for node in group], chance(group),
                                        True, "drop", ordered=True)
                                elif group.tag == "item":
                                    add([item(group, "id")], HUNDRED, False, group_list.tag)
                                else:
                                    raise ValueError(f"unsupported Mobius {group_list.tag}/{group.tag}")
                elif side == "acis":
                    npc_type = next((node.get("val", "") for node in npc.findall("set")
                                     if node.get("name") == "type"), "")
                    for block in npc.findall("drops"):
                        for group in block:
                            kind = group.attrib["type"]
                            if group.tag != "category" or kind not in {"DROP", "CURRENCY", "HERB", "SPOIL"}:
                                raise ValueError(f"unknown aCis category {group.tag}/{kind}")
                            if any(node.tag != "drop" for node in group):
                                raise ValueError("unexpected aCis category entry")
                            add([item(node, "itemid") for node in group], chance(group, "100"),
                                kind != "SPOIL", "spoil" if kind == "SPOIL" else "drop")
                else:
                    raise ValueError(f"unknown datapack type: {side}")

                profiles = {}
                for key, outcomes in drops.items():
                    result = combine(outcomes)
                    can_compare_amount = result.chance > 0 and key not in invalid_amount
                    profiles[key] = Profile(
                        result.chance * 100,
                        result.minimum if can_compare_amount else None,
                        result.maximum if can_compare_amount else None,
                        result.expected / result.chance if can_compare_amount else None,
                        key in invalid_amount,
                    )
                npcs[npc_id] = Npc(npc.get("name", ""), npc_type, location, profiles)
            except (ArithmeticError, KeyError, ValueError) as error:
                raise ValueError(f"{path}: NPC {npc.get('id', '?')}: {error}") from error
    if not npcs:
        raise ValueError(f"no NPC templates found in {directory}")
    return npcs, warnings


def boss_class(npc_id: int, mobius: Npc | None, acis: Npc | None) -> str:
    types = {npc.type for npc in (mobius, acis) if npc is not None}
    if npc_id in EPIC_IDS or "GrandBoss" in types:
        return "epic"
    return "raid" if "RaidBoss" in types else "common"


def pct_delta(value: Decimal | int, reference: Decimal | int) -> Decimal:
    if reference == 0:
        return ZERO if value == 0 else D("Infinity")
    return abs(D(value) - D(reference)) / abs(reference) * 100


def changed(mobius: Profile, acis: Profile) -> dict[str, Decimal]:
    differences = {}
    for metric in METRICS:
        measured, reference = getattr(mobius, metric), getattr(acis, metric)
        if measured is None or reference is None:
            continue
        delta = pct_delta(measured, reference)
        if delta > THRESHOLD:
            differences[metric] = delta
    return differences


def compare(mobius: dict[int, Npc], acis: dict[int, Npc]) -> tuple[list[dict], list[dict]]:
    rows, npc_rows = [], []
    for npc_id in sorted(mobius.keys() | acis.keys()):
        left, right = mobius.get(npc_id), acis.get(npc_id)
        li, ri = left.items if left else {}, right.items if right else {}
        classification = boss_class(npc_id, left, right)
        shared = {"npc_id": npc_id, "boss_class": classification,
                  "mobius_name": left.name if left else "", "acis_name": right.name if right else "",
                  "mobius_file": left.location if left else "", "acis_file": right.location if right else ""}
        npc_count_before = len(rows)
        for key in sorted(li.keys() | ri.keys()):
            lp, rp = li.get(key), ri.get(key)
            differences = changed(lp, rp) if lp is not None and rp is not None else {}
            invalid = [side for side, profile in (("mobius", lp), ("acis", rp))
                       if profile is not None and profile.invalid_amount]
            if lp is None:
                status = "only_acis"
            elif rp is None:
                status = "only_mobius"
            elif differences:
                status = "delta_gt_10pct"
            elif invalid:
                status = "invalid_amount"
            else:
                continue
            rows.append({**shared, "status": status, "kind": key[0], "item_id": key[1],
                         "relative_delta_max_pct": max(differences.values(), default=None),
                         "changed_metrics": ";".join(differences), "invalid_amount_side": ";".join(invalid),
                         **{f"{side}_{metric}": getattr(entry, metric, None)
                            for side, entry in (("mobius", lp), ("acis", rp)) for metric in METRICS}})
        n_diff = len(rows) - npc_count_before
        status = ("only_acis" if left is None else "only_mobius" if right is None
                  else "different" if n_diff else "within_scope")
        npc_rows.append({**shared, "status": status, "mobius_type": left.type if left else "",
                         "acis_type": right.type if right else "", "mobius_items": len(li),
                         "acis_items": len(ri), "difference_rows": n_diff})
    return rows, npc_rows


def top_key(row: dict) -> tuple:
    return (-row["relative_delta_max_pct"], row["npc_id"], row["kind"], row["item_id"])


def printable(value):
    if isinstance(value, Decimal) and value.is_finite():
        as_text = format(value, "f")
        return as_text.rstrip("0").rstrip(".") if "." in as_text else as_text
    return value


def write_csv(path: Path, fields: tuple[str, ...], rows: list[dict]) -> None:
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields, lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow({key: printable(value) for key, value in row.items()})


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(root), *args], text=True,
                                   stderr=subprocess.PIPE).strip()


def verify_acis(root: Path) -> None:
    if git(root, "rev-parse", "HEAD") != ACIS_SHA:
        raise ValueError(f"aCis checkout must point to public rev 409 ({ACIS_SHA})")
    if git(root, "status", "--porcelain", "--untracked-files=all", "--", ACIS_NPCS.as_posix()):
        raise ValueError("aCis NPC data has local modifications; use a clean checkout")


def make_summary(rows, npcs, warnings, mobius_sha):
    lines = ["NPC drop/spoil audit: nominal XML x1; no runtime claim",
             f"Mobius checkout: {mobius_sha}", f"aCis rev 409: {ACIS_SHA}",
             f"Relative threshold: >{THRESHOLD}% against aCis", ""]

    def counts(title, entries, key="status"):
        counter = Counter(entry[key] for entry in entries)
        lines.append(f"{title} ({len(entries)}): " +
                     ", ".join(f"{label}={n}" for label, n in sorted(counter.items())))

    counts("NPC union", npcs)
    lines.append(f"Common IDs without declared items in either datapack: " +
                 str(sum(not n["mobius_items"] and not n["acis_items"] and
                         n["status"] == "within_scope" for n in npcs)))
    counts("Difference rows", rows)
    for kind in KINDS:
        counts(f"{kind} NPCs", [n for n in npcs if n["boss_class"] == kind])
        counts(f"{kind} rows", [r for r in rows if r["boss_class"] == kind])
    lines += [f"Data warnings: {len(warnings)}", "",
              "Top 50 numeric deltas (missing/extra items are listed separately in report.csv):",
              "rank\tnpc_id\tkind\titem_id\tboss_class\tmax_delta_pct\tmetrics"]
    top = sorted((r for r in rows if r["status"] == "delta_gt_10pct"), key=top_key)[:50]
    for i, row in enumerate(top, 1):
        keys = ("npc_id", "kind", "item_id", "boss_class", "relative_delta_max_pct", "changed_metrics")
        lines.append("\t".join([str(i), *(str(printable(row[key])) for key in keys)]))
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--acis", required=True, type=Path, help="clean public aCis rev 409 checkout")
    parser.add_argument("--mobius", type=Path, default=Path(__file__).resolve().parents[3],
                        help="L2Dex checkout (default: repository containing this script)")
    parser.add_argument("--out", type=Path, default=Path("drop-audit-results"), help="output directory")
    args = parser.parse_args(argv)
    try:
        verify_acis(args.acis)
        mobius_sha = git(args.mobius, "rev-parse", "HEAD")
        dirty = git(args.mobius, "status", "--porcelain", "--untracked-files=all", "--", MOBIUS_NPCS.as_posix())
        if dirty:
            raise ValueError("Mobius NPC data has local modifications; use a clean checkout")
        mobius, mobius_warnings = read_npcs(args.mobius / MOBIUS_NPCS, "mobius")
        acis, acis_warnings = read_npcs(args.acis / ACIS_NPCS, "acis")
        rows, npcs = compare(mobius, acis)
        warnings = mobius_warnings + acis_warnings
        args.out.mkdir(parents=True, exist_ok=True)
        write_csv(args.out / "report.csv", ROW_FIELDS, rows)
        write_csv(args.out / "npcs.csv", NPC_FIELDS, npcs)
        for kind in ("raid", "epic"):
            write_csv(args.out / f"{kind}.csv", ROW_FIELDS, [r for r in rows if r["boss_class"] == kind])
        with (args.out / "warnings.csv").open("w", encoding="utf-8", newline="") as stream:
            writer = csv.writer(stream, lineterminator="\n")
            writer.writerow(("side", "file", "npc_id", "item_id", "warning"))
            writer.writerows(warnings)
        summary = make_summary(rows, npcs, warnings, mobius_sha)
        (args.out / "summary.txt").write_text(summary, encoding="utf-8")
        print(summary, end="")
        return 0
    except (OSError, ValueError, ET.ParseError, subprocess.CalledProcessError) as error:
        print(f"drop_audit: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
