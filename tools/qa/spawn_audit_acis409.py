#!/usr/bin/env python3
"""Read-only comparison of L2Dex and aCis rev 409 datapacks."""
import argparse
from collections import Counter, defaultdict
from pathlib import Path
import math
import re
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('mobius', type=Path, help='dist/game/data')
p.add_argument('acis', type=Path, help='aCis_datapack/data/xml')
p.add_argument('--details', action='store_true')
args = p.parse_args()
M, A = args.mobius, args.acis

def xmls(path):
    for f in sorted(path.rglob('*.xml')):
        yield f, ET.parse(f).getroot()

def xyz(el):
    return tuple(int(el.get(k)) for k in ('x', 'y', 'z'))

def template(root):
    return {int(n.get('id')): (n.get('name'), n.get('type') or
            next((s.get('val') for s in n.findall('set') if s.get('name') == 'type'), None),
            int(n.get('level') or next((s.get('val') for s in n.findall('set') if s.get('name') == 'level'), '0')))
            for _, r in xmls(root) for n in r.findall('npc')}

mt, at = template(M/'stats/npcs'), template(A/'npcs')
acount, mcount = Counter(), Counter()
afix, mfix, missing, odd = defaultdict(list), defaultdict(list), [], []
zone_m = defaultdict(set)
afile, mfile = 0, 0
for f, root in xmls(A/'spawnlist'):
    afile += 1
    for maker in root.findall('npcmaker'):
        for n in maker.findall('npc'):
            i = int(n.get('id'))
            acount[i] += int(n.get('total','1'))
            v = n.get('pos','').split(';')
            if len(v) == 4:
                key = (i, *map(int,v[:3]))
                afix[key].append((f.name, n.get('respawn')))
for f, root in xmls(M/'spawns'):
    if root.get('enabled','true') != 'true':
        continue
    mfile += 1
    for s in root.iter('spawn'):
        for t in s.iter('territory'):
            if t.get('minZ') and int(t.get('minZ')) > int(t.get('maxZ')):
                odd.append(('inverted-Z',str(f.relative_to(M)),s.attrib,t.attrib))
        for n in s.iter('npc'):
            i = int(n.get('id'))
            mcount[i] += int(n.get('count','1'))
            zone_m[str(f.relative_to(M))].add(i)
            if i not in mt:
                missing.append((str(f.relative_to(M)),i))
            if all(n.get(k) is not None for k in ('x','y','z')):
                key = (i,*xyz(n))
                mfix[key].append((str(f.relative_to(M)),n.get('respawnDelay')))
                if key[1:] == (0,0,0):
                    odd.append(('zero-xyz',str(f.relative_to(M)),i))
            if n.get('respawnDelay') is not None and int(n.get('respawnDelay')) < 0:
                odd.append(('negative-respawn',str(f.relative_to(M)),i))

print(f'XML spawn files: Mobius active={mfile}; aCis={afile}. NPC entries counted by declared quantity (not active concurrent population): {sum(mcount.values())}/{sum(acount.values())}.')
print(f'Unique NPC IDs M/A/shared: {len(mcount)}/{len(acount)}/{len(mcount.keys() & acount.keys())}. Exact static (ID, X, Y, Z) keys M/A/shared: {len(mfix)}/{len(afix)}/{len(mfix.keys() & afix.keys())}.')
print(f'Mobius: unresolved templates={len(missing)}, suspect structural coordinates/delays={len(odd)}, repeated exact static keys={sum(len(v)>1 for v in mfix.values())}.')
print('Cities (NPC XML): files/IDs', len([k for k in zone_m if 'NPCs.xml' in k]),len(set().union(*(v for k,v in zone_m.items() if 'NPCs.xml' in k))))
print('Catacombs/necropolises:', *(f'{Path(f).stem}:{len(s)}/{len(s & acount.keys())}' for f,s in zone_m.items() if f.startswith('spawns/Catacombs/')))
level_ids = {i for i in mcount if mt.get(i,(None,None,0))[1] in {'Monster','L2Monster'} and 1 <= mt[i][2] <= 78}
print(f'Monsters levels 1–78: unique M {len(level_ids)}, present in A spawnlist {len(level_ids & acount.keys())}.')
for k, ids in zone_m.items():
    if Path(k).stem in {
        'TalkingIslandMonsters', 'DarkElfStarting', 'OrcStarting', 'TurekOrcs',
        'Wasteland', 'ExecutionGrounds', 'CrumaMarshlands', 'EnchantedValley',
        'Cemetery', 'DragonValleyMonsters', 'TowerOfInsolence', 'HotSprings',
        'StakatoNest', 'VarkaSlenosOutpost', 'KetraOrcOutpost', 'ForgeOfGods', 'ImperialTomb',
    }:
        m = ids & level_ids
        if m:
            print('LEVEL_AREA', Path(k).stem, f'{min(mt[i][2] for i in m)}–{max(mt[i][2] for i in m)}', len(m),len(m & acount.keys()))
def secs(value):
    match = re.fullmatch(r'(\d+)(sec|min|hour|day)', value or '')
    if match:
        n, unit = match.groups()
        return int(n) * {'sec':1,'min':60,'hour':3600,'day':86400}[unit]

pairs = [(int(mfix[k][0][1]),secs(afix[k][0][1])) for k in mfix.keys() & afix.keys()
         if k[0] in level_ids and mfix[k][0][1] is not None and secs(afix[k][0][1]) is not None]
print('Comparable same-location monster base respawns M/A:',len(pairs),'; exact',sum(m==a for m,a in pairs))
for ids in ((30332,30256,30293,30289), (31092,31688,35103), tuple(range(31095,31126))):
    print('KEY', [(i, mcount[i], acount[i]) for i in ids if mcount[i] or acount[i]])


ate, mte = defaultdict(list), defaultdict(list)
for npc in ET.parse(A/'teleports.xml').getroot().findall('telPosList'):
    for el in npc.findall('loc'):
        if el.get('type') == 'STANDARD':
            ate[int(npc.get('npcId'))].append((el.get('desc'), xyz(el)))
for _,r in xmls(M/'teleporters/town'):
    for npc in r.findall('npc'):
        for el in npc.findall('./teleport[@type="NORMAL"]/location'):
            mte[int(npc.get('id'))].append((el.get('name'),xyz(el)))
same_id = ate.keys() & mte.keys()
print('Town NORMAL vs STANDARD:', len(mte),len(ate),len(same_id),'; common-NPC routes M/A/exact destinations',sum(len(mte[k]) for k in same_id),sum(len(ate[k]) for k in same_id),sum(len({x for _,x in mte[k]} & {x for _,x in ate[k]}) for k in same_id))
print('L2Dex town gatekeeper IDs lacking static spawn:',[i for i in mte if i not in mcount])
if args.details:
    for label, sequence in [('MISSING',missing),('ODD',odd)]:
        for record in sequence:
            print(label,record)
    for k,v in mfix.items():
        if len(v)>1:
            print('DUP',k, v, 'aCis', afix.get(k), mt.get(k[0]))
    for i, *pos in afix:
        if i not in mcount and at.get(i, ('','',0))[1] in {'Teleporter','Gatekeeper','Folk','Merchant','WarehouseKeeper'}:
            print('FIXED_NPC_ONLY_A', i, pos, at[i])
    for i in sorted(same_id):
        for name, pos in mte[i]:
            closest = min((math.dist(pos, other), label, other) for label,other in ate[i])
            if closest[0] > 600:
                print('ROUTE_DIFF',i,name,pos,closest)
