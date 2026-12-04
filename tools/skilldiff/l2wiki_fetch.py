"""Fetch Interlude skill pages from lineage2wiki.org (public site) and parse the per-level fields.
usage: l2wiki_fetch.py ids.txt cache_dir out.json
Each level block on the page lists 'Skill Name', 'Skill Id', 'Level', then key/value rows (Activate Rate, Abnormal Time, Reuse Delay, ...)
and an attribute table with the effects and their params."""
import json, os, re, subprocess, sys, time, html

ids = [l.strip() for l in open(sys.argv[1]) if l.strip()]
cache = sys.argv[2]; os.makedirs(cache, exist_ok=True)
out = {}
for sid in ids:
    path = os.path.join(cache, sid + '.html')
    if not os.path.exists(path) or os.path.getsize(path) < 1000:
        for attempt in range(3):
            subprocess.run(['curl', '-sL', '--max-time', '60', '-A', 'Mozilla/5.0', '-o', path, 'https://lineage2wiki.org/interlude/skill/%s/' % sid], check=False)
            time.sleep(1 + attempt * 3)
            if os.path.exists(path) and os.path.getsize(path) >= 1000:
                break
    if not os.path.exists(path):
        print(sid, 'missing', flush=True)
        continue
    s = open(path, encoding='utf-8', errors='replace').read()
    rows = re.findall(r'<div class="txt_skills_info[^"]*">(.*?)</div>\s*<div class="txt_skills_info[^"]*">(.*?)</div>', s, re.S)
    levels = {}
    cur = None
    for k, v in rows:
        k = html.unescape(re.sub(r'<[^>]+>', ' ', k)).strip(); v = html.unescape(re.sub(r'<[^>]+>', ' ', v)).strip()
        v = re.sub(r'\s+', ' ', v)
        if k == 'Skill Name':
            cur = {'Skill Name': v}
            continue
        if cur is None:
            continue
        cur[k] = v
        if k == 'Level':
            levels[v] = cur
    # effect tables: rows of Attribute | Param 1 | Param 2, in page order, one table per level block
    tables = re.findall(r'<table[^>]*>(.*?)</table>', s, re.S)
    effs = []
    for t in tables:
        if 'Param 1' not in t:
            continue
        trs = re.findall(r'<tr[^>]*>(.*?)</tr>', t, re.S)
        rowsx = []
        for tr in trs[1:]:
            cells = [re.sub(r'\s+', ' ', html.unescape(re.sub(r'<[^>]+>', ' ', c))).strip() for c in re.findall(r'<t[dh][^>]*>(.*?)</t[dh]>', tr, re.S)]
            rowsx.append(cells)
        effs.append(rowsx)
    lv_keys = list(levels.keys())
    for i, lk in enumerate(lv_keys):
        if i < len(effs):
            levels[lk]['effects'] = effs[i]
    out[sid] = levels
    print(sid, len(levels), flush=True)
json.dump(out, open(sys.argv[3], 'w'), indent=0)
