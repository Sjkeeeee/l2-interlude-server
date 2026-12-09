import re,glob,collections,json,sys
import xml.etree.ElementTree as ET
WT='<repo>/L2J_Mobius_CT_0_Interlude/dist/game/data/'
AC='/workspace/l2-audit/acis-ref/aCis_datapack/data/xml/'
ITEMNAME={}
for f in glob.glob(WT+'stats/items/*.xml'):
    for n in ET.parse(f).getroot().iter('item'): ITEMNAME[int(n.get('id'))]=n.get('name')
def rd(p): return open(p,newline='',encoding='utf-8').read()
def wr(p,s): open(p,'w',newline='',encoding='utf-8').write(s)
log=collections.Counter(); report=[]
# ---------- 1. Stakato spoil (aCis == KB) ----------
ACIS_SPOIL={}
for f in glob.glob(AC+'npcs/*.xml'):
    r=ET.parse(f).getroot()
    for n in r.iter('npc'):
        i=int(n.get('id'))
        if 22105<=i<=22113:
            rows=[]
            for c in n.iter('category'):
                if c.get('type')=='SPOIL':
                    for d in c.findall('drop'): rows.append((int(d.get('itemid')),int(d.get('min')),int(d.get('max')),d.get('chance')))
            ACIS_SPOIL[i]=rows
def fmtch(c):
    v=float(c); return ('%g'%v)
def block(rows,nl,ind):
    out=[ind+'<spoil>']
    for iid,mn,mx,ch in rows: out.append(ind+'\t<item id="%d" min="%d" max="%d" chance="%s" /> <!-- %s -->'%(iid,mn,mx,fmtch(ch),ITEMNAME.get(iid,'?')))
    out.append(ind+'</spoil>')
    return nl.join(out)+nl
f=WT+'stats/npcs/22100-22199.xml'; s=rd(f); nl='\r\n' if '\r\n' in s else '\n'
for npc in (22105,22107,22109,22112,22113):
    rows=ACIS_SPOIL[npc]
    m=re.search(r'(<npc id="%d".*?</npc>)'%npc,s,re.S); blk=m[1]
    if '<spoil>' in blk:
        new=re.sub(r'(\t+)<spoil>.*?</spoil>\r?\n',lambda mm: block(rows,nl,mm[1]),blk,count=1,flags=re.S)
    else:
        new=re.sub(r'(\t+)</dropLists>',lambda mm: block(rows,nl,mm[1]+'\t').rstrip(nl)+nl+mm[0],blk,count=1) if False else None
        mm=re.search(r'(\t+)</dropLists>',blk)
        ind=mm[1]+'\t'
        new=blk[:mm.start()]+block(rows,nl,ind)+blk[mm.start():]
    s=s.replace(blk,new); log['stakato_npcs']+=1
wr(f,s)
# ---------- 2. dedupe duplicate spoil entries ----------
import math
for f in glob.glob(WT+'stats/npcs/*.xml'):
    s=rd(f)
    if '<spoil>' not in s: continue
    nl='\r\n' if '\r\n' in s else '\n'
    changed=False
    def fix_spoil(m):
        global changed
        body=m[0]
        items=list(re.finditer(r'(\t+)<item id="(\d+)" min="(\d+)" max="(\d+)" chance="([0-9.]+)" />( <!--.*?-->)?\r?\n',body))
        by=collections.defaultdict(list)
        for it in items: by[it[2]].append(it)
        if not any(len(v)>1 for v in by.values()): return body
        out=body
        for iid,lst in by.items():
            if len(lst)<2: continue
            P=1.0; E=0.0
            for it in lst:
                p=float(it[5])/100; P*=1-p; E+=p*(int(it[3])+int(it[4]))/2
            P=1-P; a=E/P
            mn=max(1,math.floor(a)); mx=max(mn,round(2*a-mn))
            chance=min(100.0,P*100)
            first=lst[0]
            newline=first[1]+'<item id="%s" min="%d" max="%d" chance="%s" />%s'%(iid,mn,mx,('%g'%round(chance,4)),first[6] or '')+nl
            out=out.replace(first[0],newline,1)
            for it in lst[1:]: out=out.replace(it[0],'',1)
            report.append(('dedupe',iid,[(x[3],x[4],x[5]) for x in lst],(mn,mx,round(chance,4))))
            log['dedupe_entries']+=1
        return out
    s2=re.sub(r'(?s)<spoil>.*?</spoil>',fix_spoil,s)
    if s2!=s: wr(f,s2)
# ---------- 3. recipes (sealed S armor 656-679, Draconic Bow 774/775 -> aCis) ----------
acr={}
for m in re.finditer(r'<recipe [^>]*id="(\d+)" material="([^"]*)"',open(AC+'recipes.xml',encoding='utf-8').read()):
    acr[int(m[1])]={int(a.split('-')[0]):int(a.split('-')[1]) for a in m[2].split(';')}
f=WT+'Recipes.xml'; s=rd(f); nl='\r\n' if '\r\n' in s else '\n'
for rid in list(range(656,680))+[774,775]:
    m=re.search(r'<item id="%d" .*?</item>'%rid,s,re.S); blk=m[0]
    cur={int(a):int(b) for a,b in re.findall(r'<ingredient id="(\d+)" count="(\d+)"',blk)}
    tgt=acr[rid]
    if cur==tgt: continue
    new=blk
    for a,b in cur.items():
        if a not in tgt:
            new=re.sub(r'[ \t]*<ingredient id="%d" count="\d+" />[^\n]*\n'%a,'',new,count=1); log['recipe_ing_removed']+=1
        elif tgt[a]!=b:
            new=re.sub(r'(<ingredient id="%d" count=")\d+(")'%a,lambda mm: mm[1]+str(tgt[a])+mm[2],new,count=1); log['recipe_ing_qty']+=1
    for a,b in tgt.items():
        if a not in cur:
            ind=re.search(r'([ \t]*)<ingredient ',blk)[1]
            new=re.sub(r'([ \t]*)<production ',lambda mm: ind+'<ingredient id="%d" count="%d" />'%(a,b)+nl+mm[0],new,count=1); log['recipe_ing_added']+=1
    s=s.replace(blk,new); log['recipes_changed']+=1
    report.append(('recipe',rid,cur,tgt))
wr(f,s)
json.dump(report,open('/tmp/apply_report.json','w'))
print(dict(log))
