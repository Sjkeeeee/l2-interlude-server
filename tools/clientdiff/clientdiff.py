#!/usr/bin/env python3
"""Compare Mobius Interlude data with decrypted Interlude client dumps (skillgrp, weapongrp, armorgrp, etcitemgrp, itemname-e, npcname-e).

usage: clientdiff.py <client dat dir> <mobius dist/game/data/stats> <skills.json from skilldiff/parse.py> <out dir>
Writes clientdiff.json (list of differences) and clientdiff-summary.txt (counts per category and field).
"""
import collections, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from load import read_dump, strip, num, mobius_items, mobius_npcs

cd, md, skj, out = sys.argv[1:5]
WT = {'1': 'SWORD', '2': 'BLUNT', '3': 'DAGGER', '4': 'POLE', '5': 'DUALFIST', '6': 'BOW', '7': 'ETC', '8': 'DUAL', '10': 'FISHINGROD'}
CT = {'0': None, '1': 'D', '2': 'C', '3': 'B', '4': 'A', '5': 'S'}
AT = {'0': None, '1': 'LIGHT', '2': 'HEAVY', '3': 'MAGIC'}
diffs = []


def add(cat, id_, field, client, mobius, **kw):
    d = {'cat': cat, 'id': id_, 'field': field, 'client': client, 'mobius': mobius}
    d.update(kw)
    diffs.append(d)


def same(a, b):
    if a is None and b is None:
        return True
    try:
        return abs(float(a) - float(b)) < 1e-6
    except (TypeError, ValueError):
        return str(a) == str(b)


# ---------- skills ----------
sk = json.load(open(skj))['mobius']
names = {}
for r in read_dump(os.path.join(cd, 'skillname-e.txt')):
    names[(int(r['id']), int(r['level']))] = strip(r['name'])
cl = {}
for r in read_dump(os.path.join(cd, 'skillgrp.txt')):
    cl[(int(r['skill_id']), int(r['skill_level']))] = r
mob_keys = {(int(k.split('-')[0]), int(k.split('-')[1])) for k in sk}
cl_ids = {i for i, _ in cl}
mob_ids = {i for i, _ in mob_keys}
for i in sorted(cl_ids - mob_ids):
    add('skill', i, 'missing_skill', names.get((i, 1)) or '?', None, levels=len([1 for (a, b) in cl if a == i]))
for i in sorted(mob_ids - cl_ids):
    add('skill', i, 'extra_skill', None, sk['%d-1' % i]['name'] if '%d-1' % i in sk else '?')
for i in sorted(cl_ids & mob_ids):
    cls = sorted(l for (a, l) in cl if a == i)
    mls = sorted(l for (a, l) in mob_keys if a == i)
    for l in sorted(set(cls) - set(mls)):
        add('skill', i, 'missing_level', l, None, name=names.get((i, l)))
    for l in sorted(set(mls) - set(cls)):
        add('skill', i, 'extra_level', None, l, name=sk['%d-%d' % (i, l)]['name'])
    for l in sorted(set(cls) & set(mls)):
        c, m = cl[(i, l)], sk['%d-%d' % (i, l)]
        nm = m.get('name')
        op = m.get('operate') or ''
        passive = op.startswith('P')
        if passive:
            continue
        cmp = []
        # client mp_consume is the total (initial + consume); toggles show the activation cost
        mtot = (m.get('mpConsume') or 0) + (m.get('mpInitial') or 0)
        cmp.append(('mp', num(c['mp_consume']), mtot))
        ccr = num(c['cast_range'])
        mcr = m.get('castRange')
        cmp.append(('castRange', ccr, mcr if mcr is not None else -1))
        cht = round(float(c['hit_time']) * 1000)
        cmp.append(('hitTime', cht, m.get('castTime') or 0))
        cmp.append(('hpConsume', num(c['hp_consume']), m.get('hpConsume') or 0))
        for f, a, b in cmp:
            if not same(a, b):
                add('skill', i, f, a, b, lvl=l, name=nm, operate=op, toggle=op.startswith('T'))
# ---------- items ----------
mi = mobius_items(os.path.join(md, 'items'))
inames = {int(r['id']): r for r in read_dump(os.path.join(cd, 'itemname-e.txt'))}
grp = {}
for f, kind in (('weapongrp', 'Weapon'), ('armorgrp', 'Armor'), ('etcitemgrp', 'EtcItem')):
    for r in read_dump(os.path.join(cd, f + '.txt')):
        grp[int(r['id'])] = (kind, r)
for i in sorted(set(inames) - set(mi)):
    add('item', i, 'missing_item', strip(inames[i]['name']), None)
for i in sorted(set(mi) - set(inames)):
    add('item', i, 'extra_item', None, mi[i]['name'])
for i in sorted(set(inames) & set(mi)):
    m = mi[i]
    n = inames[i]
    cn = strip(n['name'])
    if cn != (m['name'] or ''):
        add('item', i, 'name', cn, m['name'])
    ca = strip(n['add_name'])
    if ca and ca != (m.get('additionalName') or ''):
        add('item', i, 'additionalName', ca, m.get('additionalName'))
    if i not in grp:
        continue
    kind, r = grp[i]
    if kind != m['type']:
        add('item', i, 'type', kind, m['type'], name=cn)
        continue
    cmp = [('weight', num(r['weight']), num(m.get('weight', 0)))]
    if kind == 'Weapon':
        wt = WT.get(r['weapon_type'])
        cmp += [('crystal_type', CT.get(r['crystal_type']), (m.get('crystal_type') or '').upper() or None),
                ('soulshots', num(r['SS_count']), num(m.get('soulshots', 0))),
                ('spiritshots', num(r['SPS_count']), num(m.get('spiritshots', 0))),
                ('pAtk', num(r['patt']), num(m.get('stat:pAtk', 0))),
                ('mAtk', num(r['matt']), num(m.get('stat:mAtk', 0))),
                ('critRate', num(r['critical']), num(m.get('stat:critRate', 0))),
                ('pAtkSpd', num(r['speed']), num(m.get('stat:pAtkSpd', 0))),
                ('randomDamage', num(r['random_damage']), num(m.get('stat:randomDamage', 0))),
                ('mpConsume', num(r['mp_consume']), num(m.get('mp_consume', 0))),
                ('shieldDef', num(r['shield_pdef']), num(m.get('stat:sDef', 0))),
                ('shieldRate', num(r['shield_rate']), num(m.get('stat:rShld', 0))),
                ('accuracy', num(r['hit_mod']), num(m.get('stat:accCombat', 0))),
                ('evasion', num(r['avoid_mod']), num(m.get('stat:rEvas', 0)))]
        if wt:
            cmp.append(('weapon_type', wt, m.get('weapon_type')))
    elif kind == 'Armor':
        cmp += [('crystal_type', CT.get(r['crystal_type']), (m.get('crystal_type') or '').upper() or None),
                ('armor_type', AT.get(r['armor_type']), m.get('armor_type') if m.get('armor_type') not in ('NONE',) else None),
                ('pDef', num(r['pdef']), num(m.get('stat:pDef', 0))),
                ('mDef', num(r['mdef']), num(m.get('stat:mDef', 0))),
                ('maxMp', num(r['mpbonus']), num(m.get('stat:maxMp', 0))),
                ('evasion', num(r['avoid_mod']), num(m.get('stat:rEvas', 0)))]
    else:
        cmp += [('crystal_type', CT.get(r['grade']), (m.get('crystal_type') or '').upper() or None)]
    for f, a, b in cmp:
        if not same(a, b):
            add('item', i, f, a, b, name=cn, kind=kind)
# ---------- npcs ----------
mn = mobius_npcs(os.path.join(md, 'npcs'))
nn = {int(r['id']): r for r in read_dump(os.path.join(cd, 'npcname-e.txt'))}
for i in sorted(set(nn) - set(mn)):
    add('npc', i, 'missing_npc', strip(nn[i]['name']), None)
for i in sorted(set(mn) - set(nn)):
    add('npc', i, 'extra_npc', None, mn[i]['name'])
for i in sorted(set(nn) & set(mn)):
    cn, ct = strip(nn[i]['name']), strip(nn[i]['description'])
    if cn != (mn[i]['name'] or ''):
        add('npc', i, 'name', cn, mn[i]['name'])
    if ct != (mn[i]['title'] or ''):
        add('npc', i, 'title', ct, mn[i]['title'], name=cn)

json.dump(diffs, open(os.path.join(out, 'clientdiff.json'), 'w'), indent=0, ensure_ascii=False)
c = collections.Counter((d['cat'], d['field']) for d in diffs)
with open(os.path.join(out, 'clientdiff-summary.txt'), 'w') as f:
    for (cat, fld), n in sorted(c.items()):
        f.write('%s\t%s\t%d\n' % (cat, fld, n))
print(open(os.path.join(out, 'clientdiff-summary.txt')).read())
