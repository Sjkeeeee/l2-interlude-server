"""Summarize observation windows, without equating a missed random event with a gameplay defect."""
import json
import sys
from collections import defaultdict

rows = defaultdict(list)
terminals = set()
evidence = {"cooldown_ms": None, "build": {}, "finished": False, "observer_errors": []}
for line in sys.stdin:
    prefix, _, values = line.strip().partition(" ")
    attrs = dict(field.split("=", 1) for field in values.split() if "=" in field)
    if prefix == "NAT_BUILD":
        evidence["build"] = attrs
    if prefix != "NAT":
        continue
    if values == "DONE":
        evidence["finished"] = True
    if "invalid" in attrs:
        evidence["observer_errors"].append(attrs)
    if "cooldown_ms" in attrs:
        evidence["cooldown_ms"] = int(attrs["cooldown_ms"])
    if attrs.get("terminal") == "idle_window_completed":
        terminals.add(attrs["window"])
    if "event" in attrs:
        rows[attrs["window"], int(attrs["npc"]), int(attrs["obj"])].append(attrs)

def vec(row):
    return tuple(int(row[k]) for k in ("x", "y", "z"))

report = []
ids = defaultdict(set)
for (phase, npc, obj), trace in sorted(rows.items()):
    sample = sorted((r for r in trace if r["event"] == "SAMPLE"), key=lambda r: int(r["ms"]))
    raw_active = [r for r in trace if r["event"] == "THINK" and r["phase"] == "ACTIVE"]
    good_active = [
        r for r in raw_active if r["near"] == "0" and r["targetPlayer"] == "false"
        and r["region"] == r["neighbors"] == "true"
    ]
    clean = bool(sample) and all(r["near"] == "0" and r["targetPlayer"] == "false" for r in trace)
    cast = sum(r["event"] == "CAST_BROADCAST" for r in trace)
    moving_steps = 0
    stationary_heading = 0
    pauses = 0
    stopped = None
    moved = False
    for a, b in zip(sample, sample[1:]):
        if vec(a)[:2] != vec(b)[:2] and "true" in (a["moving"],b["moving"]):
            moving_steps += 1
            moved = True
        still = vec(a) == vec(b) and a["moving"] == b["moving"] == "false"
        if still:
            stationary_heading += a["heading"] != b["heading"]
            if moved and stopped is None:
                stopped = int(a["ms"])
            if stopped is not None and int(b["ms"]) - stopped >= 1000:
                pauses += 1
                stopped = None
                moved = False
        else:
            stopped = None
    if phase == "far_idle":
        controls = clean and len(good_active) >= 60 and len(good_active) == len(raw_active) and all(
            r["region"] == r["neighbors"] == "true" for r in sample
        )
    else:
        controls = clean and not raw_active and not cast and not any(r["event"] == "THINK" for r in trace) and all(
            r["region"] == r["neighbors"] == "false" and r["empty"] == "true"
            and r["moving"] == "false" and vec(r) == vec(sample[0]) for r in sample
        )
    ids[npc].add(obj)
    report.append({"phase": phase, "npc": npc, "obj": obj, "samples": len(sample),
        "controls_pass": controls, "active_thinks": len(good_active), "moving_steps": moving_steps,
        "stationary_heading_changes": stationary_heading, "pauses_after_movement_ge_1000ms": pauses,
        "observed_cast_packets": cast, "first_xyz": vec(sample[0]) if sample else None,
        "last_xyz": vec(sample[-1]) if sample else None})
required_phases = {"cold", "far_idle", "cold_restored"}
cohort = int(evidence["build"].get("cohort", "0")) if evidence["build"].get("cohort", "").isdigit() else 0
controls_pass = evidence["finished"] and not evidence["observer_errors"] and len(report) == 3 and (
    terminals == required_phases and cohort in {20552,20553,20554} and set(ids) == {cohort}
    and all(len(o)==1 for o in ids.values())
    and all(row["controls_pass"] for row in report) and evidence["cooldown_ms"] is not None
)
evidence["controls_pass"] = bool(controls_pass)
evidence["observations"] = report
print(json.dumps(evidence, indent=2))
if not evidence["finished"] or evidence["observer_errors"]:
    sys.exit(1)
if not controls_pass:
    sys.exit(2)
