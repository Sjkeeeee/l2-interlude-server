"""Apply aCis skill tree values (levelUpSp, getLevel) to Mobius where the L2jBrasil reference agrees with aCis.
usage: fix_trees.py ref_trees.json <mobius skillTrees dir> [--dry]"""
import json, sys, re, glob, os, collections

items = json.load(open(sys.argv[1]))['treeItems']; root = sys.argv[2]; dry = '--dry' in sys.argv
files = {}
for f in glob.glob(os.path.join(root, '*Class', '*.xml')):
    s = open(f, newline='').read()
    m = re.search(r'classId="(\d+)"', s)
    if m:
        files[m.group(1)] = f
attr = {'sp': 'levelUpSp', 'minLvl': 'getLevel'}
done = collections.Counter(); miss = []
cache = {}
for x in items:
    if x['ref'] != 'acis':
        continue
    f = files.get(str(x['classId']))
    if not f:
        miss.append(x); continue
    s = cache.setdefault(f, open(f, newline='').read())
    sid, lvl = x['skill'].split('-')
    pat = re.compile(r'(<skill [^>]*skillId="%s" skillLevel="%s"[^>]*%s=")(\d+)(")' % (sid, lvl, attr[x['kind']]))
    s2, n = pat.subn(lambda m: m.group(1) + str(x['acis']) + m.group(3), s)
    if n != 1:
        miss.append(x); continue
    cache[f] = s2; done[x['kind']] += 1
if not dry:
    for f, s in cache.items():
        open(f, 'w', newline='').write(s)
print('applied', dict(done), 'missed', len(miss))
for x in miss[:20]:
    print(' miss', x)
