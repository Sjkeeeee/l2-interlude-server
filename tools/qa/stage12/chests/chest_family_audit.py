#!/usr/bin/env python3
"""Static Chest family inventory; no game settings or database access."""
import argparse, json, re
from collections import Counter, defaultdict
from decimal import Decimal
from pathlib import Path
import xml.etree.ElementTree as ET

BOX=set(range(18265,18299))
MIMIC=set(range(21801,21823)) | {21671,21694,21717,21740,21763,21786}
SPECIAL={18005}

def scan(root, tag, base):
    for p in sorted((root/base).rglob('*.xml')):
        r=ET.parse(p).getroot()
        if r.get('enabled','true')!='false':
            yield p,r
def templates(root, acis):
    base='npcs' if acis else 'stats/npcs'
    result={}
    for path, tree in scan(root,'list',base):
        for npc in tree.findall('npc'):
            i=int(npc.attrib['id'])
            if i not in BOX|MIMIC|SPECIAL:
                continue
            attrs={p.get('name'):p.get('val') for p in npc.findall('set')} if acis else npc.attrib
            result[i]=(npc,attrs,path.relative_to(root).as_posix())
    return result
def drops(n,acis):
    if n is None:return []
    entries=[]
    group_nodes=n.findall('drops/category') if acis else n.findall('dropLists/drop/group')
    for g in group_nodes:
        if acis and g.get('type')=='SPOIL':
            continue
        chance=Decimal(g.get('chance','100'))
        for a in list(g):
            iid=int(a.get('itemid') if acis else a.get('id'))
            if iid==57 or (729<=iid<=736) or (947<=iid<=960):
                entries.append((iid,int(a.get('min','1')),int(a.get('max','1')),str(chance.normalize()),str(Decimal(a.get('chance','100')).normalize())))
    return sorted(entries)
def slots(root,acis):
    out=defaultdict(list)
    for f,r in scan(root,'list','spawnlist' if acis else 'spawns'):
        for maker in r.findall('npcmaker' if acis else 'spawn'):
            for npc in maker.iter('npc'):
                i=int(npc.attrib['id'])
                if i not in BOX|MIMIC|SPECIAL:continue
                qty=int(npc.get('total','1') if acis else npc.get('count','1'))
                coords=(npc.get('pos') if acis else [npc.get(k) for k in ('x','y','z','heading')]) or None
                if not acis and any(c is None for c in coords[:3]):
                    coords=None
                out[i].append(dict(file=f.relative_to(root).as_posix(),
                    area=maker.get('territory') if acis else maker.get('zone'),
                    coords=coords,respawn=npc.get('respawn') if acis else npc.get('respawnDelay'),
                    respawn_random=npc.get('respawnRand') if acis else npc.get('respawnRandom'),
                    quantity=qty, phase=npc.get('periodOfDay','all')))
    return out
def key_rank_range(rank):
    return [1 if rank==1 else rank*10,rank*10+9]
def run(m,a):
    mt,at=templates(m,False),templates(a,True)
    ms,ass=slots(m,False),slots(a,True)
    families=[]
    for i in sorted(BOX|MIMIC|SPECIAL):
        cat='box' if i in BOX else 'mimic' if i in MIMIC else 'comparator_special_mimic_candidate'
        result=dict(id=i,family=cat,implementations={})
        for label,db,sp,acis in [('ldex',mt,ms,False),('acis',at,ass,True)]:
            if i in db:
                n,attrs,path=db[i]
                result['implementations'][label]=dict(type=attrs.get('type'),level=int(attrs['level']),
                    name=n.get('name'),alias=n.get('alias'),template=path,slots=sp[i],
                    adena_enchants=drops(n,acis))
        if i in mt and i in at:
            result['same_adena_enchant_rows']=drops(mt[i][0],False)==drops(at[i][0],True)
        families.append(result)
    rift_file=m/'DimensionalRift.xml'
    rift=[]
    if rift_file.is_file():
        for n in ET.parse(rift_file).getroot().iter('spawn'):
            if int(n.get('mobId','0')) in BOX|MIMIC:
                rift.append(dict(id=int(n.get('mobId')),quantity=int(n.get('count','1')),delay=n.get('delay')))
    return dict(scope='native definitions/declared slot quantities, not active counts nor observed drop rates', ldex_conditioned_rift_slots=rift,
        key_grades=[dict(item_id=6664+rank,skill_id=2229,skill_rank=rank,tooltip_range=key_rank_range(rank)) for rank in range(1,9)],
        definitions=families)
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('mobius',type=Path);p.add_argument('acis',type=Path)
    a=p.parse_args()
    print(json.dumps(run(a.mobius,a.acis),ensure_ascii=False,indent=2))

