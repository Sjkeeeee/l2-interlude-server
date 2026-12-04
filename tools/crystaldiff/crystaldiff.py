#!/usr/bin/env python3
"""Crystallization cross-check: crystal_type / crystal_count per item, Mobius vs aCis 409 vs the Interlude client (crystal_type and the
crystallizable flag; the client has no count). usage: crystaldiff.py MOBIUS_ITEMS_DIR ACIS_ITEMS_DIR CLIENT_DAT_DIR [--apply]
--third DIR adds L2jFrozen sql dumps; --apply writes the aCis crystal_count into the Mobius XML only where L2jFrozen has the same grade and count."""
import glob, re, sys
MD, AD, CD = sys.argv[1:4]; APPLY = '--apply' in sys.argv
GR = {'0': 'NONE', '1': 'D', '2': 'C', '3': 'B', '4': 'A', '5': 'S'}

def items(d):
    out = {}
    for f in sorted(glob.glob(d + '/*.xml')):
        for m in re.finditer(r'<item id="(\d+)"[^>]*name="([^"]*)"[^>]*>(.*?)</item>', open(f, encoding='utf-8').read(), re.S):
            body = m[3]
            g = lambda k: (re.search(r'<set name="%s" val="([^"]*)"' % k, body) or [None, None])[1]
            out[int(m[1])] = {'name': m[2], 'type': g('crystal_type') or 'NONE', 'count': int(g('crystal_count') or 0), 'file': f}
    return out

def client():
    out = {}
    for fn in ('weapongrp', 'armorgrp', 'etcitemgrp'):
        rows = open('%s/%s.txt' % (CD, fn), encoding='utf-8', errors='replace').read().splitlines()
        h = rows[0].split('\t'); ii, ic = h.index('id'), h.index('crystallizable'); it = h.index('crystal_type') if 'crystal_type' in h else None
        for r in rows[1:]:
            v = r.split('\t')
            if len(v) > max(ii, ic, it or 0): out[int(v[ii])] = (v[ic], GR.get(v[it], v[it]) if it is not None else None)
    return out

def frozen(d):  # optional third source: L2jFrozen (GPL, Interlude) weapon.sql/armor.sql/etcitem.sql
    out = {}
    for fn in glob.glob(d + '/*.sql'):
        s = open(fn, encoding='utf-8', errors='replace').read()
        cols = re.findall(r'^\s*`(\w+)`\s+\w', s.split('CREATE TABLE', 1)[1].split(';')[0], re.M)
        for m in re.finditer(r"VALUES\s*\((.*)\);", s):
            v = [x.strip().strip("'") for x in re.split(r"',\s*'", m[1])]
            if len(v) == len(cols): r = dict(zip(cols, v)); out[int(r['item_id'])] = (r['crystal_type'].upper().replace('NONE', 'NONE'), int(r['crystal_count'] or 0))
    return out

M, A, C = items(MD), items(AD), client()
F = frozen(sys.argv[sys.argv.index('--third') + 1]) if '--third' in sys.argv else {}
diffs = {'count': [], 'type': [], 'type_vs_client': [], 'crystallizable_vs_client': []}
for i in sorted(M):
    m = M[i]
    if i in A:
        a = A[i]
        if m['type'] != a['type']: diffs['type'].append((i, m['name'], m['type'], a['type']))
        elif m['count'] != a['count']: diffs['count'].append((i, m['name'], m['type'], m['count'], a['count'], 'frozen=%s' % (F[i][1] if i in F else '-')))
    if i in C:
        cflag, ctype = C[i]
        if ctype is not None and ctype != m['type']: diffs['type_vs_client'].append((i, m['name'], m['type'], ctype))
        mcry = m['type'] != 'NONE' and m['count'] > 0
        if (cflag == '1') != mcry: diffs['crystallizable_vs_client'].append((i, m['name'], m['type'], m['count'], cflag))
for k, v in diffs.items():
    print('== %s: %d' % (k, len(v)))
    for x in v[:400]: print('  ', x)
if APPLY:
    by = {}
    for i, name, t, mc, ac, fz in diffs['count']:
        if i in F and F[i][1] == ac and F[i][0] == t:  # two independent Interlude sources agree
            by.setdefault(M[i]['file'], []).append((i, mc, ac))
    n = 0
    for f, l in by.items():
        s = open(f, encoding='utf-8', newline='').read()
        for i, mc, ac in l:
            pat = re.compile(r'(<item id="%d"[^>]*>.*?<set name="crystal_count" val=")%d(" />)' % (i, mc), re.S)
            s, k = pat.subn(lambda mm: mm[1] + str(ac) + mm[2], s, count=1); n += k
        open(f, 'w', encoding='utf-8', newline='').write(s)
    print('applied', n)
