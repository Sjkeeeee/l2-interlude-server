#!/usr/bin/env python3
"""Check all ten unique native QA observations; not a world-load benchmark."""
import json
from pathlib import Path
import re
from statistics import median
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
kv = re.compile(r"(\w+)=([^\s]+)")
expected = {("corner", a) for a in ("player", "npc")}
expected |= {("blocker", a, k, l) for a in ("player", "npc")
             for k in ("door", "fence") for l in ("false", "true")}
cases, duplicate, errors, cpu, done = {}, [], [], [], []
for line in lines:
    f = dict(kv.findall(line))
    if line.startswith("MOVE115 corner "):
        key = ("corner", f.get("actor"))
        okay = (f.get("routed") == f.get("reached") == "true" and
                f.get("unsafe_step") == "false" and int(f.get("sampled_steps", "0")) >= 4)
    elif line.startswith("MOVE115 blocker "):
        key = ("blocker", f.get("actor"), f.get("type"), f.get("late"))
        okay = f.get("crossed_segment") == "false" and f.get("before_plane") == "true"
    else:
        if line.startswith("MOVE115 FAIL "):
            errors.append(line)
        if line.startswith("MOVE115 DONE "):
            done.append(f)
        if line.startswith("MOVE115 cpu bench=") and f.get("queries") == "500":
            cpu.append(int(f["cpu_ns"]))
        continue
    if key in cases:
        duplicate.append(key)
    cases[key] = okay

missing = sorted(expected - cases.keys())
unexpected = sorted(cases.keys() - expected, key=str)
passed = (not missing and not unexpected and not duplicate and not errors
          and len(done) == 1 and done[0].get("mode") == "ci" and
          done[0].get("failures") == "0" and all(cases.values()) and len(cpu) == 5)
report = {"passed": passed, "expected": len(expected), "verified": sum(cases.values()),
          "cases": [{"key": k, "passed": v} for k, v in cases.items()],
          "missing": missing, "unexpected": unexpected, "duplicate": duplicate,
          "fixture_errors": errors, "fixture_terminal": done,
          "pathfinder_thread_cpu": {"queries_per_batch": 500, "batch_cpu_ns": cpu,
                                    "median_batch_cpu_ns": median(cpu) if cpu else None,
                                    "informational_not_capacity_evidence": True}}
print(json.dumps(report, indent=2))
sys.exit(0 if passed else 1)
