#!/usr/bin/env python3
"""Saga quests 70-100 (Mobius AbstractSagaQuest) -> walk.tsv lines for WalkBot (same format as walkgen.py).
The step list follows AbstractSagaQuest.onEvent/onTalk/onKill/giveHalishaMark. usage: sagagen.py MOBIUS_QUEST_DIR SPAWN_DIR >> walk.tsv
Req items ending in 'f' are GM-supplied even when registered as quest items (items the player brings from outside the saga)."""
import glob, os, re, sys
QD, SD = sys.argv[1:3]
locs = {}
for f in glob.glob(SD + '/**/*.xml', recursive=True):
    for m in re.finditer(r'<npc id="(\d+)" x="(-?\d+)" y="(-?\d+)" z="(-?\d+)"', open(f, errors='replace').read()): locs.setdefault(int(m[1]), '%s:%s:%s' % (m[2], m[3], m[4]))
def arr(src, name):
    m = re.search(name + r'\s*=\s*new int\[\]\s*\{([^}]*)\}', src)
    return [int(v.strip(), 0) for v in m[1].split(',') if v.strip()] if m else []
out = []
for qid in range(70, 101):
    f = glob.glob(QD + '/Q%05d_*/Q*.java' % qid)
    if not f: continue
    src = open(f[0]).read(); n, it, mob, x, y, z = arr(src, '_npc'), arr(src, '_items'), arr(src, '_mob'), arr(src, '_x'), arr(src, '_y'), arr(src, '_z')
    name = re.search(r'super\(\d+,\s*"([^"]*)"', src)[1]; prev = arr(src, '_prevClass')[0]
    out.append('\t'.join(map(str, ['Q', qid, name, prev, 76])))
    L = lambda i: locs.get(n[i], '-')
    req3 = '%d:1f' % it[0] + (',%d:1f' % it[11] if it[11] else '')
    S = [  # sid type cf ct npc npcxyz bypass via mobs drops give take mobxyz equip dmg ctrl optional req
        ('accept', 'event', 'created', 1, n[0], L(0), 'accept', '0-1', '-', '-', '%d:1' % it[10], '-', '-', '-'),
        ('npc2_first', 'event', 1, 2, n[2], L(2), '2-1', '-', '-', '-', '-', '-', '-', '-'),
        ('npc1_recipe', 'event', 2, 3, n[1], L(1), '1-3', '-', '-', '-', '-', '-', '-', '-'),
        ('npc1_ice_crystal', 'deliver', 3, 4, n[1], L(1), '1-4', '-', '-', '-', '%d:1' % it[1], '%d:1' % it[0], '-', req3),
        ('npc2_second', 'event', 4, 5, n[2], L(2), '2-2', '-', '-', '-', '%d:1' % it[4], '%d:1' % it[1], '-', '-'),
        ('tablet1', 'event', 5, 6, n[5], L(5), '5-1', '-', '-', '-', '-', '%d:1' % it[4], '-', '-'),
        ('guardian_angels', 'kill', 6, 7, '-', '-', '-', '-', '27214,27215,27216', '%d:1' % it[5], '-', '-', '94000:-88900:-3792', '-'),
        ('tablet2', 'event', 7, 8, n[6], L(6), '6-1', '-', '-', '-', '-', '%d:1' % it[5], '-', '-'),
        ('tablet3_spawn', 'event', 8, 8, n[7], L(7), '7-1', '-', '-', '-', '-', '-', '-', '-'),
        ('mob1', 'kill', 8, 9, '-', '-', '-', '-', str(mob[0]), '%d:1' % it[6], '-', '-', '%d:%d:%d' % (x[0], y[0], z[0]), '-'),
        ('tablet3', 'event', 9, 10, n[7], L(7), '7-2', '-', '-', '-', '-', '%d:1' % it[6], '-', '-'),
        ('npc3_first', 'event', 10, 11, n[3], L(3), '3-6', '3-5', '-', '-', '-', '-', '-', '-'),
        ('npc3_divine_stone', 'event', 11, 13, n[3], L(3), '3-8', '3-7', '-', '-', '%d:1' % it[7], '%d:1' % it[2], '-', '%d:1f' % it[2]),
        ('tablet4', 'event', 13, 14, n[8], L(8), '8-1', '-', '-', '-', '-', '%d:1' % it[7], '-', '-'),
        ('npc11', 'event', 14, 15, n[11], L(11), '11-9', '-', '-', '-', '-', '-', '-', '-'),
        ('halisha', 'kill', 15, 16, '-', '-', '-', '-', '21646,%d' % mob[1], '%d:1' % it[8], '-', '-', '-', '%d:699f' % it[3]),
        ('tablet5', 'event', 16, 17, n[9], L(9), '9-1', '-', '-', '-', '-', '%d:1' % it[8], '-', '-'),
        ('tablet6_spawn', 'event', 17, 17, n[10], L(10), '10-1', '-', '-', '-', '-', '-', '-', '-'),
        ('mob3', 'kill', 17, 18, '-', '-', '-', '-', str(mob[2]), '-', '-', '-', '%d:%d:%d' % (x[1], y[1], z[1]), '-'),
        ('tablet6', 'event', 18, 19, n[10], L(10), '10-2', '-', '-', '-', '-', '%d:1' % it[9], '-', '-'),
        ('finish', 'deliver', 19, 'completed', n[0], L(0), '0-2', '-', '-', '-', '6622:1', '-', '-', '-'),
    ]
    for i, s in enumerate(S):
        sid, typ, cf, ct, npc, nx, byp, via, mobs, drops, give, take, mx, req = s
        out.append('\t'.join(map(str, ['S', qid, i, sid, typ, cf, ct, npc, nx, byp, via, mobs, drops, give, take, mx, '-', '-', '-', 0, req])))
print('\n'.join(out))
