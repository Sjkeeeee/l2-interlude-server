# Этап 2, часть 1: боевые формулы и ключевые скиллы Interlude — сверка с aCis rev 409

База: `main` на `f92b6c62`. Эталон: aCis rev 409 (`55ff8a4e`, локальная копия `/workspace/l2-audit/acis-409`). Напрямую сравнивались исходники `Formulas.java`, обработчики скиллов и эффектов и XML скиллов.

## Что проверялось

- Физический урон: автоатака, скиллы, соулшоты, PvP/PvE, лук/кинжал/древко, криты, blow (`calcBlowSuccess`, `calcBlowDamage`, Backstab), lethal.
- Магический урон: `calcMagicDam`, спиритшоты, `calcMCrit`, провал и половинный урон (`calcMagicSuccess`), урон кубиков, mana burn.
- Попадание, уклонение, щит: `calcHitMiss`, `calcShldUse`, уклонение от физических скиллов.
- Шанс дебаффов: `calcSkillSuccess`/`calcEffectSuccess`/`calcMagicAffected`, модификаторы уровня и статов, ограничения, `debuffVuln`.
- Cancel/Dispel: максимум снимаемых баффов, формула шанса, порядок, исключения.
- Время каста, скорость атаки, откат, сбивание каста (`calcCastBreak`), отражение.
- Регенерация HP/MP/CP и хил (бонус спиритшотов к хилу, Greater Battle Heal, Balance Life).
- Скиллы: Prophecy of Water/Fire/Wind, Chant of Victory, Magnus' Chant, Dance of Siren/Fire/Fury, Song of Wind/Hunter/Vitality, Arcane Power, Frenzy, Zealot, Guts, Cancellation 1056, Sleep/Trance, Anchor/Lightning Strike, Stun Shot/Hammer Crush/Shield Stun, Fear, Silence/Gloom/Curse Weakness, Backstab/Lethal Blow/Deadly Blow, Ultimate Defense, Celestial Shield, Flames of Invincibility, геройские скиллы.

## Совпадает с ретейлом (изменений не потребовалось)

- Автоатака: коэффициент 77, позиционные множители (сзади 1.2 / крит 1.1, сбоку 1.05 / 1.025, спереди 1), крит x2, соулшот x2 к итоговому урону; интервал атаки `500000 / pAtkSpd`.
- Физические скиллы: соулшот 2.04 к P.Atk + `ssBoost`, крит x2.
- Blow: урон совпадает (PvP 70 против 77, позиционные множители, addCritPower); шанс: база x2 x DEX x модификатор x позиция (1.15/1/1.1), потолок 80%, Backstab 100%, Backstab спереди 3%.
- Lethal: формула и правила разницы уровней совпадают.
- Магия: `91 * sqrt(M.Atk) / M.Def * power`, BSS x4 / SPS x2, маг. крит x4, та же схема двойного броска на провал/половинный урон. Mana burn без маг. крита. Воскрешение по WIT.
- Попадание `(90 + 2*diff) * 10` в пределах 300..980. Щит: x3 против лука, x3 при крите, один бросок.
- Шанс дебаффа: структура формулы (CON/MEN `2 - sqrt`, уровень 0.5%/1%, M.Atk `sqrt/M.Def*11`, пределы 1..99).
- Откат скиллов: коэффициент 333.
- Регенерация: CON/MEN и уровень, сидя 1.5, стоя 1.1, бег 0.7.
- Сила хилов 1217/1218/1219 совпадает; Chant of Victory даёт +20% max HP и лечит 20%, как в aCis (через эффект MaxHp).
- Arcane Power: 50 MP/с в обоих датапаках (разные тики, одинаковый итог). Dance of the Siren, Dance of Fire/Fury, Song of Wind/Hunter/Vitality, Frenzy, Zealot, Guts, Ultimate Defense — совпадают.
- Геройские 395/396: значения совпадают (кроме magicLevel, см. ниже).

## Подтверждённые ошибки и исправления

| # | Где | Было в Mobius | aCis rev 409 | Исправление |
|---|-----|---------------|--------------|-------------|
| 1 | `Formulas.java`, урон кубика | `91 * (cubicPower + power) / M.Def` | `91 * power / M.Def` | убрано прибавление силы кубика |
| 2 | `Formulas.java`, `calcAtkSpd` | физические скиллы `* 300` | 333 для магии и физики | `* 333` |
| 3 | `Formulas.java`, `calcMagicSuccess` | `1.3^(уровень цели - уровень)`, резист `MAGIC_SUCCESS_RES` | провал 1%; если цель выше magicLevel + lvlDepend — `1% * 1.166^diff`; +60% при штрафе грейда оружия; потолок 99% | формула перенесена из aCis |
| 4 | `Formulas.java`, Cancel 1056 и другие cancel-скиллы | rate 5 из XML, обратный порядок, в лимит шли только снятые баффы, шанс зависел от magicLevel баффа | список перемешивается, проверяется не больше `max` баффов (неудачные тоже считаются); шанс `(2*(magicLevel скилла - уровень цели) + power + period/120) * cancelVuln`, 25..75; не снимаются Noblesse Blessing, Blessing of Protection, чары удачи/смелости | логика aCis; в XML добавлен `<power>`: 1056 = 80, 3592 = 80, 5113 = 40, 5118 = 40 |
| 5 | Cancel-эффекты других скиллов: 342 Touch of Death, 5042 NPC Dispel Bomb, 5008 песни Фринтезы | rate 25 / 25 / 70 | aCis `EffectCancel`: effectPower 80 / 40 / 20, разница уровней от magicLevel баффа | rate 80 / 40 / 20; для не-cancel скиллов разница уровней считается от magicLevel баффа |
| 6 | `Formulas.java`, шанс дебаффа | `1 + calcStat(DEBUFF_VULN, 1)/100`: база 1 давала лишний +1% | без модификаторов множитель 1.0 | база 0 |
| 7 | 1355/1356/1357 Prophecy, 1363 Chant of Victory, 1414 Victories of Pa'agrio | `<mul stat="debuffVuln">0.9/0.8</mul>` — сопротивление почти не работало | addMul 10 / 20 | `<sub stat="debuffVuln">10/20</sub>` |
| 8 | 1413 Magnus' Chant | `regMp +20`, нет бонуса маг. крита | MP-реген x1.5 в тяжёлой/лёгкой броне, x4 в робе; mCritRate x1.2 | исправлено по aCis |
| 9 | 1069 Sleep | 30 с, шанс 80 | 15 с, power 70 | 15 с, 70 |
| 10 | 1170 Anchor | таблица шанса не использовалась (всегда 20), hitTime 6000, lvlBonusRate 2, откат 180 с на 1-2 уровне | power 20, hitTime 4000, lvlDepend 1, reuse 120000 | исправлено |
| 11 | Fear: 65 Horror, 1092 Fear, 1169 Curse Fear, 1272 Word of Fear | 10 с | aCis `count x time`: 20 с; для 65/1092/1169 на игроках и суммонах вдвое меньше (10 с) | 20 с; половина длительности на playable для 65/1092/1169 в `calcEffectAbnormalTime` |
| 12 | 3590 Silence (крит Infinity Stinger) | 120 с, шанс 5 | 30 с, power 80 | 30 с, 80 |
| 13 | 1375 Heroic Grandeur | откат 300000, радиус 450, lvlBonusRate 1, magicLevel 80 | reuse 1200000, радиус 200, lvlDepend 2, magicLvl 76 | исправлено |
| 14 | 1376 Heroic Dread | откат 300000, радиус 450, lvlBonusRate 2, magicLevel 80 | 1200000, 200, lvlDepend 1, 76 | исправлено |
| 15 | 1374 Heroic Valor | цель CLAN, радиус 600, cancelVuln -100 (полная защита от Cancel) | ALLY, радиус 900, addMul cancelVuln 40 | цель ALLY, радиус 900, cancelVuln -40 |
| 16 | Цели ALLY (клан + альянс) | в Mobius нет типа цели ALLY; баффы Pa'agrio, 1414–1416, 1425–1427, 1374 шли по PARTY_CLAN или CLAN | aCis `TargetAlly`: кастер, члены клана и альянса с суммонами в радиусе; в олимпиаде только кастер | добавлен тип цели `ALLY` (`handlers/skill/targets/Ally.java`), выставлен 20 скиллам с `target="ALLY"` в aCis |
| 17 | Хил со спиритшотами (`Heal.java`) | бонус = MP-расход скилла (BSS x2.4) | aCis `healSps.xml`: поправка по magicLevel, уменьшается при нехватке M.Atk; SPS = 41% поправки | таблица healSps перенесена в `Heal.java` |
| 18 | `calcPhysicalSkillEvasion` | физические дебаффы не уклонялись (Dodge 446) | уклоняются все немагические скиллы | убрано исключение дебаффов |
| 19 | magicLevel геройских 395/396 | -1 | 76 | 76 |

## Осознанно оставлено как есть

- Минимальное время каста магии 550 мс против 500 мс в aCis — отличие ядра, на баланс почти не влияет.
- Сбивание каста: в Mobius каналинг (fusion) не сбивается ударом, в aCis сбивается сразу. Физические касты в Mobius не сбиваются (`breakCast` отменяет только magic/static), как в aCis. Оставлено до отдельной проверки каналинга.
- Bane 1344/1345/1350/1351: в Mobius плоский шанс 40/80 по слотам; в aCis формула cancel с пределами 40..95. На равных уровнях близко; для переделки нужен отдельный обработчик — не менялось.
- Backstab, уровень 22: power 3271 против 3217 в aCis. У aCis значение выпадает из ряда (3136, 3217, 3408), у Mobius ряд ровный — оставлено.
- Prophecy: цель PARTY_MEMBER против ONE и effectRange 600 против 900 у Prophecy of Water; суммарный MP одинаков (58+14 = 57+15).
- Mass Gloom 1382: lvlBonusRate 2 против 1, MP и power отличаются; в XML помечено как изменение Epilogue — оставлено.
- Celestial Shield 1418: MP 48+12 = 60, как в aCis. Mobius дополнительно даёт иммунитет к дебаффам и Cancel.
- Fear у NPC (5092, 5203, 5220) и Sleep у NPC/петов (4640, 466x, 5170) — вне списка ключевых скиллов, не менялись.
- Anchor: отличия MP на 1 на отдельных уровнях.
- Skill mastery отличается по структуре; элементы в Interlude отсутствуют, бонус атрибутов = 1.

## Проверка

- `ant jar` (Java 27): BUILD SUCCESSFUL.
- Загрузка на изолированной копии с отдельной БД: 29867 шаблонов скиллов, сервер загрузился и зарегистрировался на логине, 0 SEVERE. Единственное предупреждение — штатное отсутствие `hexid.txt`.
