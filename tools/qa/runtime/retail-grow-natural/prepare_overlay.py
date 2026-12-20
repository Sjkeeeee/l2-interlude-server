#!/usr/bin/env python3
"""Generate observation-only Java sources in an isolated output directory."""
import sys
from pathlib import Path

src, dst = map(lambda arg: Path(arg).resolve(), sys.argv[1:])
if dst == src or src in dst.parents:
    raise SystemExit("output must be outside baseline checkout")
base = Path("org/l2jmobius/gameserver")

def write(path, edits):
    old = (src / path).read_text()
    for before, after, count in edits:
        assert old.count(before) == count, (path, old.count(before), before)
        old = old.replace(before, after)
    target = dst / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(old)

select = "npc.setTarget(npc);\n"
# In these two branches only: BUFF scopes of thinkActive.
file = base / "ai/AttackableAI.java"
needle = "\t\t\t\t" + select
data = (src / file).read_text()
start = data.index("// Minions following leader.")
end = data.index("protected void thinkAttack()", start)
region = data[start:end]
for line in ("\t\t\t\t\tnpc.doCast(sk);", "\t\t\t\tnpc.doCast(sk);"):
    assert line + "\n" in region
region = region.replace("npc.doCast(sk);", "org.l2jmobius.gameserver.ai.RetailGrowTrace.record(\"SELECT_IDLE_BUFF\", npc, sk.getId(), sk.getId(), npc.getObjectId());\n\t\t\t\t\tnpc.doCast(sk);")
assert region.count("SELECT_IDLE_BUFF") == 2
gate = "\t\t\t// Manage AI thinks of a Attackable."
write(file, [(data[start:end], region, 1),
             (gate, '\t\t\tRetailGrowTrace.record("THINK", _actor, 0, 0, 0);\n' + gate, 1)])
cast = "broadcastSkillPacket(new MagicSkillUse(this, target, skill.getDisplayId(), skill.getDisplayLevel(), skillTime, reuseDelay), target);"
entry = "public void doCast(Skill skill)\n\t{"
write(base / "entity/actor/Creature.java", [
    (entry, entry + '\n\t\torg.l2jmobius.gameserver.ai.RetailGrowTrace.record("CAST_REQUEST", this, skill == null ? 0 : skill.getId(), skill == null ? 0 : skill.getDisplayId(), getTarget() == null ? 0 : getTarget().getObjectId());', 1),
    (cast, 'org.l2jmobius.gameserver.ai.RetailGrowTrace.record("CAST_BROADCAST", this, skill.getId(), skill.getDisplayId(), target.getObjectId());\n\t\t\t' + cast, 1)])

hit = "super.reduceCurrentHp(damage, attacker, awake, isDOT, skill);"
write(base / "entity/actor/Attackable.java", [(hit, hit + '\n\t\tif (attacker != null && attacker.isPlayer() && damage > 0) org.l2jmobius.gameserver.ai.RetailGrowTrace.record("HIT", this, skill == null ? 0 : skill.getId(), 0, attacker.getObjectId());', 1)])
