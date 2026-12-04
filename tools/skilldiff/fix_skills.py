#!/usr/bin/env python3
"""Moves Mobius skill values to aCis 409 for player class skills (verdict 'acis' in diff.json only).

Usage: fix_skills.py <diff.json> <skills.json> <mobius skills dir> [--fields f1,f2] [--decisions decisions.json [--only-decided]] [--dry]
Handles scalar fields at skill level (top level elements, tables, enchant overrides) plus power / activate rate / abnormal time
stored inside the first damage, heal or debuff effect, and stat function values whose (op, stat) pair exists on both sides.
Everything it cannot place safely is written to fix_skipped.json for the report.
"""
import glob, json, os, re, sys, collections

TAG = {'reuse': 'reuseDelay', 'castTime': 'hitTime', 'coolTime': 'coolTime', 'castRange': 'castRange', 'effectRange': 'effectRange',
       'radius': 'affectRange', 'magicLevel': 'magicLevel', 'hpConsume': 'hpConsume', 'abnTime': 'abnormalTime', 'landRate': 'activateRate',
       'power': 'power'}
SIMPLE_FIELDS = ['reuse', 'castTime', 'coolTime', 'castRange', 'effectRange', 'radius', 'magicLevel', 'hpConsume', 'abnTime', 'landRate', 'power', 'mpTotal', 'funcs']
NL = '\r\n'


def fmtv(v):
    if isinstance(v, float) and v == int(v):
        v = int(v)
    return str(v)


class Block:
    def __init__(self, text):
        self.t = text

    def tables(self):
        return {m.group(1): m.group(2).split() for m in re.finditer(r'<table name="(#[^"]+)">([^<]*)</table>', self.t)}

    def uses(self, name):
        return len(re.findall(re.escape(name) + r'(?![A-Za-z0-9_])', self.t)) - 1

    def new_table(self, base, values):
        names = self.tables()
        name = '#' + base
        i = 2
        while name in names:
            name = '#%s%d' % (base, i)
            i += 1
        line = '\t\t<table name="%s">%s</table>' % (name, ' '.join(fmtv(v) for v in values))
        # after the last table, else after the skill line
        last = None
        for m in re.finditer(r'[ \t]*<table name="[^"]+">[^<]*</table>\r?\n', self.t):
            last = m
        if last:
            self.t = self.t[:last.end()] + line + NL + self.t[last.end():]
        else:
            m = re.search(r'<skill [^>]*>\r?\n', self.t)
            self.t = self.t[:m.end()] + line + NL + self.t[m.end():]
        return name

    def set_table(self, name, values):
        self.t = re.sub(r'(<table name="%s">)[^<]*(</table>)' % re.escape(name), lambda m: m.group(1) + ' '.join(fmtv(v) for v in values) + m.group(2), self.t, count=1)

    def value_ref(self, values, current, base):
        """Returns the text to put in an element whose current text is `current` for per-level `values`."""
        if len(set(map(fmtv, values))) == 1:
            return fmtv(values[0])
        if current and current.startswith('#') and current in self.tables() and self.uses(current) == 1 and len(self.tables()[current]) == len(values):
            self.set_table(current, values)
            return current
        return self.new_table(base, values)

    def top_level(self, tag):
        # direct child of <skill>: two tabs of indentation
        return re.search(r'\n\t\t<%s>([^<]*)</%s>' % (tag, tag), self.t)

    def set_top(self, tag, values):
        m = self.top_level(tag)
        if m:
            ref = self.value_ref(values, m.group(1).strip(), tag)
            m = self.top_level(tag)
            self.t = self.t[:m.start(1)] + ref + self.t[m.end(1):]
            return True
        ref = self.value_ref(values, None, tag)
        anchor = re.search(r'\n\t\t<(enchant\d|conditions|effects|selfEffects|startEffects|channelingEffects|endEffects|enchant\deffects)[ >]', self.t)
        if not anchor:
            anchor = re.search(r'\n\t</skill>', self.t)
        self.t = self.t[:anchor.start()] + '\n\t\t<%s>%s</%s>\r' % (tag, ref, tag) + self.t[anchor.start():]
        return True

    def set_enchant(self, route, tag, values):
        m = re.search(r'<enchant%d name="%s">([^<]*)</enchant%d>' % (route, tag, route), self.t)
        if m:
            ref = self.value_ref(values, m.group(1).strip(), 'ench%d%s' % (route, tag[0].upper() + tag[1:]))
            m = re.search(r'<enchant%d name="%s">([^<]*)</enchant%d>' % (route, tag, route), self.t)
            self.t = self.t[:m.start(1)] + ref + self.t[m.end(1):]
            return True
        ref = self.value_ref(values, None, 'ench%d%s' % (route, tag[0].upper() + tag[1:]))
        anchor = re.search(r'\n\t\t<(conditions|effects|selfEffects|startEffects|channelingEffects|endEffects|enchant\deffects)[ >]', self.t)
        if not anchor:
            anchor = re.search(r'\n\t</skill>', self.t)
        self.t = self.t[:anchor.start()] + '\n\t\t<enchant%d name="%s">%s</enchant%d>\r' % (route, tag, ref, route) + self.t[anchor.start():]
        return True

    def effects_block(self, name='effects'):
        return re.search(r'\n\t\t<%s>.*?\n\t\t</%s>' % (name, name), self.t, re.S)

    def set_effect_param(self, param, values, block='effects'):
        """power / chance element inside the effects block; only when exactly one such element exists."""
        b = self.effects_block(block)
        if not b:
            return False
        inner = b.group(0)
        ms = [m for m in re.finditer(r'<%s>([^<]*)</%s>' % (param, param), inner)]
        if param == 'power':
            # ignore over-time effects, they are a second power
            ms = [m for m in ms if not re.search(r'<effect name="(HealOverTime|DamOverTime|ManaHealOverTime|CpHealOverTime|DamOverTimePercent)"[^>]*>\s*(<[^>]+>[^<]*</[^>]+>\s*)*$', inner[:m.start()])]
        if len(ms) != 1:
            return False
        m = ms[0]
        ref = self.value_ref(values, m.group(1).strip(), ('ench' if block != 'effects' else '') + param)
        b = self.effects_block(block)
        inner = b.group(0)
        ms2 = [x for x in re.finditer(r'<%s>([^<]*)</%s>' % (param, param), inner) if x.start() == m.start()] or list(re.finditer(r'<%s>([^<]*)</%s>' % (param, param), inner))
        x = ms2[0]
        s = b.start() + x.start(1)
        e = b.start() + x.end(1)
        self.t = self.t[:s] + ref + self.t[e:]
        return True

    def set_effect_attr(self, attr, values):
        b = self.effects_block()
        if not b:
            return False
        ms = list(re.finditer(r'%s="([^"]*)"' % attr, b.group(0)))
        if len(ms) != 1 or len(set(map(fmtv, values))) != 1:
            return False
        s = b.start() + ms[0].start(1)
        self.t = self.t[:s] + fmtv(values[0]) + self.t[b.start() + ms[0].end(1):]
        return True

    def set_func(self, op, stat, values):
        """<op stat="Stat">value</op> or <op stat="Stat"><value>v</value>...</op> or val attribute, inside the effects block only."""
        b = self.effects_block()
        if not b:
            return False
        inner = b.group(0)
        pat = r'<%s stat="%s"(?: val="([^"]*)")?\s*>(?:([^<]+)|\s*<value>([^<]*)</value>)' % (op, '(?i:' + re.escape(stat) + ')')
        ms = list(re.finditer(pat, inner))
        if len(ms) != 1:
            return False
        m = ms[0]
        grp = 1 if m.group(1) is not None else (2 if m.group(2) is not None and m.group(2).strip() else 3)
        if m.group(grp) is None:
            return False
        ref = self.value_ref(values, m.group(grp).strip(), stat[0].lower() + stat[1:])
        b = self.effects_block()
        inner = b.group(0)
        m = list(re.finditer(pat, inner))[0]
        s, e = b.start() + m.start(grp), b.start() + m.end(grp)
        lead = len(m.group(grp)) - len(m.group(grp).lstrip())
        trail = len(m.group(grp)) - len(m.group(grp).rstrip())
        self.t = self.t[:s + lead] + ref + self.t[e - trail:]
        return True


TYPOS = []


def detypo(sid, f, want, have, where):
    """An aCis table entry that breaks an otherwise monotonic run while Mobius is monotonic there is a typo in aCis: keep Mobius."""
    out = list(want)
    for i in range(1, len(want) - 1):
        try:
            a0, a1, a2 = float(want[i - 1]), float(want[i]), float(want[i + 1])
            m0, m1, m2 = float(have[i - 1]), float(have[i]), float(have[i + 1])
        except (TypeError, ValueError):
            continue
        if a1 == m1 or a0 != m0 or a2 != m2:
            continue
        # a single differing entry with equal neighbours: the value that sits farther from the straight line between the
        # neighbours is the typo (aCis 3136 3217 3408 against Mobius 3136 3271 3408; Mobius 2850 2850 3050 against aCis 2950)
        mid = (a0 + a2) / 2.0
        if abs(a1 - mid) > abs(m1 - mid):
            out[i] = have[i]
            TYPOS.append({'id': sid, 'field': f, 'where': where, 'index': i + 1, 'acis': want[i], 'mobius': have[i]})
    return out


INV_OP = {'add': 'add', 'sub': 'sub', 'mul': 'mul', 'set': 'set', 'div': 'div', 'basemul': 'basemul'}


def main():
    diff = json.load(open(sys.argv[1]))
    sk = json.load(open(sys.argv[2]))
    mdir = sys.argv[3]
    fields = SIMPLE_FIELDS
    if '--fields' in sys.argv:
        fields = sys.argv[sys.argv.index('--fields') + 1].split(',')
    dry = '--dry' in sys.argv
    a, m = sk['acis'], sk['mobius']
    from diff import mp_total
    for side in (a, m):
        for r in side.values():
            r['mpTotal'] = mp_total(r)
    todo = collections.defaultdict(set)  # id -> fields
    disputed = set()
    for x in diff['skillDiffs']:
        if x['player'] and x['verdict'] == 'disputed':
            disputed.add((x['id'], x['field']))
    # --decisions decisions.json (decide.py): disputed pairs the third source settled for aCis are applied too
    decided = set()
    if '--decisions' in sys.argv:
        decided = {(d['id'], d['field']) for d in json.load(open(sys.argv[sys.argv.index('--decisions') + 1])) if d['verdict'] == 'acis'}
        disputed -= decided
    for x in diff['skillDiffs']:
        if not (x['player'] and (x['verdict'] == 'acis' or (x['verdict'] == 'disputed' and (x['id'], x['field']) in decided)) and x['field'] in fields):
            continue
        if (x['id'], x['field']) in disputed:
            continue
        if '--only-decided' in sys.argv and (x['id'], x['field']) not in decided:
            continue
        if x['field'] == 'abnTime' and isinstance(x['acis'], (int, float)) and isinstance(x['mobius'], (int, float)) and abs(x['acis'] - x['mobius']) <= 1:
            continue
        if x['field'] == 'abnTime' and m.get('%d-1' % x['id'], {}).get('operate') == 'T':
            continue  # aCis toggles carry their mana tick period as effect time
        todo[x['id']].add(x['field'])
    skipped_disputed = sorted({(i, f) for i, f in disputed if f in fields})
    files = {}
    for fn in glob.glob(os.path.join(mdir, '*.xml')):
        files[fn] = open(fn, encoding='utf-8', newline='').read()
    applied, skipped = collections.Counter(), []
    for sid, flds in sorted(todo.items()):
        fn = next((f for f, t in files.items() if re.search(r'<skill id="%d" ' % sid, t)), None)
        if fn is None:
            continue
        text = files[fn]
        mm = re.search(r'\t<skill id="%d" .*?\n\t</skill>' % sid, text, re.S)
        blk = Block(mm.group(0))
        levels = int(re.search(r'levels="(\d+)"', blk.t).group(1))
        acis_levels = max([int(k.split('-')[1]) for k in a if k.startswith('%d-' % sid) and int(k.split('-')[1]) < 100] or [0])
        if acis_levels != levels:
            skipped.append({'id': sid, 'reason': 'levels %d vs aCis %d' % (levels, acis_levels), 'fields': sorted(flds)})
            continue
        routes = []
        for r, start in ((1, 101), (2, 141)):
            n = len([k for k in m if k.startswith('%d-' % sid) and start <= int(k.split('-')[1]) < start + 40])
            na = len([k for k in a if k.startswith('%d-' % sid) and start <= int(k.split('-')[1]) < start + 40])
            if n and n == na:
                routes.append((r, start, n))
        for f in sorted(flds):
            if f == 'funcs':
                continue
            base = [a['%d-%d' % (sid, l)].get(f) for l in range(1, levels + 1)]
            cur = [m['%d-%d' % (sid, l)].get(f) for l in range(1, levels + 1)]
            base = detypo(sid, f, base, cur, 'base')
            if any(v is None for v in base):
                skipped.append({'id': sid, 'field': f, 'reason': 'aCis value missing on some level'})
                continue
            ok = True
            if base != cur:
                if f == 'mpTotal' and re.search(r'<operateType>T<|mpPerChanneling|MpConsumePerLevel|ManaHealOverTime|ChannelingTick', blk.t):
                    ok = False  # toggles/channeling: aCis mpConsume is the tick cost, Mobius stores it elsewhere
                elif f == 'mpTotal':
                    ai = [a['%d-%d' % (sid, l)].get('mpInitial') for l in range(1, levels + 1)]
                    mi = [m['%d-%d' % (sid, l)].get('mpInitial') or 0 for l in range(1, levels + 1)]
                    if all(v is not None for v in ai):
                        ok = blk.set_top('mpConsume', [a['%d-%d' % (sid, l)].get('mpConsume') or 0 for l in range(1, levels + 1)]) and blk.set_top('mpInitialConsume', ai)
                    else:
                        cons = [t - i for t, i in zip(base, mi)]
                        ok = min(cons) >= 0 and blk.set_top('mpConsume', cons)
                elif f in ('power', 'landRate', 'abnTime') and not blk.top_level(TAG[f]):
                    if f == 'power':
                        ok = blk.set_effect_param('power', base)
                    elif f == 'landRate':
                        ok = blk.set_effect_param('chance', base)
                    else:
                        ok = blk.set_effect_attr('abnormalTime', base)
                else:
                    ok = blk.set_top(TAG[f], base)
            # enchant routes: only top-level fields (Mobius enchantN overrides set skill level values)
            if ok and f not in ('mpTotal',) and blk.top_level(TAG.get(f, '-')):
                for r, start, n in routes:
                    want = [a['%d-%d' % (sid, start + i)].get(f) for i in range(n)]
                    if re.search(r'<enchant%d name="%s">' % (r, TAG[f]), blk.t):
                        have = [m['%d-%d' % (sid, start + i)].get(f) for i in range(n)]
                    else:
                        have = [base[-1]] * n  # enchant levels inherit the (fixed) last base level
                    if None in want or want == have:
                        continue
                    want = detypo(sid, f, want, have, 'route%d' % r)
                    if want == have:
                        continue
                    blk.set_enchant(r, TAG[f], want)
            elif ok and f == 'mpTotal':
                for r, start, n in routes:
                    want = [a['%d-%d' % (sid, start + i)].get('mpTotal') for i in range(n)]
                    if re.search(r'<enchant%d name="mpConsume">' % r, blk.t):
                        have = [m['%d-%d' % (sid, start + i)].get('mpTotal') for i in range(n)]
                    else:
                        have = [base[-1]] * n
                    if None in want or want == have:
                        continue
                    wi = [a['%d-%d' % (sid, start + i)].get('mpInitial') for i in range(n)]
                    hi = [m['%d-%d' % (sid, start + i)].get('mpInitial') or 0 for i in range(n)]
                    if None not in wi:
                        blk.set_enchant(r, 'mpConsume', [a['%d-%d' % (sid, start + i)].get('mpConsume') or 0 for i in range(n)])
                        blk.set_enchant(r, 'mpInitialConsume', wi)
                    else:
                        blk.set_enchant(r, 'mpConsume', [t - i for t, i in zip(want, hi)])
            if ok:
                applied[f] += 1
            else:
                skipped.append({'id': sid, 'field': f, 'reason': 'value not found in a single place (engine stores it elsewhere)'})
        if 'funcs' in flds:
            from diff import norm_func
            done_any = False
            pairs = collections.defaultdict(lambda: [None] * levels)
            mpairs = collections.defaultdict(lambda: [None] * levels)
            for l in range(1, levels + 1):
                for fx in a['%d-%d' % (sid, l)].get('funcs', []):
                    op, st, v = norm_func(fx.replace('eff:', '')).split(':', 2)
                    pairs[(op, st)][l - 1] = v
                for fx in m['%d-%d' % (sid, l)].get('funcs', []):
                    op, st, v = norm_func(fx.replace('eff:', '')).split(':', 2)
                    mpairs[(op, st)][l - 1] = v
            # raw Mobius stat names (case) for the regex
            for (op, st), vals in pairs.items():
                if (op, st) not in mpairs or vals == mpairs[(op, st)] or None in vals:
                    continue
                raw = re.search(r'<%s stat="([^"]+)"' % op, blk.t, re.I) and [x for x in re.findall(r'<%s stat="([^"]+)"' % op, blk.t) if x.lower() == st]
                if not raw:
                    # the aCis stat name maps to another Mobius name: look the Mobius name up through the reverse map
                    skipped.append({'id': sid, 'field': 'funcs', 'reason': 'stat %s:%s not found in Mobius' % (op, st)})
                    continue
                try:
                    nums = [float(v) for v in vals]
                except ValueError:
                    continue
                if blk.set_func(op, raw[0], [int(v) if v == int(v) else v for v in nums]):
                    done_any = True
                else:
                    skipped.append({'id': sid, 'field': 'funcs', 'reason': 'stat %s:%s not in a single place' % (op, st)})
            if done_any:
                applied['funcs'] += 1
        text = text[:mm.start()] + blk.t + text[mm.end():]
        files[fn] = text
    if not dry:
        for fn, t in files.items():
            if open(fn, encoding='utf-8', newline='').read() != t:
                open(fn, 'w', encoding='utf-8', newline='').write(t)
    out = os.path.dirname(sys.argv[1])
    old = json.load(open(os.path.join(out, 'fix_log.json'))) if os.path.exists(os.path.join(out, 'fix_log.json')) else {}
    old.setdefault('batches', []).append({'fields': fields, 'applied': dict(applied), 'skipped': skipped, 'typos': TYPOS, 'disputed': skipped_disputed, 'dry': dry})
    if not dry:
        json.dump(old, open(os.path.join(out, 'fix_log.json'), 'w'))
    json.dump(skipped, open(os.path.join(out, 'fix_skipped.json'), 'w'))
    print('aCis typos kept as Mobius:', len(TYPOS), 'disputed skill/field pairs left alone:', len(skipped_disputed))
    print('skills fixed per field:', dict(applied))
    print('skipped:', len(skipped), collections.Counter(s['reason'].split(' ')[0] for s in skipped))


if __name__ == '__main__':
    main()
