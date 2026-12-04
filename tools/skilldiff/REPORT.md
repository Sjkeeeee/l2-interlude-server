# Аудит скиллов: Mobius и aCis 409 (T-14)

## Итог
- 622 скилла игроков, то есть все, что есть в деревьях классов. Расхождения с aCis до правок были у 388–414 из них, после правок осталось 292 (по базовым уровням 227).
- В Mobius поправлено 5 пачек, в каждой правились только значения:
  1. reuse (19 скиллов), effectRange (18), castTime (6), castRange (1). Пример: Mirage reuse 300 → 600 с.
  2. power (33), шанс прохождения (21), длительность эффектов (28). Arrest: шанс 70%, 8 с. Shackle: 80%, 10 с. Horror: шанс 80%. Entangle: 60 с. Greater Heal и Greater Group Heal: сила снижена до aCis, в Mobius было примерно ×1.5. Sword Symphony: 20 с. Seal of Mirage, Betray, Erase и другие.
  3. Сумма MP (38), magicLevel (35), радиус (30).
  4. Статы баффов и дебаффов (26 скиллов): Song of Renewal, Siren's Dance, Clarity, Magnus' Chant, Slow, Seal of Slow, Mass Slow, Magical Backfire ×3, Quiver of Holding, Spirit of Sagittarius, Lionheart и другие.
  5. Деревья классов: SP у 458 записей и уровень изучения у 10. Правил только там, где L2jBrasil совпадает с aCis.
- Второй источник Interlude: L2jBrasil (GPL-3.0). Если он совпадает с Mobius против aCis, расхождение помечено «спорно» и не правилось. Таких скиллов игроков 125.
- Опечатки aCis оставлены как в Mobius (7 мест): Backstab 22 power 3217 вместо 3271; ench-таблицы 19, 30, 122, 263; 315 lvl 13.
- Заточка скиллов: SP и exp у aCis другие (например, Triple Slash +1: 550k у aCis, 306k у Mobius). L2jBrasil совпадает с Mobius в 7199 записях из 7500, поэтому заточку не трогал.

## Где одной правкой значения не обойтись (движок Mobius устроен иначе)
- Blow и lethal. У aCis это lethal1/lethal2 и baseCritRate, у Mobius эффект Lethal с halfLethal/fullLethal и blowChance. Шансы считаются по-разному: Backstab, Deadly Blow, Blinding Blow, Lethal Blow.
- abnormalLevel и abnormalType: 1520 и 592 уровней. Правила стакания в Mobius другие (heals, Anchor, Mass Fear и т. п.).
- Тогглы. У aCis в time записан период тика, у Mobius расход описан отдельно.
- Signet и Symbol (455–460, 1419–1421) задаются отдельными NPC-эффектами.
- Сила стихий (holyPower, firePower). У aCis значение 1 работает как флаг, у Mobius это величина. Не менял.
- Fell Swoop atkCountMax. aCis прибавляет 1–5, Mobius задаёт 3–7. Не менял.
- Song of Champion: в Mobius нет стата danceMpConsumeRate.
- Divine Inspiration (1405): в Mobius его нет в деревьях классов (124 записи), выдаётся книгой.
- Target type. У aCis AURA и AREA, у Mobius affectScope. 564 уровня, в основном это одно и то же под разными названиями.

## Что осталось (уровни скиллов игроков, база и заточка)
| Поле | aCis (не правилось) | Спорно (L2jBrasil = Mobius) |
|---|---|---|
| funcs | 1549 | 123 |
| abnLevel | 1520 | 81 |
| baseCritRate | 1200 | 2 |
| abnTime | 318 | 829 |
| radius | 35 | 624 |
| abnType | 592 | 6 |
| target | 564 | 0 |
| landRate | 149 | 347 |
| lethal2 | 400 | 43 |
| effectRange | 184 | 230 |
| lethal1 | 316 | 0 |
| mpTotal | 66 | 146 |
| magicLevel | 6 | 181 |
| reuse | 1 | 167 |
| coolTime | 37 | 112 |
| power | 96 | 38 |
| castRange | 0 | 107 |
| castTime | 0 | 100 |
| operate | 6 | 0 |
| hpConsume | 0 | 1 |

Деревья: SP 1017 записей, где L2jBrasil = Mobius (спорно), 161, где не совпадает ни с кем; only_acis 124 (это Divine Inspiration), only_mobius 49.
Заточка: L2jBrasil совпадает с Mobius в sp/exp 7199 записях и в шансах 944; нет в L2jBrasil 300.

# Скиллы: Mobius против aCis 409

Записей (скилл+уровень): aCis 29742, Mobius 29861. Только в aCis: 76, только в Mobius: 195.

Скиллов игроков (есть в деревьях классов): 622, из них с расхождениями: 292 (базовые уровни: 227).

## Расхождения по полям (скиллы игроков)

| Поле | Скиллов | Уровней (база) | Уровней (заточка) | Не игроки, уровней |
|---|---|---|---|---|
| funcs | 142 | 226 | 1446 | 1255 |
| abnLevel | 123 | 295 | 1306 | 518 |
| abnTime | 39 | 367 | 780 | 1010 |
| magicLevel | 34 | 93 | 94 | 2675 |
| radius | 21 | 89 | 570 | 188 |
| target | 19 | 174 | 390 | 1106 |
| mpTotal | 19 | 75 | 137 | 1462 |
| abnType | 19 | 178 | 420 | 470 |
| baseCritRate | 18 | 422 | 780 | 51 |
| effectRange | 14 | 114 | 300 | 864 |
| landRate | 12 | 106 | 390 | 297 |
| power | 10 | 10 | 124 | 133 |
| lethal2 | 9 | 116 | 327 | 0 |
| reuse | 8 | 48 | 120 | 678 |
| lethal1 | 7 | 106 | 210 | 0 |
| operate | 6 | 6 | 0 | 455 |
| castRange | 5 | 17 | 90 | 735 |
| coolTime | 4 | 59 | 90 | 23 |
| castTime | 3 | 40 | 60 | 228 |
| hpConsume | 1 | 1 | 0 | 9 |
| blowChance | 0 | 0 | 0 | 13 |

## По классам (скиллов с расхождениями среди изучаемых классом)

| Класс | Скиллов |
|---|---|
| Overlord | 16 |
| Gladiator | 13 |
| Prophet | 12 |
| Warlord | 12 |
| Elven Elder | 11 |
| Treasure Hunter | 11 |
| Plains Walker | 11 |
| Bishop | 10 |
| Silver Ranger | 9 |
| Temple Knight | 9 |
| Tyrant | 9 |
| Dark Avenger | 9 |
| Paladin | 9 |
| Shillien Knight | 9 |
| Necromancer | 9 |
| Destroyer | 9 |
| Elemental Summoner | 9 |
| Phantom Summoner | 9 |
| Warlock | 9 |
| Soultaker | 9 |
| Dominator | 9 |
| Abyss Walker | 8 |
| Cleric | 8 |
| Cardinal | 8 |
| Duelist | 8 |
| Wind Rider | 8 |
| Elven Oracle | 7 |
| Shillien Elder | 7 |
| Elven Scout | 7 |
| Sword Singer | 7 |
| Sorcerer | 7 |
| Spellhowler | 7 |
| Spellsinger | 7 |
| Spectral Master | 7 |
| Adventurer | 7 |
| Dreadnought | 7 |
| Eva's Saint | 7 |
| Ghost Hunter | 7 |
| Grand Khavatari | 7 |
| Hierophant | 7 |
| Phoenix Knight | 7 |
| Shillen Saint | 7 |
| Hawkeye | 6 |
| Dark Wizard | 6 |
| Elven Wizard | 6 |
| Human Wizard | 6 |
| Orc Shaman | 6 |
| Doomcryer | 6 |
| Storm Screamer | 6 |
| Elemental Master | 6 |
| Eva's Templar | 6 |
| Fortune Seeker | 6 |
| Hell Knight | 6 |
| Sword Muse | 6 |
| Titan | 6 |
| Shillien Oracle | 5 |
| Elf Knight | 5 |
| Phantom Ranger | 5 |
| Mystic Muse | 5 |
| Arcana Lord | 5 |
| Ghost Sentinel | 5 |
| Maestro | 5 |
| Moonlight Sentinel | 5 |
| Sagittarius | 5 |
| Shillien Templar | 5 |
| Assassin | 4 |
| Rogue | 4 |
| Knight | 4 |
| Bounty Hunter | 4 |
| Warcryer | 4 |
| Warrior | 4 |
| Orc Raider | 4 |
| Archmage | 4 |
| Spectral Dancer | 4 |
| Palus Knight | 3 |
| Monk | 3 |
| Orc Fighter | 3 |
| Bladedancer | 3 |
| Warsmith | 3 |
| Elf Fighter | 2 |
| Orc Mystic | 2 |
| Dark Fighter | 1 |
| Human Fighter | 1 |
| Dark Mystic | 1 |
| Elven Mystic | 1 |
| Human Mystic | 1 |
| Artisan | 1 |
| Scavenger | 1 |

## Ключевые PvP и боевые скиллы

Вердикт: «спорно» = L2jBrasil согласен с Mobius, правка не делалась; «aCis» = расхождение осталось (другая механика в движке или поле не правится автоматически).

| Скилл | Поле | Уровни | aCis | Mobius | Вердикт |
|---|---|---|---|---|---|
| Switch (12) | landRate | 1–14 | 150 | 80 | спорно |
| Switch (12) | reuse | 1–14 | 22000 | 12000 | спорно |
| Backstab (30) | baseCritRate | 1–37 | 15 | 20 | aCis |
| Backstab (30) | lethal1 | 1–37 | 7 | 1 | aCis |
| Backstab (30) | lethal2 | 1–37 | — | 4 | aCis |
| Backstab (30) | power | 22 | 3217 | 3271 | aCis |
| Elemental Heal (58) | power | 13 | 171 | 172 | спорно |
| Horror (65) | abnLevel | 4–6 | 1 | 2 | aCis |
| Horror (65) | abnLevel | 7–9 | 1 | 3 | aCis |
| Horror (65) | abnLevel | 10–13 | 1 | 4 | aCis |
| Horror (65) | abnTime | 1–13 | 20 | 10 | спорно |
| Shield Stun (92) | coolTime | 1–52 | 400 | 300 | спорно |
| Stun Shot (101) | effectRange | 1–40 | 1300 | 1400 | спорно |
| Hammer Crush (260) | baseCritRate | 1–37 | 15 | — | aCis |
| Deadly Blow (263) | lethal1 | 1–37 | 5 | — | aCis |
| Deadly Blow (263) | lethal2 | 1–37 | — | 5 | aCis |
| Blinding Blow (321) | lethal1 | 1–10 | 4 | 1 | aCis |
| Blinding Blow (321) | lethal2 | 1–9 | 0 | 4 | aCis |
| Blinding Blow (321) | lethal2 | 10 | 1 | 4 | aCis |
| Lethal Blow (344) | baseCritRate | 1 | 15 | 10 | aCis |
| Lethal Blow (344) | lethal1 | 1 | 5 | 2 | aCis |
| Lethal Blow (344) | lethal2 | 1 | 2 | 8 | aCis |
| Zealot (420) | funcs | 1 | add:acccombat:6, add:critrate:33, add:runspd:10, mul:critdmg | add:acccombat:6, add:critrate:33, add:runspd:10, mul:critdmg | aCis |
| Zealot (420) | funcs | 2 | add:acccombat:6, add:critrate:66, add:runspd:20, mul:critdmg | add:acccombat:6, add:critrate:66, add:runspd:20, mul:critdmg | aCis |
| Mirage (445) | mpTotal | 1 | 63 | 43 | спорно |
| Shock Stomp (452) | abnLevel | 1–5 | 2 | 1 | aCis |
| Shock Stomp (452) | coolTime | 1–5 | — | 720 | aCis |
| Shock Stomp (452) | radius | 1–5 | — | 200 | aCis |
| Mental Shield (1035) | funcs | 1 | sub:derangementvuln:20, sub:rootvuln:20, sub:sleepvuln:20 | — | aCis |
| Mental Shield (1035) | funcs | 2 | sub:derangementvuln:30, sub:rootvuln:30, sub:sleepvuln:30 | — | aCis |
| Mental Shield (1035) | funcs | 3 | sub:derangementvuln:40, sub:rootvuln:40, sub:sleepvuln:40 | — | aCis |
| Mental Shield (1035) | funcs | 4 | sub:derangementvuln:50, sub:rootvuln:50, sub:sleepvuln:50 | — | aCis |
| Requiem (1049) | funcs | 1–14 | sub:aggression:100000 | — | aCis |
| Requiem (1049) | target | 1–14 | AURA | AREA | aCis |
| Sleep (1069) | abnTime | 1–42 | 15 | 30 | спорно |
| Sleep (1069) | landRate | 1–42 | 70 | 80 | спорно |
| Haste (1086) | magicLevel | 1 | 44 | — | спорно |
| Haste (1086) | magicLevel | 2 | 52 | — | спорно |
| Seal of Chaos (1096) | landRate | 1–16 | 40 | 60 | спорно |
| Seal of Flame (1108) | magicLevel | 1 | 48 | — | спорно |
| Seal of Flame (1108) | magicLevel | 2 | 56 | — | спорно |
| Seal of Flame (1108) | magicLevel | 3 | 68 | — | спорно |
| Seal of Flame (1108) | magicLevel | 4 | 74 | — | спорно |
| Curse Fear (1169) | abnTime | 1–14 | 20 | 10 | спорно |
| Curse Fear (1169) | magicLevel | 1 | 14 | 40 | спорно |
| Curse Fear (1169) | magicLevel | 2 | 20 | 44 | спорно |
| Curse Fear (1169) | magicLevel | 3 | 25 | 48 | спорно |
| Curse Fear (1169) | magicLevel | 4 | 30 | 52 | спорно |
| Curse Fear (1169) | magicLevel | 5 | 35 | 56 | спорно |
| Curse Fear (1169) | magicLevel | 6 | 40 | 58 | спорно |
| Curse Fear (1169) | magicLevel | 7 | 44 | 60 | спорно |
| Curse Fear (1169) | magicLevel | 8 | 48 | 62 | спорно |
| Curse Fear (1169) | magicLevel | 9 | 52 | 64 | спорно |
| Curse Fear (1169) | magicLevel | 10 | 56 | 66 | спорно |
| Curse Fear (1169) | magicLevel | 11 | 58 | 68 | спорно |
| Curse Fear (1169) | magicLevel | 12 | 60 | 70 | спорно |
| Curse Fear (1169) | magicLevel | 13 | 62 | 72 | спорно |
| Curse Fear (1169) | magicLevel | 14 | 64 | 74 | спорно |
| Anchor (1170) | abnLevel | 1–13 | — | 1 | aCis |
| Anchor (1170) | abnType | 1–13 | — | PARALYZE | aCis |
| Anchor (1170) | castTime | 1–13 | 4000 | 6000 | спорно |
| Anchor (1170) | reuse | 1–2 | 120000 | 180000 | спорно |
| Ice Bolt (1184) | funcs | 1–6 | mul:runspd:0.7 | mul:runspd:0.8 | спорно |
| Seal of Mirage (1213) | abnTime | 1–13 | 30 | 20 | спорно |
| Greater Heal (1217) | abnLevel | 1–3 | 2 | 1 | aCis |
| Greater Heal (1217) | abnLevel | 4–7 | 3 | 1 | aCis |
| Greater Heal (1217) | abnLevel | 8–14 | 4 | 1 | aCis |
| Greater Heal (1217) | abnLevel | 15–22 | 5 | 1 | aCis |
| Greater Heal (1217) | abnLevel | 23–31 | 6 | 1 | aCis |
| Greater Heal (1217) | abnLevel | 32–33 | 7 | 1 | aCis |
| Greater Group Heal (1219) | abnLevel | 4–8 | 2 | 1 | aCis |
| Greater Group Heal (1219) | abnLevel | 9–13 | 3 | 1 | aCis |
| Greater Group Heal (1219) | abnLevel | 14–26 | 4 | 1 | aCis |
| Greater Group Heal (1219) | abnLevel | 27–33 | 5 | 1 | aCis |
| Word of Fear (1272) | abnTime | 1–13 | 20 | 10 | спорно |
| Curse of Abyss (1337) | abnTime | 1 | 120 | 30 | спорно |
| Dark Vortex (1343) | abnType | 1 | MULTI_DEBUFF | MULTI_DEBUFF_UNHOLY | aCis |
| Dark Vortex (1343) | funcs | 1 | sub:darkres:30 | sub:acccombat:6, sub:darkres:30 | aCis |
| Seal of Despair (1366) | funcs | 1 | basemul:critrate:-0.3, mul:critdmg:0.7, mul:mdef:0.7, mul:pa | mul:critdmg:0.7, mul:critrate:0.7, mul:mdef:0.7, mul:patk:0. | aCis |
| Mass Fear (1381) | abnLevel | 1–5 | 1 | — | спорно |
| Mass Fear (1381) | abnTime | 1–5 | 20 | — | aCis |
| Mass Fear (1381) | abnType | 1–5 | TURN_FLEE | — | спорно |
| Turn Undead (1400) | abnTime | 1–10 | 20 | — | aCis |
| Salvation (1410) | abnLevel | 1 | 1 | 2 | aCis |
| Celestial Shield (1418) | funcs | 1 | — | set:debuffimmunity:1, sub:cancelvuln:100 | aCis |

## Деревья классов

Расхождений: only_mobius 49, only_acis 124, sp 1178.

| Класс | Скилл | Что | aCis | Mobius |
|---|---|---|---|---|
| Human Fighter | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Human Fighter | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Human Fighter | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Human Fighter | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Gladiator | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Gladiator | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Warlord | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Warlord | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Paladin | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Paladin | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Dark Avenger | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Dark Avenger | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Treasure Hunter | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Treasure Hunter | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Hawkeye | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Hawkeye | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Human Mystic | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Human Mystic | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Human Mystic | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Human Mystic | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Sorcerer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Sorcerer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Necromancer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Necromancer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Warlock | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Warlock | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Bishop | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Bishop | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Prophet | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Prophet | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Elf Fighter | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Elf Fighter | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Elf Fighter | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Elf Fighter | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Temple Knight | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Temple Knight | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Sword Singer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Sword Singer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Plains Walker | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Plains Walker | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Silver Ranger | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Silver Ranger | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Elven Mystic | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Elven Mystic | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Elven Mystic | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Elven Mystic | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Spellsinger | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Spellsinger | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Elemental Summoner | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Elemental Summoner | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Elven Elder | 1401-11 | only_mobius | null | {"minLvl": 74, "sp": 1100000, "auto": false, "items": []} |
| Elven Elder | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Elven Elder | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Dark Fighter | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Dark Fighter | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Dark Fighter | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Dark Fighter | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Shillien Knight | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Shillien Knight | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Bladedancer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Bladedancer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Abyss Walker | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Abyss Walker | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Phantom Ranger | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Phantom Ranger | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Dark Mystic | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Dark Mystic | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Dark Mystic | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Dark Mystic | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Spellhowler | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Spellhowler | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Phantom Summoner | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Phantom Summoner | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Shillien Elder | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Shillien Elder | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Orc Fighter | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Orc Fighter | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Orc Fighter | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Orc Fighter | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Destroyer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Destroyer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Tyrant | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Tyrant | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Orc Mystic | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Orc Mystic | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Orc Mystic | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Orc Mystic | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Overlord | 260-36 | only_mobius | null | {"minLvl": 74, "sp": 810000, "auto": false, "items": []} |
| Overlord | 260-37 | only_mobius | null | {"minLvl": 74, "sp": 810000, "auto": false, "items": []} |
| Overlord | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Overlord | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Warcryer | 260-36 | only_mobius | null | {"minLvl": 74, "sp": 810000, "auto": false, "items": []} |
| Warcryer | 260-37 | only_mobius | null | {"minLvl": 74, "sp": 810000, "auto": false, "items": []} |
| Warcryer | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Warcryer | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Dwarven Fighter | 1368-1 | only_mobius | null | {"minLvl": 5, "sp": 0, "auto": false, "items": [["7609", "2000"]]} |
| Dwarven Fighter | 1368-2 | only_mobius | null | {"minLvl": 20, "sp": 0, "auto": false, "items": [["7609", "4000"]]} |
| Dwarven Fighter | 1368-3 | only_mobius | null | {"minLvl": 28, "sp": 0, "auto": false, "items": [["7609", "6000"]]} |
| Dwarven Fighter | 1368-4 | only_mobius | null | {"minLvl": 36, "sp": 0, "auto": false, "items": [["7609", "10000"]]} |
| Dwarven Fighter | 1368-5 | only_mobius | null | {"minLvl": 43, "sp": 0, "auto": false, "items": [["7609", "10000"]]} |
| Dwarven Fighter | 1368-6 | only_mobius | null | {"minLvl": 49, "sp": 0, "auto": false, "items": [["7609", "10000"]]} |
| Dwarven Fighter | 1368-7 | only_mobius | null | {"minLvl": 55, "sp": 0, "auto": false, "items": [["7609", "20000"]]} |
| Dwarven Fighter | 1368-8 | only_mobius | null | {"minLvl": 62, "sp": 0, "auto": false, "items": [["7609", "20000"]]} |
| Dwarven Fighter | 1405-1 | only_mobius | null | {"minLvl": 52, "sp": 0, "auto": false, "items": [["8618", "1"]]} |
| Dwarven Fighter | 1405-2 | only_mobius | null | {"minLvl": 61, "sp": 0, "auto": false, "items": [["8619", "1"]]} |
| Dwarven Fighter | 1405-3 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8620", "1"]]} |
| Dwarven Fighter | 1405-4 | only_mobius | null | {"minLvl": 76, "sp": 0, "auto": false, "items": [["8621", "1"]]} |
| Bounty Hunter | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Bounty Hunter | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Warsmith | 1405-1 | only_acis | {"minLvl": 52, "sp": -1, "auto": false} | null |
| Warsmith | 1405-2 | only_acis | {"minLvl": 61, "sp": -1, "auto": false} | null |
| Duelist | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Duelist | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Dreadnought | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Dreadnought | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Phoenix Knight | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Phoenix Knight | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Hell Knight | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Hell Knight | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Sagittarius | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Sagittarius | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Adventurer | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Adventurer | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Archmage | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Archmage | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Soultaker | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Soultaker | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Arcana Lord | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Arcana Lord | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Cardinal | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Cardinal | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Hierophant | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Hierophant | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Eva's Templar | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Eva's Templar | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Sword Muse | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Sword Muse | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Wind Rider | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Wind Rider | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Moonlight Sentinel | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Moonlight Sentinel | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Mystic Muse | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Mystic Muse | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Elemental Master | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Elemental Master | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Eva's Saint | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Eva's Saint | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Shillien Templar | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Shillien Templar | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Spectral Dancer | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Spectral Dancer | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Ghost Hunter | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Ghost Hunter | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Ghost Sentinel | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Ghost Sentinel | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Storm Screamer | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Storm Screamer | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Spectral Master | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Spectral Master | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Shillen Saint | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Shillen Saint | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Titan | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Titan | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Grand Khavatari | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Grand Khavatari | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Dominator | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Dominator | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Doomcryer | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Doomcryer | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Fortune Seeker | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Fortune Seeker | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Maestro | 1405-3 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |
| Maestro | 1405-4 | only_acis | {"minLvl": 76, "sp": -1, "auto": false} | null |

## Заточка скиллов

Расхождений: sp 7500, exp 7500, rates 14490, only_acis 60, only_mobius 61.

