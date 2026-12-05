#!/usr/bin/env python3
"""Quest walkthrough YAMLs (user's aCis bot data; ids verified equal to Mobius) -> walk.tsv for WalkBot.java.
usage: walkgen.py YAML_DIR OUT.tsv
Lines: Q qid name class level   |   S qid idx sid type cf ct npc npcxyz bypass via mobs drops give take mobxyz equip dmgskill ctrlskill optional
"""
import glob, sys, yaml
YD, OUT = sys.argv[1:3]
def xyz(d): return '%d:%d:%d' % (d['x'], d['y'], d['z']) if d and d.get('x') is not None else '-'
def il(l): return ','.join('%d:%d' % (i['id'], i.get('count', 1) or 1) for i in (l or []) if isinstance(i, dict) and 'id' in i) or '-'
def req(p):
    if not isinstance(p, dict): return '-'
    r = []
    for k in ('must_have_items', 'required_items'):
        for i in p.get(k) or []:
            if isinstance(i, dict) and 'id' in i: r.append('%d:%d' % (i['id'], i.get('count', 1) or 1))
            elif isinstance(i, int): r.append('%d:1' % i)
    if isinstance(p.get('min_adena'), int): r.append('57:%d' % p['min_adena'])
    return ','.join(r) or '-'
out = []
for f in sorted(glob.glob(YD + '/q*.yaml')):
    q = yaml.safe_load(open(f))
    npcs = {n['id']: n for n in q.get('npcs', [])}; mobs = {m['id']: m for m in q.get('mobs', [])}
    lv = [q.get('min_level', 1)]
    for s in q['steps']:
        if s['type'] == 'other': continue
        p = s.get('prerequisites') or {}
        if isinstance(p, dict) and isinstance(p.get('min_level'), int): lv.append(p['min_level'])
    level = max(lv) + 1
    out.append('\t'.join(map(str, ['Q', q['quest_id'], q['name'], q['source_class_ids'][0], level])))
    for i, s in enumerate(q['steps']):
        n = npcs.get(s.get('npc_id'), {}); sp = (n.get('spawns') or [None])[0]
        p = s.get('prerequisites') or {}
        mx = s.get('hunt_approach') or (s.get('script_spawn_points') or [None])[0]
        if not mx:
            for m in s.get('mob_ids') or []:
                ms = (mobs.get(m, {}).get('spawns') or [None])[0]
                if ms: mx = ms; break
        eq = (p.get('equipped_right_hand_item_id') or p.get('equipped_item_id') or p.get('right_hand_item_id') or (p.get('equipped_any_of') or [None])[0] or '-') if isinstance(p, dict) else '-'
        via = list(s.get('dialog_via') or []) + [x for x in (s.get('dialog_sequence') or []) if x != s.get('dialog_bypass')]
        out.append('\t'.join(map(str, ['S', q['quest_id'], i, s['id'], s['type'], s.get('cond_from'), s.get('cond_to'), s.get('npc_id') or '-', xyz(sp),
            s.get('dialog_bypass') or '-', ','.join(via) or '-', ','.join(map(str, s.get('mob_ids') or [])) or '-', il(s.get('drop_items')), il(s.get('give_items')), il(s.get('take_items')),
            xyz(mx), eq, s.get('required_damage_skill_id') or '-', s.get('opening_control_skill_id') or '-', int(bool(s.get('optional')) or (isinstance(p, dict) and isinstance(p.get('max_level'), int) and p['max_level'] < level)), req(p)])))
open(OUT, 'w').write('\n'.join(out) + '\n')
print(sum(l[0] == 'Q' for l in out), 'quests', sum(l[0] == 'S' for l in out), 'steps')
