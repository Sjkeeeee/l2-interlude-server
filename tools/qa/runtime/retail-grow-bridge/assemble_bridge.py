#!/usr/bin/env python3
"""Assemble an opt-in TEST copy from the existing natural runner. No remote action."""
import sys
from pathlib import Path
import shutil

natural, out = map(lambda x: Path(x).resolve(),sys.argv[1:])
here = Path(__file__).resolve().parent
if out.exists():
    raise SystemExit("use a new empty QA output directory")
out.mkdir(parents=True)
for p in ("RetailGrowNatural.java","RetailGrowTrace.java","prepare_overlay.py",
          "retail-grow-natural.sh","summarize.py"):
    shutil.copyfile(natural / p, out / p)
shutil.copyfile(here / "RetailGrowBridge.java", out / "RetailGrowBridge.java")

def edit(name, replacements):
    p=out / name
    s=p.read_text()
    for before, after in replacements:
        if s.count(before)!=1:
            raise SystemExit((name,"unexpected baseline anchor",before,s.count(before)))
        s=s.replace(before,after)
    p.write_text(s)

edit("RetailGrowTrace.java",[
    ("try {\n            var region =", "try {\n            RetailGrowBridge.onTrace(event, a, w.name(), skill, target);\n            var region ="),
])
edit("RetailGrowNatural.java",[
    ("import org.l2jmobius.gameserver.ai.RetailGrowTrace;", "import org.l2jmobius.gameserver.ai.RetailGrowTrace;\nimport org.l2jmobius.gameserver.ai.RetailGrowBridge;"),
    ("while (System.nanoTime() < end)", "while (System.nanoTime() < RetailGrowBridge.extend(mob, end))"),
    ('RetailGrowTrace.record("SAMPLE", mob, 0, 0, 0);','RetailGrowTrace.record("SAMPLE", mob, 0, 0, 0);\n            if (RetailGrowBridge.done(mob)) return "bridge_evidence_closed";'),
    ("for (String mode : id == 21261 ?", 'for (String mode : RetailGrowBridge.ENABLED ? new String[]{"far"} : id == 21261 ?'),
    ("reason = observe(mob, mode, id == 21261);", 'reason = RetailGrowBridge.checkPool(mob,name) ? observe(mob, mode, id == 21261) : "bridge_pool_mismatch";'),
    ("RetailGrowTrace.window = null;", "RetailGrowBridge.finish(mob);\n                        RetailGrowTrace.window = null;"),
])
with (out / "prepare_overlay.py").open("a") as f:
    f.write('''
# Observe the scheduler's actual deadline for the exact attached BuffInfo.
expiry = "ThreadPool.execute(() -> effected.getEffectList().remove(SkillFinishType.NORMAL, info));"
diagnostic = "org.l2jmobius.gameserver.ai.RetailGrowBridge.timer(info, effected.getObjectId(), info.getSkill().getId());"
write(base / "mechanics/skill/BuffFinishTask.java", [(expiry, diagnostic+"\\n\\t\\t\\t\\t\\t"+expiry, 1)])
''')
edit("retail-grow-natural.sh",[
    ('cohort=${NAT_COHORT:-20554,22009,21261}', 'cohort=${NAT_COHORT:-21009,20552}\n[[ "$cohort" == 21009 || "$cohort" == 21009,20552 ]] || { echo "Bridge cohort must start with 21009; 20552 optional" >&2; exit 2; }'),
    ('"$script_dir/RetailGrowTrace.java" "$script_dir/RetailGrowNatural.java"', '"$script_dir/RetailGrowTrace.java" "$script_dir/RetailGrowNatural.java" "$script_dir/RetailGrowBridge.java"'),
    ('runtime_limit=$(( windows * 10#$seconds + 240 ))','runtime_limit=$(( ${#ids[@]} * 10#$seconds + 615 + 240 ))'),
    ('-Dretail.grow.isolated=true -Dretail.grow.geo=', '-Dretail.grow.isolated=true -Dretail.grow.bridge=true -Dretail.grow.geo='),
    ("grep '^NAT '", "grep -E '^NAT(_BRIDGE)? '"),
    ('python3 "$script_dir/summarize.py" < "$report" > "$report.json" || outcome=1', '''python3 "$script_dir/summarize.py" < "$report" > "$report.json" || outcome=1
if grep -Eq '^NAT_BRIDGE event=(pool_mismatch|attach_mismatch) ' "$report"; then outcome=1; fi'''),
])
