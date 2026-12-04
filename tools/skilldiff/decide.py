#!/usr/bin/env python3
"""Third-source vote for the disputed player skill values (aCis 409 vs Mobius + L2jBrasil).

usage: decide.py diff.json l2wiki.json out_dir
The third source is lineage2wiki.org/interlude: public per-level dump of the retail (PTS) Interlude skill data.
Per (skill, field) the levels whose value differs are compared with the wiki value:
  wiki == aCis on more levels than wiki == Mobius -> 'acis'  (aCis + wiki vs Mobius + L2jBrasil, the retail dump wins the tie)
  wiki == Mobius on at least as many levels      -> 'mobius' (3 of 4 sources)
  wiki has no comparable value                     -> 'mobius' (2 of 3 sources, unchanged)
Writes decisions.json (list) and decisions.md (table, Russian)."""
import json, sys, os, collections

diff = json.load(open(sys.argv[1]))
wiki = json.load(open(sys.argv[2]))
out = sys.argv[3]

SEC = lambda v: round(float(v) * 1000)
NUM = lambda v: float(v)
KEY = {'castTime': ('Skill Hit Time', SEC), 'coolTime': ('Skill Cool Time', SEC), 'reuse': ('Reuse Delay', SEC),
       'castRange': ('Cast Range', NUM), 'effectRange': ('Effective Range', NUM), 'radius': ('Affect Range', NUM),
       'landRate': ('Activate Rate', NUM), 'abnTime': ('Abnormal Time', NUM), 'magicLevel': ('Magic Level', NUM),
       'abnLevel': ('Abnormal Lv', NUM), 'hpConsume': ('Hp Consume', NUM), 'abnType': ('Abnormal Type', str)}


def wlevel(sid, lvl):
    w = wiki.get(str(sid)) or {}
    if lvl < 100:
        return w.get(str(lvl))
    if 141 <= lvl < 181:  # Mobius enchant route 2 = wiki 2xx
        return w.get(str(200 + lvl - 140))
    return w.get(str(lvl))


def wval(sid, lvl, field):
    r = wlevel(sid, lvl)
    if r is None:
        return 'nolevel'
    if field == 'power':
        for row in r.get('effects', []):
            if len(row) >= 2 and any(k in row[0] for k in ('Attack', 'Damage', 'Heal', 'Blow')):
                for c in row[1:]:
                    try:
                        return float(c)
                    except ValueError:
                        pass
        return None
    if field not in KEY:
        return None
    k, conv = KEY[field]
    v = r.get(k)
    if v in (None, '', '-'):
        # empty in the wiki = 0 / none for ranges and times
        return 0.0 if field in ('radius', 'abnTime', 'landRate', 'coolTime', 'hpConsume') else None
    try:
        return conv(v)
    except ValueError:
        return None


def eq(a, b, field):
    if a is None or b is None:
        return False
    if field == 'abnType':
        return str(a).replace('_', '').lower() == str(b).replace('_', '').lower()
    try:
        return abs(float(a) - float(b)) < 0.51
    except (TypeError, ValueError):
        return False


groups = collections.defaultdict(list)
names = {}
for x in diff['skillDiffs']:
    if x['player'] and x['verdict'] == 'disputed':
        groups[(x['id'], x['field'])].append(x)
        names[x['id']] = x['name']

dec = []
for (sid, f), rows in sorted(groups.items()):
    na = nm = nn = 0
    ex = None
    for x in rows:
        w = wval(sid, x['lvl'], f)
        if w in (None, 'nolevel'):
            nn += 1
            continue
        a = x['acis'] if x['acis'] is not None else (0 if f in ('radius', 'abnTime', 'landRate', 'coolTime', 'hpConsume') else None)
        m = x['mobius'] if x['mobius'] is not None else (0 if f in ('radius', 'abnTime', 'landRate', 'coolTime', 'hpConsume') else None)
        if eq(w, a, f):
            na += 1
        elif eq(w, m, f):
            nm += 1
        else:
            nn += 1
        if ex is None:
            ex = (x['lvl'], x['acis'], x['mobius'], w)
    acis_none = all(x['acis'] is None for x in rows)
    if na > nm and acis_none and f == 'abnTime':
        verdict, why = 'mobius', 'в вики и aCis времени нет; у Mobius служебное abnormalTime эффекта, не меняем'
    elif na > nm:
        verdict, why = 'acis', 'вики = aCis (%d ур.)' % na
    elif nm > 0:
        verdict, why = 'mobius', 'вики = Mobius/L2jBrasil (%d ур.)' % nm
    else:
        verdict, why = 'mobius', 'вики не даёт значения/третье значение — большинство Mobius+L2jBrasil'
    dec.append({'id': sid, 'name': names[sid], 'field': f, 'levels': len(rows), 'wikiAcis': na, 'wikiMobius': nm, 'wikiOther': nn,
                'verdict': verdict, 'why': why, 'example': ex})

json.dump(dec, open(os.path.join(out, 'decisions.json'), 'w'), indent=0, ensure_ascii=False)
c = collections.Counter(d['verdict'] for d in dec)
cf = collections.defaultdict(collections.Counter)
for d in dec:
    cf[d['field']][d['verdict']] += 1
with open(os.path.join(out, 'decisions.md'), 'w') as fo:
    fo.write('# Спорные скиллы: решение по третьему источнику\n\n')
    fo.write('Третий источник: lineage2wiki.org/interlude (публичная выгрузка ретейл-данных PTS Interlude по уровням).\n')
    fo.write('Спорно = Mobius и L2jBrasil совпадают, aCis 409 отличается. Если вики совпадает с aCis на большинстве уровней, берём aCis (2:2, вики как ретейл решает); иначе оставляем Mobius.\n\n')
    fo.write('Итого пар скилл/поле: %d, aCis: %d, Mobius: %d\n\n' % (len(dec), c['acis'], c['mobius']))
    fo.write('| Поле | aCis | Mobius |\n|---|---|---|\n')
    for f in sorted(cf):
        fo.write('| %s | %d | %d |\n' % (f, cf[f]['acis'], cf[f]['mobius']))
    fo.write('\n| ID | Скилл | Поле | Ур. | вики=aCis | вики=Mobius | иное | Решение | Пример (ур., aCis, Mobius, вики) |\n|---|---|---|---|---|---|---|---|---|\n')
    for d in dec:
        fo.write('| %d | %s | %s | %d | %d | %d | %d | %s | %s |\n' % (d['id'], d['name'], d['field'], d['levels'], d['wikiAcis'], d['wikiMobius'], d['wikiOther'], d['verdict'], d['example']))
print(len(dec), dict(c))
for f in sorted(cf):
    print(f, dict(cf[f]))
