"""Loaders: decrypted Interlude client dat dumps (l2disasm tab-separated .txt) and Mobius XML data."""
import csv, glob, os, re, xml.etree.ElementTree as ET
csv.field_size_limit(10 ** 9)


def strip(v):
    v = v or ''
    if v.startswith('a,'):
        v = v[2:]
    return v.replace('\\0', '').strip()


def read_dump(path):
    rows = list(csv.reader(open(path, encoding='utf-8', errors='replace', newline=''), delimiter='\t', quoting=csv.QUOTE_NONE))
    h = rows[0]
    out = []
    for r in rows[1:]:
        if not r or len(r) < 2:
            continue
        d = {}
        for i, k in enumerate(h):
            if k not in d and i < len(r):
                d[k] = r[i]
        out.append(d)
    return out


def num(v):
    try:
        f = float(v)
        return int(f) if f == int(f) else f
    except (TypeError, ValueError):
        return None


def mobius_items(d):
    items = {}
    for fn in sorted(glob.glob(os.path.join(d, '*.xml'))):
        for it in ET.parse(fn).getroot().iter('item'):
            r = {'type': it.get('type'), 'name': it.get('name'), 'additionalName': it.get('additionalName'), 'file': os.path.basename(fn)}
            for s in it.findall('set'):
                r[s.get('name')] = s.get('val')
            st = it.find('stats')
            if st is not None:
                for s in st.findall('stat'):
                    r['stat:' + s.get('type')] = s.text.strip() if s.text else None
            items[int(it.get('id'))] = r
    return items


def mobius_npcs(d):
    npcs = {}
    for fn in sorted(glob.glob(os.path.join(d, '*.xml'))):
        for n in ET.parse(fn).getroot().findall('npc'):
            r = {'name': n.get('name'), 'title': n.get('title'), 'level': num(n.get('level')), 'type': n.get('type'), 'file': os.path.basename(fn)}
            c = n.find('collision')
            if c is not None:
                rad, hei = c.find('radius'), c.find('height')
                r['radius'] = num(rad.get('normal')) if rad is not None else None
                r['height'] = num(hei.get('normal')) if hei is not None else None
            npcs[int(n.get('id'))] = r
    return npcs


def acis_items(d):
    """aCis 409 items: <set name=...> and <for><set|add stat=... val=...>."""
    items = {}
    for fn in sorted(glob.glob(os.path.join(d, '*.xml'))):
        for it in ET.parse(fn).getroot().iter('item'):
            r = {'type': it.get('type'), 'name': it.get('name')}
            for s in it.findall('set'):
                r[s.get('name')] = s.get('val')
            f = it.find('for')
            if f is not None:
                for s in f:
                    if s.get('stat'):
                        r['stat:' + s.get('stat')] = s.get('val')
            items[int(it.get('id'))] = r
    return items
