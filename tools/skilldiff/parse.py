#!/usr/bin/env python3
"""Parses skill XML of aCis 409 and of Mobius CT_0_Interlude into one normalised dict per (skill id, level).

Usage: parse.py <acis skills dir> <mobius skills dir> <out.json>
Levels: 1..N base, 101.. route 1 enchant, 141.. route 2 enchant (both servers use the C6 numbering).
"""
import glob, json, os, re, sys
import xml.etree.ElementTree as ET

DAMAGE_TYPES = {'PDAM', 'MDAM', 'BLOW', 'CHARGEDAM', 'DRAIN', 'FATAL', 'DEATHLINK', 'MANADAM', 'CPDAMPERCENT', 'SIGNET_CASTTIME', 'STEAL_BUFF'}
HEAL_TYPES = {'HEAL', 'HEAL_PERCENT', 'HEAL_STATIC', 'MANAHEAL', 'MANAHEAL_PERCENT', 'MANARECHARGE', 'BALANCE_LIFE', 'CPHOT', 'HOT', 'MPHOT', 'COMBATPOINTHEAL'}
FUNC_OPS = ('add', 'sub', 'mul', 'div', 'set', 'basemul', 'addMul', 'subDiv', 'enchant')


def num(v):
    if v is None:
        return None
    v = str(v).strip()
    try:
        f = float(v)
        return int(f) if f == int(f) else round(f, 4)
    except ValueError:
        return v


def tables_of(skill):
    t = {}
    for tab in skill.findall('table'):
        t[tab.get('name')] = (tab.text or '').split()
    return t


def resolve(v, tables, idx):
    """idx is 1-based into the table."""
    if v is None:
        return None
    v = v.strip()
    if v.startswith('#'):
        arr = tables.get(v)
        if not arr:
            return None
        return num(arr[min(idx, len(arr)) - 1])
    return num(v)


def level_list(levels, e1, e2):
    out = [(l, l, 0) for l in range(1, levels + 1)]
    out += [(100 + i, i, 1) for i in range(1, e1 + 1)]
    out += [(140 + i, i, 2) for i in range(1, e2 + 1)]
    return out


# ---------------------------------------------------------------- aCis
def acis_funcs(node, tables, idx):
    res = []
    if node is None:
        return res
    for f in node:
        if f.tag in FUNC_OPS:
            res.append('%s:%s:%s' % (f.tag.lower(), (f.get('stat') or '').lower(), resolve(f.get('val'), tables, idx)))
    return sorted(res)


def parse_acis(path):
    out = {}
    for fn in sorted(glob.glob(os.path.join(path, '*.xml'))):
        root = ET.parse(fn).getroot()
        for sk in root.iter('skill'):
            sid = int(sk.get('id'))
            levels = int(sk.get('levels'))
            e1 = int(sk.get('enchantLevels1') or 0)
            e2 = int(sk.get('enchantLevels2') or 0)
            tables = tables_of(sk)
            for lvl, idx, route in level_list(levels, e1, e2):
                base_idx = idx if route == 0 else levels
                s = {}
                for st in sk.findall('set'):
                    s[st.get('name')] = resolve(st.get('val'), tables, base_idx)
                if route:
                    for en in sk.findall('enchant%d' % route):
                        s[en.get('name')] = resolve(en.get('val'), tables, idx)
                forn = sk.find('enchant%dfor' % route) if route else None
                if forn is None:
                    forn = sk.find('for')
                fidx = idx if route else base_idx
                effects, funcs, abn = [], [], {}
                if forn is not None:
                    funcs = acis_funcs(forn, tables, fidx)
                    for ef in forn.findall('effect'):
                        effects.append(ef.get('name'))
                        funcs += ['eff:' + x for x in acis_funcs(ef, tables, fidx)]
                        t = resolve(ef.get('time'), tables, fidx)
                        c = resolve(ef.get('count'), tables, fidx) or 1
                        if t is None and ef.get('count') is not None:
                            t = 1
                        if t is not None and not abn:
                            try:
                                abn['abnTime'] = t * c if isinstance(c, int) and c > 1 else t
                            except TypeError:
                                abn['abnTime'] = t
                            abn['abnType'] = (ef.get('stackType') or '').upper() or None
                            abn['abnLevel'] = resolve(ef.get('stackOrder'), tables, fidx)
                stype = (s.get('skillType') or '')
                power = s.get('power')
                rec = {
                    'name': sk.get('name'),
                    'skillType': stype,
                    'operate': s.get('operateType'),
                    'target': s.get('target'),
                    'magicLevel': s.get('magicLvl'),
                    'castTime': s.get('hitTime'),
                    'coolTime': s.get('coolTime'),
                    'reuse': s.get('reuseDelay'),
                    'mpConsume': s.get('mpConsume'),
                    'mpInitial': s.get('mpInitialConsume'),
                    'hpConsume': s.get('hpConsume'),
                    'castRange': s.get('castRange'),
                    'effectRange': s.get('effectRange'),
                    'radius': s.get('skillRadius'),
                    'isMagic': s.get('isMagic'),
                    'isDance': s.get('isDance'),
                    'nextDanceCost': s.get('nextDanceCost'),
                    'effects': sorted(effects),
                    'funcs': sorted(funcs),
                    'baseCritRate': s.get('baseCritRate'),
                    'lethal1': s.get('lethal1'),
                    'lethal2': s.get('lethal2'),
                }
                if stype in DAMAGE_TYPES or stype in HEAL_TYPES:
                    rec['power'] = power
                elif power is not None:
                    rec['landRate'] = power
                if s.get('baseLandRate') is not None:
                    if stype == 'BLOW':
                        rec['blowChance'] = s.get('baseLandRate')
                    else:
                        rec['landRate'] = s.get('baseLandRate')
                rec.update(abn)
                if s.get('abnormalLvl') is not None:
                    rec['abnLevel'] = s.get('abnormalLvl')
                out['%d-%d' % (sid, lvl)] = {k: v for k, v in rec.items() if v not in (None, [], '')}
    return out


# ---------------------------------------------------------------- Mobius
def mob_value(el, tables, idx):
    if el is None:
        return None
    lv = el.findall('value')
    if lv:
        for v in lv:
            if v.get('level') and int(v.get('level')) == idx:
                return num(v.text)
        return None
    return resolve(el.text or '', tables, idx)


def mob_funcs(node, tables, idx):
    res = []
    for f in node:
        if f.tag in FUNC_OPS:
            val = f.get('val')
            if val is None:
                v = f.find('value')
                val = v.text if v is not None else (f.text or '')
            res.append('%s:%s:%s' % (f.tag.lower(), (f.get('stat') or '').lower(), resolve(val, tables, idx)))
    return sorted(res)


SIMPLE = {'operateType': 'operate', 'targetType': 'target', 'magicLevel': 'magicLevel', 'hitTime': 'castTime', 'coolTime': 'coolTime',
          'reuseDelay': 'reuse', 'mpConsume': 'mpConsume', 'mpInitialConsume': 'mpInitial', 'hpConsume': 'hpConsume', 'castRange': 'castRange',
          'effectRange': 'effectRange', 'affectRange': 'radius', 'abnormalTime': 'abnTime', 'abnormalType': 'abnType', 'abnormalLevel': 'abnLevel',
          'activateRate': 'landRate', 'power': 'power', 'isMagic': 'isMagic', 'isDance': 'isDance', 'nextDanceCost': 'nextDanceCost', 'magicType': 'magicType', 'baseCritRate': 'baseCritRate', 'blowChance': 'blowChance'}


def parse_mobius(path):
    out = {}
    for fn in sorted(glob.glob(os.path.join(path, '*.xml'))):
        root = ET.parse(fn).getroot()
        for sk in root.iter('skill'):
            sid = int(sk.get('id'))
            levels = int(sk.get('levels'))
            e1 = 30 if sk.get('enchantGroup1') else 0
            if sk.get('enchantGroup1') and int(sk.get('enchantGroup1')) >= 3:
                e1 = 15
            e2 = 30 if sk.get('enchantGroup2') else 0
            if sk.get('enchantGroup2') and int(sk.get('enchantGroup2')) >= 3:
                e2 = 15
            tables = tables_of(sk)
            for lvl, idx, route in level_list(levels, e1, e2):
                base_idx = idx if route == 0 else levels
                rec = {'name': sk.get('name')}
                for el in sk:
                    if el.tag in SIMPLE:
                        rec[SIMPLE[el.tag]] = mob_value(el, tables, base_idx)
                if route:
                    for en in sk.findall('enchant%d' % route):
                        key = SIMPLE.get(en.get('name'), en.get('name'))
                        rec[key] = resolve(en.text or '', tables, idx)
                effects, funcs = [], []
                eff_power = None
                eff_chance = None
                eff_time = None
                blocks = ['effects', 'selfEffects', 'startEffects', 'channelingEffects', 'endEffects']
                if route and sk.find('enchant%deffects' % route) is not None:
                    blocks[0] = 'enchant%deffects' % route
                fidx = idx if route else base_idx
                for block in blocks:
                    b = sk.find(block)
                    if b is None:
                        continue
                    # base effects on an enchant level use the last base level; enchantNeffects use the enchant index
                    fidx = idx if block.startswith('enchant') else base_idx
                    for ef in b.findall('effect'):
                        effects.append(ef.get('name'))
                        funcs += ['eff:' + x for x in mob_funcs(ef, tables, fidx)]
                        p = ef.find('power')
                        if p is not None and (eff_power is None or ef.get('name') not in ('HealOverTime', 'DamOverTime', 'ManaHealOverTime', 'CpHealOverTime')):
                            eff_power = mob_value(p, tables, fidx)
                        c = ef.find('chance')
                        if c is not None and eff_chance is None:
                            eff_chance = mob_value(c, tables, fidx)
                        if ef.get('abnormalTime') and eff_time is None:
                            eff_time = resolve(ef.get('abnormalTime'), tables, fidx)
                        for tag, key in (('fullLethal', 'lethal2'), ('halfLethal', 'lethal1')):
                            e = ef.find(tag)
                            if e is not None:
                                rec[key] = mob_value(e, tables, fidx)
                if rec.get('landRate') is None and eff_chance is not None:
                    rec['landRate'] = eff_chance
                if rec.get('abnTime') is None and eff_time is not None:
                    rec['abnTime'] = eff_time
                funcs += mob_funcs(sk, tables, base_idx)
                if rec.get('power') is None and eff_power is not None:
                    rec['power'] = eff_power
                rec['effects'] = sorted(effects)
                rec['funcs'] = sorted(funcs)
                if isinstance(rec.get('abnType'), str):
                    rec['abnType'] = rec['abnType'].upper()
                out['%d-%d' % (sid, lvl)] = {k: v for k, v in rec.items() if v not in (None, [], '')}
    return out


if __name__ == '__main__':
    a = parse_acis(sys.argv[1])
    m = parse_mobius(sys.argv[2])
    json.dump({'acis': a, 'mobius': m}, open(sys.argv[3], 'w'), ensure_ascii=False)
    print('aCis records', len(a), 'Mobius records', len(m))
