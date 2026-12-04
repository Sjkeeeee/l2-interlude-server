"""Statistics from an L2TestClient script log: one window per 'cast:' step that the server started ([mycast]).
Counts landed hits (sysmsg 35 with damage >= minDmg), criticals (44), lethal messages (1668),
and classifies lethal results by the lowest target HP seen in the window: 1 = full lethal, below half of the max = half kill.
usage: caststats.py log [minDmg]"""
import re, sys
log = open(sys.argv[1]).read().splitlines()
min_dmg = int(sys.argv[2]) if len(sys.argv) > 2 else 100
wins, cur = [], None
for line in log:
    if re.search(r'\[script\] \+\d+s cast:', line):
        cur = {'dmg': [], 'crit': 0, 'lethal': 0, 'hp': [], 'resist': 0, 'started': False}
        wins.append(cur)
        continue
    if cur is None:
        continue
    if re.search(r'\[script\] \+\d+s q:heal', line) or re.search(r'\[script\] \+\d+s q:kill', line):
        cur = None
        continue
    if '[mycast]' in line:
        cur['started'] = True
    m = re.search(r'\[sysmsg\] \+\d+s (\d+)(.*)', line)
    if m:
        mid = int(m.group(1)); rest = m.group(2).split()
        if mid == 35 and rest and int(rest[0]) >= min_dmg: cur['dmg'].append(int(rest[0]))
        elif mid == 44: cur['crit'] += 1
        elif mid == 1668: cur['lethal'] += 1
        elif mid == 139: cur['resist'] += 1
    m = re.search(r'\[hp\] \+\d+s target HP (\d+)', line)
    if m: cur['hp'].append(int(m.group(1)))
skipped = sum(1 for w in wins if not w['started'])
wins = [w for w in wins if w['started']]
maxhp = max([h for w in wins for h in w['hp']] or [1])
n = len(wins)
landed = sum(1 for w in wins if w['dmg'])
crit = sum(1 for w in wins if w['dmg'] and w['crit'])
lethal = sum(1 for w in wins if w['lethal'])
full = sum(1 for w in wins if w['hp'] and min(w['hp']) == 1)
half = sum(1 for w in wins if w['lethal'] and w['hp'] and 1 < min(w['hp']) <= maxhp * 0.55)
dm = [d for w in wins for d in w['dmg']]
print('casts %d (not started, skipped: %d), max HP %d' % (n, skipped, maxhp))
if n:
    print('blow landed %d (%.1f%%), crit among landed %d (%.1f%%)' % (landed, 100 * landed / n, crit, 100 * crit / max(1, landed)))
    print('lethal messages %d (%.1f%%): full (HP 1) %d (%.1f%%), half %d (%.1f%%)' % (lethal, 100 * lethal / n, full, 100 * full / n, half, 100 * half / n))
    if dm:
        nc = [d for w in wins if not w['crit'] for d in w['dmg']]; cc = [d for w in wins if w['crit'] for d in w['dmg']]
        print('damage: non-crit avg %s, crit avg %s' % (round(sum(nc) / len(nc)) if nc else '-', round(sum(cc) / len(cc)) if cc else '-'))
