#!/usr/bin/env python3
"""Apply Interlude client values to Mobius data (batches).

usage: apply.py <clientdiff.json> <skills.json> <mobius stats dir> <acis items dir> --batch skills|items|npcs [--dry]
skills: castRange, hitTime, mp (total), hpConsume where the client value equals aCis 409 (client + aCis against Mobius).
        mp keeps the Mobius initial part and sets mpConsume = client total - mpInitialConsume.
items : pAtk, mAtk, accuracy (accCombat), weight, bow mpConsume - client value (aCis agrees in every checked case).
npcs  : name, title from npcname-e (non-empty client value).
"""
import collections, glob, json, os, re, sys
here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, here)
sys.path.insert(0, os.path.join(here, '..', 'skilldiff'))
from fix_skills import Block, fmtv

diff = json.load(open(sys.argv[1]))
sk = json.load(open(sys.argv[2]))
mdir = sys.argv[3]
batch = sys.argv[sys.argv.index('--batch') + 1]
dry = '--dry' in sys.argv
log = collections.Counter()
skipped = []


def write(fn, text):
    if not dry and open(fn, encoding='utf-8', newline='').read() != text:
        open(fn, 'w', encoding='utf-8', newline='').write(text)


if batch == 'skills':
    a, m = sk['acis'], sk['mobius']
    KEY = {'castRange': 'castRange', 'hitTime': 'castTime', 'hpConsume': 'hpConsume'}
    TAG = {'castRange': 'castRange', 'hitTime': 'hitTime', 'hpConsume': 'hpConsume', 'mp': 'mpConsume'}

    def acis_val(f, r):
        if f == 'mp':
            return (r.get('mpConsume') or 0) + (r.get('mpInitial') or 0)
        v = r.get(KEY[f])
        return (-1 if v is None else v) if f == 'castRange' else (v or 0)

    want = collections.defaultdict(dict)  # (id, field) -> {lvl: client}
    alldiff = collections.defaultdict(set)
    for x in diff:
        if x['cat'] != 'skill' or x['field'] not in TAG:
            continue
        alldiff[(x['id'], x['field'])].add(x['lvl'])
        r = a.get('%d-%d' % (x['id'], x['lvl']))
        if r is None or acis_val(x['field'], r) != x['client']:
            continue
        if x['field'] == 'mp' and x.get('toggle'):
            continue
        want[(x['id'], x['field'])][x['lvl']] = x['client']
    files = {fn: open(fn, encoding='utf-8', newline='').read() for fn in glob.glob(os.path.join(mdir, 'skills', '*.xml'))}
    for (sid, f), lv in sorted(want.items()):
        fn = next((p for p, t in files.items() if '<skill id="%d" ' % sid in t), None)
        mm = re.search(r'\t<skill id="%d" .*?\n\t</skill>' % sid, files[fn], re.S)
        blk = Block(mm.group(0))
        levels = int(re.search(r'levels="(\d+)"', blk.t).group(1))
        tag = TAG[f]

        def cur(l):
            r = m['%d-%d' % (sid, l)]
            if f == 'mp':
                return r.get('mpConsume') or 0
            v = r.get(KEY[f])
            return (-1 if v is None else v) if f == 'castRange' else (v or 0)

        def target(l):
            if l not in lv:
                return cur(l)
            if f == 'mp':
                return lv[l] - (m['%d-%d' % (sid, l)].get('mpInitial') or 0)
            return lv[l]
        base = [target(l) for l in range(1, levels + 1)]
        if f == 'mp' and min(base) < 0:
            skipped.append((sid, f, 'negative consume'))
            continue
        def clean(lo, hi):
            # a level range is changed only if every differing level in it is confirmed by aCis (no mixed sequences)
            return all(l in lv for l in alldiff[(sid, f)] if lo <= l < hi)
        ok = True
        if any(l < 100 for l in lv) and not clean(1, 100):
            skipped.append((sid, f, 'base levels mixed'))
            ok = False
        elif any(l < 100 for l in lv):
            if re.search(r'<%s>' % tag, blk.t) or f != 'castRange' or any(v != -1 for v in base):
                ok = blk.set_top(tag, base)
        for r, start in ((1, 101), (2, 141)):
            n = len([k for k in m if k.startswith('%d-' % sid) and start <= int(k.split('-')[1]) < start + 40])
            if not n or not any(start <= l < start + n for l in lv):
                continue
            if not clean(start, start + n):
                skipped.append((sid, f, 'route %d mixed' % r))
                continue
            vals = [target(start + i) for i in range(n)]
            if f == 'mp' and min(vals) < 0:
                skipped.append((sid, f, 'negative consume route %d' % r))
                continue
            inherited = [base[-1]] * n
            if vals != inherited or re.search(r'<enchant%d name="%s">' % (r, tag), blk.t):
                blk.set_enchant(r, tag, vals)
        if blk.t != mm.group(0):
            log[f] += 1
            log[f + '_levels'] += len(lv)
            files[fn] = files[fn][:mm.start()] + blk.t + files[fn][mm.end():]
    for fn, t in files.items():
        write(fn, t)

elif batch == 'items':
    STAT = {'pAtk': 'pAtk', 'mAtk': 'mAtk', 'accuracy': 'accCombat'}
    SET = {'weight': 'weight', 'mpConsume': 'mp_consume'}
    files = {fn: open(fn, encoding='utf-8', newline='').read() for fn in glob.glob(os.path.join(mdir, 'items', '*.xml'))}
    for x in diff:
        if x['cat'] != 'item' or x['field'] not in list(STAT) + list(SET):
            continue
        fn = next(p for p, t in files.items() if '<item id="%d" ' % x['id'] in t)
        mm = re.search(r'\t<item id="%d" .*?\n\t</item>' % x['id'], files[fn], re.S)
        b = mm.group(0)
        v = fmtv(x['client'])
        if x['field'] in STAT:
            nb, n = re.subn(r'(<stat type="%s">)[^<]*(</stat>)' % STAT[x['field']], lambda q: q.group(1) + v + q.group(2), b, count=1)
        else:
            nb, n = re.subn(r'(<set name="%s" val=")[^"]*(")' % SET[x['field']], lambda q: q.group(1) + v + q.group(2), b, count=1)
        if n != 1:
            skipped.append((x['id'], x['field'], 'not found'))
            continue
        files[fn] = files[fn][:mm.start()] + nb + files[fn][mm.end():]
        log[x['field']] += 1
    for fn, t in files.items():
        write(fn, t)

elif batch == 'npcs':
    from xml.sax.saxutils import quoteattr
    files = {fn: open(fn, encoding='utf-8', newline='').read() for fn in glob.glob(os.path.join(mdir, 'npcs', '*.xml'))}
    for x in diff:
        if x['cat'] != 'npc' or x['field'] not in ('name', 'title') or not x['client']:
            continue
        if x['mobius'] and re.sub(r'\s+', '', x['client'].lower()) == re.sub(r'\s+', '', x['mobius'].lower()):
            continue  # only case / spacing differs (client typos such as 'Fallen angel', 'Secrecy1'): keep Mobius
        fn = next(p for p, t in files.items() if '<npc id="%d" level=' % x['id'] in t)
        mm = re.search(r'<npc id="%d" level=[^>]*>' % x['id'], files[fn])
        line = mm.group(0)
        attr = x['field']
        q = quoteattr(x['client'])
        if re.search(r' %s="[^"]*"' % attr, line):
            nl = re.sub(r' %s="[^"]*"' % attr, lambda _: ' %s=%s' % (attr, q), line, count=1)
        elif attr == 'title':
            nl = re.sub(r'( name="[^"]*")', lambda g: g.group(1) + ' title=%s' % q, line, count=1)
        else:
            nl = re.sub(r'( type="[^"]*")', lambda g: g.group(1) + ' name=%s' % q, line, count=1)
        if nl == line:
            skipped.append((x['id'], attr, 'no change'))
            continue
        files[fn] = files[fn][:mm.start()] + nl + files[fn][mm.end():]
        log[attr] += 1
    for fn, t in files.items():
        write(fn, t)

print(batch, dict(log), 'skipped', len(skipped), skipped[:10])
