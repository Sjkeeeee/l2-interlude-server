#!/usr/bin/env python3
"""Reads the Mobius quest scripts (class change, subclass, noblesse) and writes
   scenarios.tsv : one line per quest for QuestBot.java (class/level to set, start/talk NPCs with spawn locations, kill targets, quest items, rewards)
   rewards_static.md : rewards per quest in Mobius vs aCis (same quest id), differences flagged.
usage: gen.py MOBIUS_QUEST_DIR SPAWN_DIR PLAYERCLASS_JAVA ACIS_QUEST_DIR OUTDIR"""
import glob, os, re, sys
QDIR, SDIR, PCJ, ADIR, OUT = sys.argv[1:6]
QJ = os.path.join(os.path.dirname(PCJ), '../../../../mechanics/script/Quest.java')
IDS = list(range(401, 419)) + list(range(211, 236)) + list(range(70, 101)) + [241, 242, 246, 247]

pc = {m[1]: int(m[2], 0) for m in re.finditer(r'^\s*([A-Z_]+)\((\w+),', open(PCJ).read(), re.M)}
locs = {}
for f in glob.glob(SDIR + '/**/*.xml', recursive=True):
    for m in re.finditer(r'<npc id="(\d+)" x="(-?\d+)" y="(-?\d+)" z="(-?\d+)"', open(f, errors='replace').read()):
        locs.setdefault(int(m[1]), (int(m[2]), int(m[3]), int(m[4])))

def consts(src):
    c = {m[1]: int(m[2], 0) for m in re.finditer(r'\b(?:final\s+)?int\s+([A-Z_0-9]+)\s*=\s*(0x[0-9a-fA-F]+|\d+)\s*;', src)}
    arrays = {}
    for m in re.finditer(r'(?:int\[\]\s+)?([A-Za-z_0-9]+)\s*=\s*(?:new int\[\]\s*)?\{([^{}]*)\}', src):
        vals = [v.strip() for v in m[2].split(',') if v.strip()]
        arrays[m[1]] = [int(v, 0) if re.fullmatch(r'0x[0-9a-fA-F]+|\d+', v) else c.get(v) for v in vals]
    return c, arrays

def args(src, start):  # top-level comma split of the call starting at src[start] == '('
    depth, cur, out = 0, '', []
    for ch in src[start:]:
        if ch == '(':
            depth += 1
            if depth == 1: continue
        if ch == ')':
            depth -= 1
            if depth == 0: out.append(cur.strip()); return out
        if ch == ',' and depth == 1: out.append(cur.strip()); cur = ''; continue
        cur += ch
    return out

def val(e, c):
    e = e.strip()
    m = re.match(r'DF_REWARD_(\d+)\.get', e)
    if m: return 'DD' + m[1]
    m = re.fullmatch(r'(?:getRandom|Rnd\.get)\((.*)\)', e)
    if m: return 'rnd(%s)' % ','.join(str(val(x, c)) for x in m[1].split(','))
    if re.fullmatch(r'-?\d+', e): return int(e)
    if re.fullmatch(r'0x[0-9a-fA-F]+', e): return int(e, 16)
    return c.get(e, e)

def ids_of(call, src, c, arr):
    out = []
    for m in re.finditer(r'\b' + call + r'\(', src):
        for a in args(src, m.end() - 1):
            v = val(a, c)
            if isinstance(v, int): out.append(v)
            elif a in arr: out += [x for x in arr[a] if x]
    return out

def rewards(src, c, quest_items):
    items, exps = [], []
    for m in re.finditer(r'\bgiveDimensionalDiamonds(\d+)\(', src): items.append((7562, 'DD' + m[1]))
    for m in re.finditer(r'\b(giveItems|rewardItems|giveAdena|rewardExpAndSp|addExpAndSp)\(', src):
        a = args(src, m.end() - 1)
        if (m[1] in ('giveItems', 'rewardItems', 'rewardExpAndSp', 'addExpAndSp') and len(a) >= 3) or (m[1] == 'giveAdena' and len(a) >= 2 and not re.fullmatch(r'-?\d+|[A-Z_0-9]+', a[0])): a = a[1:]  # leading player argument
        if m[1] == 'giveAdena' and a: items.append((57, val(a[0], c)))
        elif m[1] in ('giveItems', 'rewardItems') and len(a) >= 2:
            it = val(a[0], c)
            if it not in quest_items: items.append((it, val(a[1], c)))
        elif m[1] in ('rewardExpAndSp', 'addExpAndSp') and len(a) >= 2: exps.append((val(a[0], c), val(a[1], c)))
    return items, exps

def find(d, qid, pat):
    g = glob.glob(os.path.join(d, pat % qid))
    return g[0] if g else None

rows, md = [], ['| Quest | Mobius rewards (items / exp,sp) | aCis rewards | Verdict |', '|---|---|---|---|']
saga_src = open(QDIR + '/AbstractSagaQuest.java').read()
for qid in IDS:
    f = find(QDIR, qid, 'Q%05d_*/Q*.java')
    if not f: continue
    src = open(f).read(); cname = os.path.basename(f)[:-5]; c, arr = consts(src)
    title = re.search(r'super\(\d+,\s*"([^"]*)"', src)[1]
    qitems = set(ids_of('registerQuestItems', src, c, arr)) | set(x for x in arr.get('_questItemIds', []) if x)
    if 'extends AbstractSagaQuest' in src:
        cls, lvl = arr['_prevClass'][0], 76
        talk = [x for x in arr['_npc'] if x]; start = talk[:1]; kill = [x for x in arr['_mob'] if x]
        qitems |= set(arr['_items'][:-1]); items, exps = rewards(saga_src, {**consts(saga_src)[0], **c}, qitems)
        items = [(arr['_items'][-1] if i == '_items[11]' else i, n) for i, n in items]
    else:
        m = re.search(r'(?:getPlayerClass\(\)|playerClass)\s*[!=]=\s*PlayerClass\.([A-Z_]+)', src)
        cls = pc.get(m[1], 0) if m else -1
        if cls < 0:  # numeric class ids: classId != 0x01
            m = re.search(r'classId\s*!=\s*(0x[0-9a-fA-F]+|\d+)', src)
            if m: cls = int(m[1], 0)
        if cls < 0:  # race-restricted 1st-class tests: pick that race's 1st fighter class
            m = re.search(r'getRace\(\)\s*!=\s*Race\.([A-Z_]+)', src)
            if m: cls = {'HUMAN': 1, 'ELF': 19, 'DARK_ELF': 32, 'ORC': 45, 'DWARF': 54}.get(m[1], -1)
        lv = re.search(r'getLevel\(\)\s*<\s*(\d+)', src); lvl = int(lv[1]) if lv else 40
        start = ids_of('addStartNpc', src, c, arr); talk = ids_of('addTalkId', src, c, arr); kill = ids_of('addKillId', src, c, arr)
        items, exps = rewards(src, c, qitems)
    sub = 'isSubClassActive' in src
    # how many of each quest item the script ever asks for (for QuestBot's GM "give" step): max N in comparisons/takeItems against the constant, default 1
    gcount = {}
    if 'extends AbstractSagaQuest' not in src:
        for nm, iid in c.items():
            if iid not in qitems: continue
            ns = [1]
            for m in re.finditer(r'\b' + nm + r'\b\s*\)\s*(>=|<=|==|!=|>|<)\s*(\d+)', src):
                n = int(m[2]); ns.append(n + 1 if m[1] == '>' else n)
            for m in re.finditer(r'(?:takeItems|giveItems)\(\s*(?:player\s*,\s*)?' + nm + r'\s*,\s*(\d+)', src): ns.append(int(m[1]))
            gcount[iid] = min(max(ns), 500)
    give = ','.join('%d:%d' % (i, gcount.get(i, 1)) for i in sorted(qitems))
    talk = list(dict.fromkeys(start + talk))
    loc = ','.join('%d:%d:%d:%d' % ((n,) + locs[n]) for n in talk if n in locs)
    fmt = lambda l: ','.join('%s:%s' % x for x in l)
    rows.append('\t'.join(map(str, [qid, cname, title, cls, lvl, int(sub), ','.join(map(str, start)), ','.join(map(str, talk)), ','.join(map(str, dict.fromkeys(kill))),
                                    ','.join(map(str, sorted(qitems))), fmt(items) or '-', fmt(exps) or '-', loc or '-', give or '-'])))
    af = find(ADIR, qid, 'Q%03d_*.java') or find(ADIR, qid, 'Q%d_*.java')
    if af:
        asrc = open(af).read(); ac, aarr = consts(asrc)
        aq = set(ids_of('setItemsIds', asrc, ac, aarr)) | set(ids_of('registerQuestItems', asrc, ac, aarr)) | qitems
        ai, ae = rewards(asrc, ac, aq)
        if 'extends ThirdClassQuest' in asrc:
            lit = lambda l: sorted(set(str(x) for x in l if isinstance(x[0], int) and isinstance(x[1], int)))
            tsrc = open(ADIR + '/ThirdClassQuest.java').read(); ti, te = rewards(tsrc, consts(tsrc)[0], set())
            verdict = 'same final reward (base classes AbstractSagaQuest / ThirdClassQuest): %s' % lit(ti + te) if (lit(items) == lit(ti) and lit(exps) == lit(te)) else '**DIFF** saga base: Mobius %s %s aCis %s %s' % (lit(items), lit(exps), lit(ti), lit(te))
            ai, ae = ti, te
        else:
            unreg = sorted(set(i for i, n in items if i in aq and i not in qitems))
            items = [x for x in items if x[0] not in aq]
            mi = sorted(set(map(str, items))); ain = sorted(set(map(str, ai)))
            verdict = 'same' if (mi == ain and sorted(set(map(str, exps))) == sorted(set(map(str, ae)))) else '**DIFF** items only Mobius %s / only aCis %s; exp Mobius %s aCis %s' % (
                sorted(set(mi) - set(ain)), sorted(set(ain) - set(mi)), sorted(set(map(str, exps))), sorted(set(map(str, ae))))
            if unreg: verdict += '; quest items aCis registers but Mobius does not: %s' % unreg
        md.append('| %d %s | %s / %s | %s / %s | %s |' % (qid, title, fmt(items), fmt(exps), fmt(ai), fmt(ae), verdict))
    else: md.append('| %d %s | %s / %s | (no aCis script) | - |' % (qid, title, fmt(items), fmt(exps)))
def ddtables(src):
    t = {}
    for m in re.finditer(r'DF_REWARD_(\d+)\.put\(\s*(\d+)\s*,\s*(\d+)\s*\)', src): t.setdefault(m[1], {})[int(m[2])] = int(m[3])
    return t
mdd, add = {}, ddtables(open(ADIR + '/SecondClassQuest.java').read())
for f in [QJ]:
    for k, v in ddtables(open(f).read()).items():
        if k in mdd and mdd[k] != v: md.append('\nMobius DF_REWARD_%s differs between its own scripts (%s)' % (k, os.path.basename(f)))
        mdd.setdefault(k, v)
for k in sorted(set(mdd) | set(add)):
    md.append('\nDimensional Diamond table DF_REWARD_%s: %s' % (k, 'same as aCis' if mdd.get(k) == add.get(k) else '**DIFF** Mobius %s aCis %s' % (mdd.get(k), add.get(k))))
os.makedirs(OUT, exist_ok=True)
open(OUT + '/scenarios.tsv', 'w').write('\n'.join(rows) + '\n')
open(OUT + '/rewards_static.md', 'w').write('\n'.join(md) + '\n')
print(len(rows), 'scenarios;', sum('**DIFF**' in l for l in md), 'reward differences')
