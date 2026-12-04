"""Classify tree and enchant diffs against the L2jBrasil (GPL-3.0) skill_tree.xml / enchant_skill_tree.xml.
usage: ref_trees.py diff.json trees.json skill_tree.xml enchant_skill_tree.xml out.json"""
import json, sys, collections
import xml.etree.ElementTree as ET

d = json.load(open(sys.argv[1])); t = json.load(open(sys.argv[2]))
st = ET.parse(sys.argv[3]).getroot(); et = ET.parse(sys.argv[4]).getroot()
ref = {}
for c in st.iter('skill'):
    cid = c.get('class_id')
    for x in c.findall('data'):
        ref[(cid, '%s-%s' % (x.get('skill_id'), x.get('level')))] = {'sp': int(x.get('sp')), 'minLvl': int(x.get('min_level'))}
eref = {}
for e in et.iter('enchant'):
    for x in e.findall('data'):
        eref['%s-%s' % (e.get('id'), x.get('level'))] = {'sp': int(x.get('sp')), 'exp': int(x.get('exp')),
            'rates': [int(x.get('rate7%d' % i, 0)) for i in range(6, 9)]}
out = {'tree': collections.Counter(), 'enchant': collections.Counter(), 'treeItems': [], 'enchantItems': []}
for x in d['treeDiffs']:
    if x['kind'] not in ('sp', 'minLvl'):
        continue
    r = ref.get((str(x['classId']), x['skill']))
    v = 'noref' if r is None else 'acis' if r[x['kind']] == x['acis'] else 'mobius' if r[x['kind']] == x['mobius'] else 'neither'
    out['tree'][x['kind'] + '/' + v] += 1
    out['treeItems'].append(dict(x, ref=v))
for k, a in t['acisEnchant'].items():
    m = t['mobiusEnchant'].get(k); r = eref.get(k)
    if not m:
        continue
    for f in ('sp', 'exp', 'rates'):
        av, mv = (a[f][:3], m[f][:3]) if f == 'rates' else (a[f], m[f])
        if av == mv:
            continue
        v = 'noref' if r is None else 'acis' if r[f] == av else 'mobius' if r[f] == mv else 'neither'
        out['enchant'][f + '/' + v] += 1
        out['enchantItems'].append({'key': k, 'field': f, 'acis': av, 'mobius': mv, 'ref': v})
json.dump(out, open(sys.argv[5], 'w'), indent=1)
print(dict(out['tree'])); print(dict(out['enchant']))
