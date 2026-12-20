#!/usr/bin/env python3
"""Summarize live evidence without treating missing casts as confirmed behavior."""
from collections import defaultdict, Counter
import json
import re
import sys

TOKENS = re.compile(r"(\w+)=([^\s]*)")
cases = defaultdict(list)
broken = False
finished = False
current = None
build = {}
terminals = {}
stage_seq = defaultdict(list)
stage_objects = defaultdict(list)
for line in sys.stdin:
    if line.startswith("NAT_BUILD "):
        build = dict(TOKENS.findall(line))
    if not line.startswith("NAT "):
        continue
    fields = dict(TOKENS.findall(line))
    if "begin" in fields:
        current = fields["begin"]
        cases[current]
    if fields.get("terminal") and fields.get("window"):
        terminals[fields["window"]] = fields
    if "stage" in fields and current:
        stage_seq[current].append(int(fields["stage"]))
        stage_objects[current].append(int(fields["obj"]))
    if fields.get("window") and fields.get("event"):
        cases[fields["window"]].append(fields)
    if "invalid" in fields:
        broken = True
    if line.rstrip() == "NAT DONE":
        finished = True

out = {}
for key, rows in sorted(cases.items()):
    origin, mode, _ = key.split("_")
    subject = 21264 if origin == "21261" else int(origin)
    all_rows = rows
    terminal = terminals.get(key, {})
    stage_think = Counter(r["npc"] for r in all_rows if r["event"] == "THINK"
                          and r["region"] == r["neighbors"] == "true" and r["skillsDisabled"] == "false")
    rows = [r for r in rows if int(r["npc"]) == subject]
    thoughts = [r for r in rows if r["event"] == "THINK"]
    qualified = [r for r in thoughts if r["region"] == r["neighbors"] == "true" and r["skillsDisabled"] == "false"]
    if mode == "far":
        qualified = [r for r in qualified if r["near"] == "0" and float(r["dist"]) > 1000 and r["phase"] == "ACTIVE"]
    else:
        qualified = [r for r in qualified if r["near"] != "0" and r["los"] == "true"]
    eligible = {r["obj"] for r in qualified}
    eligible_rows = [r for r in rows if r["obj"] in eligible]
    hit_rows = [r for r in eligible_rows if r["event"] == "HIT" and r["target"] == terminal.get("actor")]
    hits = Counter("physical" if r["skill"] == "0" else "magic" for r in hit_rows)
    matching_hits = [r for r in all_rows if r["event"] == "HIT" and r["target"] == terminal.get("actor")
                     and ("physical" if r["skill"] == "0" else "magic") == mode]
    # Pre-transform damage demonstrates normal input, never a hit on the final form.
    need_hit = mode in {"physical", "magic"}
    poly_valid = origin != "21261" or stage_seq[key] == [21261, 21262, 21263, 21264]
    first_hit = min((int(r["ms"]) for r in matching_hits), default=None)
    casts = Counter((r["skill"], r["display"]) for r in eligible_rows
                    if r["event"] == "CAST_BROADCAST" and r["skill"] in {"4089", "4090", "4091", "4092"}
                    and r["target"] == r["obj"]
                    and (not need_hit or first_hit is not None and int(r["ms"]) >= first_hit)
                    and ((mode == "far" and r["near"] == "0" and float(r["dist"]) > 1000)
                         or (mode != "far" and r["near"] != "0" and r["los"] == "true")))
    if not terminal or not eligible or not poly_valid or (need_hit and not matching_hits) or (mode in {"far", "near"} and hits):
        state = "INCONCLUSIVE_CONTROL"
    elif casts:
        state = "OBSERVED_NATURAL_CAST"
    elif terminal.get("terminal") != "elapsed":
        state = "INCONCLUSIVE_SHORT_WINDOW"
    else:
        state = "NOT_OBSERVED_IN_THIS_WINDOW"
    out[key] = {"status": state, "terminal": terminal.get("terminal", "missing"),
                "planned_ms": int(terminal.get("planned_ms", 0)), "duration_ms": int(terminal.get("duration_ms", 0)),
                "qualified_thinks": len(qualified), "phases": dict(Counter(r["phase"] for r in qualified)),
                "confirmed_input_hits": len(matching_hits), "first_confirmed_hit_ms": first_hit,
                "native_hits_on_subject": dict(hits), "qualified_thinks_by_stage": dict(stage_think), "native_stage_sequence": stage_seq[key], "native_stage_objects": stage_objects[key],
                "native_transform_proven": origin == "21261" and poly_valid and len(set(stage_objects[key])) == 4 and len(matching_hits) > 0,
                "broadcasts": {"/".join(pair): n for pair, n in casts.items()},
                "last_sample_ms": max((int(r["ms"]) for r in rows), default=0)}
scope = "geodata_observation" if build.get("geodata") == "required" and re.fullmatch(r"[a-f0-9]{64}", build.get("geodata_sha256", "")) else "no_release_claim"
json.dump({"scope": scope, "build": build, "program_finished": finished, "observer_errors": broken, "windows": out}, sys.stdout,
          ensure_ascii=False, indent=2)
print()
sys.exit(0 if finished and not broken and out and set(out) == set(terminals) else 2)
