#!/usr/bin/env python3
"""Diffs parsed aCis vs Mobius skills and trees. Usage: diff.py <skills.json> <trees.json> <outdir>
Writes diff.json (all differences) and prints counts. Player skills = skill ids found in any class skill tree of either server."""
import json, os, sys, collections

TARGET_MAP = {'ALLY': 'PARTY_CLAN', 'SUMMON': 'SERVITOR', 'CORPSE_PLAYER': 'PC_BODY', 'CORPSE_ALLY': 'CORPSE_CLAN', 'PARTY_OTHER': 'PARTY_NOTME',
              'UNDEAD': 'ONE', 'AURA_UNDEAD': 'AURA'}
OPERATE_MAP = {'ACTIVE': 'A', 'PASSIVE': 'P', 'TOGGLE': 'T'}
FIELDS = ['power', 'landRate', 'castTime', 'coolTime', 'reuse', 'mpConsume', 'mpInitial', 'hpConsume', 'castRange', 'effectRange', 'radius',
          'abnTime', 'abnType', 'abnLevel', 'magicLevel', 'target', 'operate', 'funcs']


def norm(field, v):
    if v is None:
        return None
    if field == 'target':
        return TARGET_MAP.get(v, v)
    if field == 'operate':
        return OPERATE_MAP.get(v, v)[0] if v else v
    if field == 'abnType':
        return str(v).upper()
    if field == 'funcs':
        # stat functions only; Mobius and aCis name effects differently, so effect names are not compared
        return sorted(x.replace('eff:', '') for x in v)
    return v


def main():
    sk = json.load(open(sys.argv[1]))
    tr = json.load(open(sys.argv[2]))
    a, m = sk['acis'], sk['mobius']
    player = set()
    for side in ('acis', 'mobius'):
        for cid, t in tr[side].items():
            for k in t:
                player.add(int(k.split('-')[0]))
    # owners: which classes learn a skill (for per-class counts)
    owners = collections.defaultdict(set)
    for cid, t in tr['acis'].items():
        for k in t:
            owners[int(k.split('-')[0])].add(tr['acisNames'][cid])
    diffs = []
    only_a = [k for k in a if k not in m]
    only_m = [k for k in m if k not in a]
    for k in a:
        if k not in m:
            continue
        sid, lvl = map(int, k.split('-'))
        ra, rm = a[k], m[k]
        for f in FIELDS:
            va, vm = norm(f, ra.get(f)), norm(f, rm.get(f))
            if f == 'operate' and (va is None or vm is None):
                continue
            if va == vm:
                continue
            # missing on one side with a neutral default
            if f in ('coolTime', 'mpInitial', 'hpConsume', 'mpConsume', 'reuse', 'castTime', 'radius') and (va in (None, 0)) and (vm in (None, 0)):
                continue
            if f == 'castRange' and {va, vm} <= {None, -1, 0}:
                continue
            if f == 'effectRange' and {va, vm} <= {None, -1, 0}:
                continue
            if isinstance(va, (int, float)) and isinstance(vm, (int, float)) and abs(va - vm) < 1e-6:
                continue
            diffs.append({'id': sid, 'lvl': lvl, 'name': ra.get('name'), 'field': f, 'acis': va, 'mobius': vm, 'player': sid in player, 'skillType': ra.get('skillType')})
    tdiffs = []
    for cid in sorted(set(tr['acis']) | set(tr['mobius']), key=int):
        ta, tm = tr['acis'].get(cid, {}), tr['mobius'].get(cid, {})
        cname = tr['acisNames'].get(cid) or tr['mobiusNames'].get(cid)
        for k in sorted(set(ta) | set(tm), key=lambda x: tuple(map(int, x.split('-')))):
            ea, em = ta.get(k), tm.get(k)
            if ea is None or em is None:
                tdiffs.append({'class': cname, 'classId': int(cid), 'skill': k, 'kind': 'only_acis' if em is None else 'only_mobius', 'acis': ea, 'mobius': em})
                continue
            for f in ('minLvl', 'sp', 'auto'):
                if f == 'auto':
                    if bool(ea['auto']) != bool(em['auto'] or em['sp'] == 0):
                        tdiffs.append({'class': cname, 'classId': int(cid), 'skill': k, 'kind': 'auto', 'acis': ea['auto'], 'mobius': em['auto']})
                elif ea[f] != em[f]:
                    tdiffs.append({'class': cname, 'classId': int(cid), 'skill': k, 'kind': f, 'acis': ea[f], 'mobius': em[f]})
    ediffs = []
    ae, me = tr['acisEnchant'], tr['mobiusEnchant']
    for k in sorted(set(ae) | set(me), key=lambda x: tuple(map(int, x.split('-')))):
        ea, em = ae.get(k), me.get(k)
        if ea is None or em is None:
            ediffs.append({'key': k, 'kind': 'only_acis' if em is None else 'only_mobius'})
            continue
        for f in ('sp', 'exp', 'rates'):
            if ea[f] != em[f]:
                ediffs.append({'key': k, 'kind': f, 'acis': ea[f], 'mobius': em[f]})
    out = {'skillDiffs': diffs, 'onlyAcis': only_a, 'onlyMobius': only_m, 'treeDiffs': tdiffs, 'enchantDiffs': ediffs,
           'owners': {k: sorted(v) for k, v in owners.items()}, 'playerSkills': sorted(player)}
    json.dump(out, open(os.path.join(sys.argv[3], 'diff.json'), 'w'), ensure_ascii=False)
    c = collections.Counter((d['field'], d['player']) for d in diffs)
    print('skill level records: aCis', len(a), 'Mobius', len(m), 'only aCis', len(only_a), 'only Mobius', len(only_m))
    print('differences by field (player / other):')
    for f in FIELDS:
        print('  %-12s %6d / %6d' % (f, c[(f, True)], c[(f, False)]))
    print('distinct player skills with any diff:', len({d['id'] for d in diffs if d['player']}))
    print('tree diffs:', collections.Counter(d['kind'] for d in tdiffs))
    print('enchant diffs:', collections.Counter(d['kind'] for d in ediffs))


main()
