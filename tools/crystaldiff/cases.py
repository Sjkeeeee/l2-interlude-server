#!/usr/bin/env python3
"""Crystallization test cases for CrystalBot: per grade 2 weapons, 2 body armors, 1 necklace at enchant 0/3/4/7 with the right skill level,
plus skill-level refusals. Expected crystals = aCis 409 crystal_count and the L2J Interlude enchant formula (bonus armor D11 C6 B11 A19 S25,
weapon D90 C45 B67 A144 S250; +1..+3: bonus*enchant, above: bonus*(3e-6) armor/accessory, bonus*(2e-3) weapon).
usage: cases.py MOBIUS_ITEMS_DIR ACIS_ITEMS_DIR > cases.tsv"""
import glob, re, sys
BA = {'D': 11, 'C': 6, 'B': 11, 'A': 19, 'S': 25}; BW = {'D': 90, 'C': 45, 'B': 67, 'A': 144, 'S': 250}; LV = {'D': 1, 'C': 2, 'B': 3, 'A': 4, 'S': 5}
def load(d):
    out = {}
    for f in sorted(glob.glob(d + '/*.xml')):
        for m in re.finditer(r'<item id="(\d+)" (?:type|name)="([^"]*)" (?:type|name)="([^"]*)"[^>]*>(.*?)</item>', open(f, encoding='utf-8').read(), re.S):
            b = m[4]; g = lambda k: (re.search(r'<set name="%s" val="([^"]*)"' % k, b) or [None, None])[1]
            typ = m[2] if m[2] in ('Weapon', 'Armor', 'EtcItem') else m[3]; name = m[3] if typ == m[2] else m[2]
            out[int(m[1])] = dict(type=typ, name=name, grade=g('crystal_type'), count=int(g('crystal_count') or 0), part=g('bodypart'), quest=g('is_questitem'),
                                  trade=g('is_tradable'), hero='hero' in (g('icon') or ''), sa=' - ' in name or 'Shadow' in name or 'Sealed' in name)
    return out
M, A = load(sys.argv[1]), load(sys.argv[2])
def expect(it, g, e, c):
    if e <= 0: return c
    if it == 'weapon': return c + BW[g] * (e if e <= 3 else 2 * e - 3)
    return c + BA[g] * (e if e <= 3 else 3 * e - 6)
rows = []
for g in 'DCBAS':
    pick = {'weapon': [], 'armor': [], 'accessory': []}
    for i in sorted(M):
        m = M[i]
        if m['grade'] != g or m['count'] <= 0 or i not in A or A[i]['count'] != m['count'] or m['hero'] or m['sa'] or m['trade'] == 'false': continue
        if m['type'] == 'Weapon' and m['part'] in ('rhand', 'lrhand') and len(pick['weapon']) < 2: pick['weapon'].append((i, 'setew'))
        elif m['type'] == 'Armor' and m['part'] in ('chest', 'fullarmor') and len(pick['armor']) < 2: pick['armor'].append((i, 'setec'))
        elif m['type'] == 'Armor' and m['part'] == 'neck' and len(pick['accessory']) < 1: pick['accessory'].append((i, 'seten'))
    for kind, l in pick.items():
        for n, (i, cmd) in enumerate(l):
            for e in ((0, 3, 4, 7) if n == 0 else (0, 5)):
                rows.append((i, M[i]['name'], g, kind, cmd, A[i]['count'], e, LV[g], expect(kind, g, e, A[i]['count'])))
    if g != 'D' and pick['weapon']:
        i = pick['weapon'][0][0]; rows.append((i, M[i]['name'], g, 'weapon', 'setew', A[i]['count'], 0, LV[g] - 1, 'refuse'))
for r in rows: print('\t'.join(map(str, r)))
