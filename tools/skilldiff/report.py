#!/usr/bin/env python3
"""Builds a markdown report from diff.json. Usage: report.py <diff.json> <skills.json> <out.md>"""
import json, sys, collections

KEY = {445: 'Mirage', 110: 'Ultimate Defense', 402: 'Arrest', 101: 'Stun Shot', 92: 'Shield Stun', 100: 'Stun Attack', 260: 'Hammer Crush',
       1069: 'Sleep', 1056: 'Cancellation', 344: 'Lethal Blow', 263: 'Deadly Blow', 30: 'Backstab', 321: 'Blinding Blow', 122: 'Hex',
       1246: 'Seal of Silence', 1247: 'Seal of Scourge', 1248: 'Seal of Suspension', 1213: 'Seal of Mirage', 1096: 'Seal of Chaos',
       1108: 'Seal of Flame', 1160: 'Slow', 1164: 'Curse Weakness', 1170: 'Anchor', 1201: 'Dryad Root', 1206: 'Wind Shackle', 1366: 'Seal of Despair',
       1336: 'Curse of Doom', 1337: 'Curse of Abyss', 1343: 'Dark Vortex', 1263: 'Curse Gloom', 1064: 'Silence', 1049: 'Requiem', 1034: 'Repose',
       406: 'Angelic Icon', 176: 'Frenzy', 139: 'Guts', 420: 'Zealot', 1427: 'Flames of Invincibility', 1418: 'Celestial Shield', 1410: 'Salvation',
       361: 'Shield Bash', 452: 'Shock Stomp', 115: 'Power Break', 116: 'Howl', 1059: 'Empower', 1062: 'Berserker Spirit', 1086: 'Haste', 1204: 'Wind Walk',
       1240: 'Guidance', 1242: 'Death Whisper', 1268: 'Vampiric Rage', 1035: 'Mental Shield', 1388: 'Greater Might', 1389: 'Greater Shield',
       1217: 'Greater Heal', 1219: 'Greater Group Heal', 1401: 'Major Heal', 1402: 'Major Group Heal', 1011: 'Heal', 58: 'Elemental Heal',
       65: 'Horror', 12: 'Switch', 102: 'Entangle', 1272: 'Word of Fear', 1400: 'Turn Undead', 1381: 'Mass Fear', 1169: 'Curse Fear',
       1183: 'Freezing Shackle', 1184: 'Ice Bolt', 1236: 'Frost Bolt', 1230: 'Prominence', 1239: 'Hurricane', 1235: 'Hydro Blast', 1265: 'Solar Flare'}


def fmt(v):
    if isinstance(v, list):
        return ', '.join(v) if v else '—'
    return '—' if v is None else str(v)


def main():
    d = json.load(open(sys.argv[1]))
    sk = json.load(open(sys.argv[2]))
    diffs = d['skillDiffs']
    owners = d['owners']
    L = []
    w = L.append
    w('# Скиллы: Mobius против aCis 409\n')
    pl = [x for x in diffs if x['player']]
    base = [x for x in pl if x['lvl'] < 100]
    ench = [x for x in pl if x['lvl'] > 100]
    w('Записей (скилл+уровень): aCis %d, Mobius %d. Только в aCis: %d, только в Mobius: %d.\n' % (len(sk['acis']), len(sk['mobius']), len(d['onlyAcis']), len(d['onlyMobius'])))
    w('Скиллов игроков (есть в деревьях классов): %d, из них с расхождениями: %d (базовые уровни: %d).\n' % (
        len(d['playerSkills']), len({x['id'] for x in pl}), len({x['id'] for x in base})))
    w('## Расхождения по полям (скиллы игроков)\n')
    w('| Поле | Скиллов | Уровней (база) | Уровней (заточка) | Не игроки, уровней |')
    w('|---|---|---|---|---|')
    fields = collections.OrderedDict()
    for x in diffs:
        fields.setdefault(x['field'], [set(), 0, 0, 0])
        r = fields[x['field']]
        if x['player']:
            r[0].add(x['id'])
            if x['lvl'] < 100:
                r[1] += 1
            else:
                r[2] += 1
        else:
            r[3] += 1
    for f, r in sorted(fields.items(), key=lambda i: -len(i[1][0])):
        w('| %s | %d | %d | %d | %d |' % (f, len(r[0]), r[1], r[2], r[3]))
    w('\n## По классам (скиллов с расхождениями среди изучаемых классом)\n')
    per = collections.Counter()
    ids = {x['id'] for x in base}
    for sid in ids:
        for c in owners.get(str(sid), []):
            per[c] += 1
    w('| Класс | Скиллов |')
    w('|---|---|')
    for c, n in per.most_common():
        w('| %s | %d |' % (c, n))
    w('\n## Ключевые PvP и боевые скиллы\n')
    w('Вердикт: «спорно» = L2jBrasil согласен с Mobius, правка не делалась; «aCis» = расхождение осталось (другая механика в движке или поле не правится автоматически).\n')
    w('| Скилл | Поле | Уровни | aCis | Mobius | Вердикт |')
    w('|---|---|---|---|---|---|')
    grp = collections.OrderedDict()
    for x in base:
        if x['id'] in KEY:
            k = (x['id'], x['field'], fmt(x['acis']), fmt(x['mobius']), 'спорно' if x.get('verdict') == 'disputed' else 'aCis')
            grp.setdefault(k, []).append(x['lvl'])
    for (sid, f, va, vm, vd), lv in sorted(grp.items(), key=lambda i: (i[0][0], i[0][1])):
        lvs = '%d–%d' % (min(lv), max(lv)) if len(lv) > 1 else str(lv[0])
        w('| %s (%d) | %s | %s | %s | %s | %s |' % (KEY[sid], sid, f, lvs, va[:60], vm[:60], vd))
    w('\n## Деревья классов\n')
    tc = collections.Counter(x['kind'] for x in d['treeDiffs'])
    w('Расхождений: ' + ', '.join('%s %d' % kv for kv in tc.items()) + '.\n')
    w('| Класс | Скилл | Что | aCis | Mobius |')
    w('|---|---|---|---|---|')
    for x in d['treeDiffs']:
        if x['kind'] in ('only_acis', 'only_mobius', 'minLvl'):
            w('| %s | %s | %s | %s | %s |' % (x['class'], x['skill'], x['kind'], json.dumps(x['acis']), json.dumps(x['mobius'])))
    w('\n## Заточка скиллов\n')
    ec = collections.Counter(x['kind'] for x in d['enchantDiffs'])
    w('Расхождений: ' + ', '.join('%s %d' % kv for kv in ec.items()) + '.\n')
    open(sys.argv[3], 'w').write('\n'.join(L) + '\n')
    print('report', sys.argv[3], len(L), 'lines')


if __name__ == "__main__":
    main()
