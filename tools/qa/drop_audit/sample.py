#!/usr/bin/env python3
"""P2 stratified NPC audit, with independently reconciled line-level XML evidence."""
from __future__ import annotations

import argparse
import csv
from collections import Counter, defaultdict
from decimal import Decimal
from fractions import Fraction
from itertools import product
from pathlib import Path
from xml.parsers.expat import ParserCreate

import audit

COMMON = (20003, 20317, 20325, 20311, 20120, 20013, 20153, 20143,
          20016, 20068, 20154, 20494, 20067, 21140, 21143, 20083,
          20145, 20577, 20783, 20659, 20135, 20555, 20646, 20134,
          20803, 20620, 21445, 22094, 20828, 22224)
RAIDS = (25001, 25079, 25007, 25115, 25010, 25073, 25035, 25220, 25325, 29056)
EPICS = (29001, 29006, 29014, 29022, 29019, 29020, 29028, 29047)
IDS = frozenset(COMMON + RAIDS + EPICS)
MOBIUS_DATA = audit.MOBIUS_NPCS.parents[1]
MOB_LINK = "https://github.com/Sjkeeeee/l2-interlude-server/blob/"
ACIS_LINK = f"https://gitlab.com/Tryskell/acis_public/-/blob/{audit.ACIS_SHA}/"
PROPOSALS = {
    "only_acis": "Кандидат: добавить позицию по aCis после сверки с независимым источником.",
    "only_mobius": "Кандидат: убрать позицию по aCis после сверки с независимым источником.",
    "invalid_amount": "Сверить исходник диапазона; вариант aCis проверить отдельно, не переставлять min/max автоматически.",
    "delta_gt_10pct": "Кандидат: сблизить помеченные метрики с aCis; проверить источник и пересчитать группу целиком.",
    "delta_le_10pct": "Оставить до подтверждения другим источником: числовая дельта ниже порога G3.",
    "amount_unavailable": "Проверить шанс и границы по источнику; количество пока не сравнивать.",
}


def xml(path, start, end=lambda *args: None):
    parser = ParserCreate()
    parser.StartElementHandler = lambda tag, attrs: start(tag, attrs, parser.CurrentLineNumber)
    parser.EndElementHandler = lambda tag: end(tag, parser.CurrentLineNumber)
    with path.open("rb") as stream:
        parser.ParseFile(stream)


def source_data(root, rel, mobius):
    npcs = {}
    for path in sorted((root / rel).glob("*.xml")):
        current, stack = None, []

        def start(tag, attrs, line):
            nonlocal current
            if tag == "npc" and len(stack) == 1:
                key = int(attrs["id"])
                if key in IDS:
                    current = {"src": path.relative_to(root).as_posix(), "line": line,
                               "name": attrs["name"], "level": attrs.get("level"), "groups": {}}
                    npcs[key] = current
            if current is not None:
                if not mobius and tag == "set" and attrs.get("name") == "level":
                    current["level"] = attrs["val"]
                parent = stack[-1] if stack else None
                if mobius and tag == "item" and parent and parent[0] in ("drop", "spoil", "group"):
                    kind = parent[0] if parent[0] != "group" else "drop"
                    grouped = parent[0] == "group"
                    g = (kind, parent[2] if grouped else line, parent[1]["chance"] if grouped else "100", grouped)
                    id_field = "id"
                elif not mobius and tag == "drop" and parent and parent[0] == "category":
                    spoil = parent[1]["type"] == "SPOIL"
                    g = ("spoil" if spoil else "drop", parent[2], parent[1].get("chance", "100"), not spoil)
                    id_field = "itemid"
                else:
                    g = None
                if g:
                    current["groups"].setdefault(g, []).append(
                        (int(attrs[id_field]), attrs["min"], attrs["max"], attrs["chance"], line))
            stack.append((tag, attrs, line))

        def end(tag, line):
            nonlocal current
            stack.pop()
            if tag == "npc" and len(stack) == 1 and current is not None:
                current["end"] = line
                current = None
        xml(path, start, end)
    if set(npcs) != IDS:
        raise ValueError(f"unresolved NPC in {rel}: {sorted(IDS - npcs.keys())}")
    return npcs


def point_map(npc, mobius):
    """Independently verify metrics from raw XML, using exact rational probabilities."""
    sources, categories = defaultdict(list), defaultdict(list)
    for (kind, line, gate, exclusive), entries in npc["groups"].items():
        gate_value = min(Fraction(gate), 100) / 100
        positions = defaultdict(list)
        remaining = Fraction(100)
        if mobius and exclusive:
            entries = sorted(entries, key=lambda e: Fraction(e[3]))
        for ident, lower, upper, weight, item_line in entries:
            lower, upper = int(lower), int(upper)
            p = min(Fraction(weight), remaining) / 100
            if exclusive:
                remaining -= p * 100
            positions[ident].append((p, lower, upper))
            sources[kind, ident].append((line, item_line, gate, weight, lower, upper))
        for ident, options in positions.items():
            terms = []
            if exclusive:
                terms = [v for v in options if v[0]] + [(1 - sum(v[0] for v in options), 0, 0)]
            else:
                for choices in product((False, True), repeat=len(options)):
                    prob, lo, hi = Fraction(1), 0, 0
                    for chosen, (p, lower, upper) in zip(choices, options):
                        prob *= p if chosen else 1 - p
                        if chosen:
                            lo += lower
                            hi += upper
                    if prob:
                        terms.append((prob, lo, hi))
            categories[kind, ident].append([(p * gate_value, lo, hi) for p, lo, hi in terms if p and gate_value]
                                           + ([(1 - gate_value, 0, 0)] if gate_value < 1 else []))
    metrics = {}
    for key, groups in categories.items():
        valid = all(0 < lo <= hi for _, _, _, _, lo, hi in sources[key])
        p_none, expected = Fraction(1), Fraction(0)
        guaranteed, optional, maxima = [], [], []
        for g in groups:
            present = [(p, lo, hi) for p, lo, hi in g if (lo, hi) != (0, 0)]
            absent = sum((p for p, lo, hi in g if (lo, hi) == (0, 0)), Fraction(0))
            p_none *= absent
            expected += sum((p * Fraction(lo + hi, 2) for p, lo, hi in present), Fraction(0))
            if present:
                (optional if absent else guaranteed).append(min(lo for _, lo, _ in present))
                maxima.append(max(hi for _, _, hi in present))
        p = 1 - p_none
        lo = sum(guaranteed) if guaranteed else min(optional, default=0)
        metrics[key] = (p * 100, lo if valid and p else None,
                        sum(maxima) if valid and p else None, expected / p if valid and p else None)
    return sources, metrics


def close(got, expected):
    return got is expected if (got is None or expected is None) else abs(Fraction(got) - expected) < Fraction(1, 10**17)


def cell(value):
    if isinstance(value, Fraction):
        value = Decimal(value.numerator) / Decimal(value.denominator)
    return audit.printable(value)


def proposal(status, lhs, rhs):
    if status == "delta_gt_10pct" and lhs and rhs:
        fields = []
        if lhs[0] != rhs[0]:
            fields.append(f"шанс {cell(rhs[0])}%")
        if lhs[1:3] != rhs[1:3] and None not in rhs[1:3]:
            fields.append(f"количество {rhs[1]}–{rhs[2]}")
        detail = ", ".join(fields) or "распределение количества"
        return f"Кандидат по aCis: {detail}; не переносить до проверки источника и групп."
    if status == "invalid_amount" and rhs and None not in rhs[1:3]:
        return f"Отдельно подтвердить диапазон {rhs[1]}–{rhs[2]} по aCis; не переставлять min/max автоматически."
    return PROPOSALS[status]


def refs(base, npc, entries):
    url = f"{base}{npc['src']}"
    if not entries:
        return f"{url}#L{npc['line']}-L{npc['end']}"
    if "gitlab.com" in url:
        return ";".join(f"{url}#L{line}-{item}" if line != item else f"{url}#L{line}"
                        for line,item,*_ in entries)
    return ";".join(f"{url}#L{line}-L{item}" if line != item else f"{url}#L{line}"
                    for line,item,*_ in entries)


def spawn_map(root):
    paths = {}
    for path in sorted((root/MOBIUS_DATA/"spawns").rglob("*.xml")):
        def start(tag, attrs, line):
            if tag == "npc" and attrs.get("id", "").isdigit():
                ident = int(attrs["id"])
                if ident in COMMON:
                    paths.setdefault(ident, (path.relative_to(root).as_posix(), line))
        xml(path, start)
    return paths


def output_csv(path, rows):
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=tuple(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def run(mobius, acis, out):
    audit.verify_acis(acis)
    sha = audit.git(mobius, "rev-parse", "HEAD")
    if audit.git(mobius, "status", "--porcelain", "--untracked-files=all", "--", audit.MOBIUS_NPCS.as_posix(), (MOBIUS_DATA/"spawns").as_posix()):
        raise ValueError("use a clean Mobius NPC and spawn checkout")
    ml, _ = audit.read_npcs(mobius/audit.MOBIUS_NPCS, "mobius")
    al, _ = audit.read_npcs(acis/audit.ACIS_NPCS, "acis")
    main_rows, _ = audit.compare({i:ml[i] for i in IDS}, {i:al[i] for i in IDS})
    main_rows = {(r["npc_id"], r["kind"], r["item_id"]):r["status"] for r in main_rows}
    raw_m = source_data(mobius,audit.MOBIUS_NPCS,True)
    raw_a = source_data(acis,audit.ACIS_NPCS,False)
    spawns = spawn_map(mobius)
    mob_link = f"{MOB_LINK}{sha}/"
    rows, coverage, checked = [], [], 0
    for i in COMMON+RAIDS+EPICS:
        m, a = raw_m[i], raw_a[i]
        mi, mp = point_map(m,True)
        ai, ap = point_map(a,False)
        if set(mp) != set(ml[i].items) or set(ap) != set(al[i].items):
            raise ValueError(f"presence differs from G3 for NPC {i}")
        for values, g3 in ((mp, ml[i]), (ap, al[i])):
            for key, vv in values.items():
                profile = g3.items[key]
                if not all(close(getattr(profile, n),v) for n,v in zip(audit.METRICS,vv)):
                    raise ValueError(f"math differs from G3 for NPC {i}/{key}: {vv} vs {profile}")
        kind = audit.boss_class(i,ml[i],al[i])
        if kind != ("common" if i in COMMON else "raid" if i in RAIDS else "epic"):
            raise ValueError(f"sample classification changed for NPC {i}: {kind}")
        count = len(rows)
        for channel,key in sorted(mp.keys() | ap.keys()):
            k = (channel,key)
            checked += 1
            lhs,rhs = mp.get(k),ap.get(k)
            prior = main_rows.get((i,channel,key))
            if prior is not None:
                status = prior
            elif lhs != rhs:
                status = "amount_unavailable" if any(x is None for x in (*lhs,*rhs)) else "delta_le_10pct"
            else:
                continue
            changes = ";".join(name for n,name in enumerate(audit.METRICS) if lhs and rhs and lhs[n]!=rhs[n])
            def raw(e):
                return ";".join(f"gate={g}% weight={w}% min={lo} max={hi}" for _,_,g,w,lo,hi in e)
            vals = {f"{side}_{metric}":cell(v[n]) if v else "" for n,metric in enumerate(audit.METRICS)
                    for side,v in (("l2dex",lhs),("acis",rhs))}
            rows.append(dict(npc_id=i,npc_name=m["name"],level=m["level"],family=kind,channel=channel,item_id=key,
                             difference=status,fields=changes,**vals,l2dex_raw=raw(mi.get(k,[])),acis_raw=raw(ai.get(k,[])),
                             l2dex_source=refs(mob_link,m,mi.get(k,[])),
                             acis_source=refs(ACIS_LINK,a,ai.get(k,[])),proposal=proposal(status, lhs, rhs)))
        if i in spawns:
            path,line = spawns[i]
            zone, spawn_source = Path(path).stem, f"{mob_link}{path}#L{line}"
        else:
            zone, spawn_source = "", ""
        coverage.append(dict(npc_id=i,npc_name=m["name"],level=m["level"],family=kind,zone_example=zone,
                             spawn_source=spawn_source,differences=len(rows)-count))
    if not set(COMMON).issubset(spawns):
        raise ValueError(f"missing sampled spawn IDs: {sorted(set(COMMON)-spawns.keys())}")
    out.mkdir(parents=True,exist_ok=True)
    output_csv(out/"differences.csv", rows)
    output_csv(out/"coverage.csv", coverage)
    msg=(f"main={sha}\naCis={audit.ACIS_SHA}\n"
         f"NPCs: {dict(Counter(r['family'] for r in coverage))}; "
         f"ordinary spawn files: {len({r['zone_example'] for r in coverage if r['zone_example']})}\n"
         f"NPC/channel/item keys verified from XML: {checked}; difference rows: {len(rows)}\n"
         f"NPCs with differences: {sum(bool(r['differences']) for r in coverage)}\n"
         f"Types: {dict(sorted(Counter(r['difference'] for r in rows).items()))}\n"
         f"By family: {dict(sorted(Counter(r['family'] for r in rows).items()))}\n"
         f"By channel: {dict(sorted(Counter(r['channel'] for r in rows).items()))}\n")
    (out/"summary.txt").write_text(msg,encoding="utf-8")
    print(msg,end="")


if __name__ == "__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("mobius","acis","out"):
        p.add_argument(f"--{name}", type=Path, required=True)
    args=p.parse_args()
    run(args.mobius,args.acis,args.out)
