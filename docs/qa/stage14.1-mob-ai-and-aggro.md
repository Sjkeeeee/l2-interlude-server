# Stage 14.1 · QA-отчёт: решения мобов и агрессия (Master Toma Пакет 1 · PR 1 · `MT1-001`–`MT1-025`)

- **Базовый коммит `main`:** `a9d59e8393c91fb5732ac9cad0ee1551c2b702ff` (сверен с исходным SHA ТЗ `271e53fc9ca15c4ab9e9e4027ccfc44face27a54`; из изменений между ними затронута только Stage 14.2 `3e3a2e2b` — пробуждение региона и Master Toma, формулы агрессии не менялись)
- **Ветка PR 1:** `grok/stage14-p1-block1-mob-aggro`
- **Сборка и среда:** JDK 27 (`Temurin-27.0.1.1+4`), `ant jar` — `BUILD SUCCESSFUL` (7 s); автоматизированный харнес `tools/qa/stage14/Stage14MobAggroTest.java` — **37/37 PASS**; изолированный чистый старт LoginServer (порты `21065`/`9019`) + GameServer (порт `7775`, временная БД `l2stage141_qa` на изолированном MariaDB `33141`) — **READY=1**, загрузка 14 s, регистрация `Server 1: Bartz`, **0 WARNING / 0 SEVERE** без фильтрации.
- **Продуктовые правки ядра:** `0` (по правилам ТЗ формулы агрессии, глобальный hate decay и сложение `power + EP` для `28/21` не переписывались без эталонной трассы Interlude PTS; выявленные расхождения и открытые вопросы задокументированы и зафиксированы регрессионными тестами).

---

## Сводка по приоритетам (25 из 25 пунктов закрыты)

| Приоритет | Кол-во | ID | Итог верификации сборки |
|---|---:|---|---|
| **P0** | 8 | `MT1-003`, `MT1-005`, `MT1-009`, `MT1-010`, `MT1-011`, `MT1-012`, `MT1-018`, `MT1-020` | 8/8 измерены и покрыты `Stage14MobAggroTest` (PASS). Расхождения с пересказом подкаста отделены от доказанных дефектов IL. |
| **P1** | 12 | `MT1-001`, `MT1-002`, `MT1-004`, `MT1-006`, `MT1-007`, `MT1-008`, `MT1-013`, `MT1-014`, `MT1-019`, `MT1-021`, `MT1-024`, `MT1-025` | 12/12 проверены по коду, XML datapack и runtime-харнесу (PASS). |
| **P2** | 5 | `MT1-015`, `MT1-016`, `MT1-017`, `MT1-022`, `MT1-023` | 5/5 проверены; не-Interlude свидетельства (C2/C3/GF) строго изолированы от IL. |

---

## 1. Результаты P0 (проверены первыми)

### `MT1-012` (P0) — Aggression `28/21`: `EP = -4374` vs `power = 1312`, эффекты `TargetMe` и `GetAgro`
- **Код:** `dist/game/data/stats/skills/00000-00099.xml:1814–1965`, `Creature.java:5835–5842` (`onMagicHitTimer`), `TargetMe.java:46–69`, `GetAgro.java:63–99`.
- **Измерения (`Stage14MobAggroTest`):**
  - `SkillData.getSkill(28, 21)`: `magicLevel = 46`, `effectPoint = -4374`, `power = 1312`, `mpConsume = 41`, `reuseDelay = 3000 ms`.
  - Применение `28/21` на мобе 40 ур. и мобе 60 ур. даёт **одинаковый** прирост `hate = +4374`, `damage = 0`, `HP delta = 0.0` (зависимости от уровня NPC нет; `power = 1312` в `onMagicHitTimer` не прибавляется).
  - Вероятностные эффекты (`chance = 60` в XML) на 1000 испытаний: `TargetMe = 609/1000`, `GetAgro = 574/1000`; оба вызывают `setIntentionAttack(effector)` и добавляют **0 hate** основной цели (для союзников того же клана в `clanHelpRange` `GetAgro` добавляет `addDamageHate(effector, 1, 200)`).
- **Вердикт:** `ЗАФИКСИРОВАНО (РАСХОЖДЕНИЕ С ПЕРЕСКАЗОМ; ЭТАЛОН IL ОТКРЫТ)`. Согласно правилу PR 1, `power + EP` не суммируется без трассы IL PTS.
- **Побочное наблюдение (`Creature.java:5837` / `Attackable.java:874–925`):** ветка `EP > 0` в `onMagicHitTimer` вызывает `reduceHate(this, +EP)`, где `Attackable.reduceHate` выполняет `ai.addHate(amount)` (в отличие от `TransferHate.java:71`, передающего `-hate`). Не правилось без подтверждения IL-эталона для каста бафов/хилов напрямую на моба.

### `MT1-018` (P0) — `Creature.callSkill` (радиус `1000`, `EP > 0`, фильтр `targets`, свой саммон)
- **Код:** `Creature.java:6277–6308`.
- **Измерения (`Stage14MobAggroTest`):**
  - Вне боя (`Intention.ACTIVE`): `hate = 0`.
  - В бою (`Intention.ATTACK`, цель моба 46 ур. — танк): `Greater Battle Heal 1218/1` (`EP = 270`) по текущей цели моба даёт `(270 * 150) / (46 + 7) = 764` (целочисленное деление подтверждено).
  - Хил другой цели (`bystander != npcTarget`) и `Resurrection 1016/1` (`EP = 121`) третьей цели: `hate delta = 0` (поскольку `npcTarget` и `npc` не входят в `targets`).
  - Баф/хил собственного саммона как единственной цели (`targets.size() == 1 && targets.contains(player.getSummon())`): `skillEffectPoint` обнуляется → `hate = 0`.
  - Граница радиуса: `d = 999 -> +764`, `d = 1000 -> +764`, `d = 1001 -> 0`.
- **Вердикт:** `ПРОЙДЕНО (ПОДТВЕРЖДЕНО ПОВЕДЕНИЕ СБОРКИ)`.

### `MT1-020` (P0) — Три танца BD против `Aggression 28/21`
- **Код:** `00200-00299.xml:2550–2800`, `Creature.java:6295–6307`, `00000-00099.xml:1814`.
- **Измерения (`Stage14MobAggroTest`):**
  - Использованы реальные танцы: `274 Fire (EP 379)`, `272 Inspiration (EP 438)`, `273 Mystic (EP 467)`.
  - **Танк в группе с BD, моб 46 ур. (`lvl+7 = 53`):** BD получает `1072 + 1239 + 1321 = 3632 < 4374` → лидер остаётся **Танк**.
  - **Танк в группе с BD, моб 30 ур. (`lvl+7 = 37`):** BD получает `1536 + 1775 + 1893 = 5204 > 4374` → **BD перехватывает агро** (эффект уровня NPC в знаменателе `lvl+7` при отсутствии деления в `onMagicHitTimer` для `28/21`).
  - **Танк вне группы BD (`targets = [bd]`):** BD получает `0` hate → лидер **Танк**.
- **Вердикт:** `ПРОЙДЕНО (ПОДТВЕРЖДЕНО ПОВЕДЕНИЕ СБОРКИ; ЗАВИСИТ ОТ УРОВНЯ NPC)`.

### `MT1-003` (P0) — Задержка агрессии после спавна (`rollGlobalAggro` и `notifyActionAttacked`)
- **Код:** `AttackableAI.java:2712–2728` (`rollGlobalAggro`), `AttackableAI.java:531–546` (`thinkActive`), `AttackableAI.java:2505–2509` (`notifyActionAttacked`).
- **Измерения (`Stage14MobAggroTest` + полный аудит 6519 NPC XML):**
  - `SetAggressiveTime = 7`: `_globalAggro = -(7 + 1) = -8`; тики 1..7 без атаки, захват цели ровно на **8-м тике** (`lifetime > 7 s`).
  - `SetAggressiveTime = 0`: `_globalAggro = 0`; захват на **1-м тике**.
  - Без параметра (default): 100 бросков дали строго `[-8 .. -4]` (ожидание 3–7 s).
  - Контроль с ударом на 1-й секунде: `notifyActionAttacked` немедленно сбрасывает `_globalAggro = 0` и переводит в `ATTACK`.
  - **Аудит datapack (6519 шаблонов):** параметр `SetAggressiveTime` задан лишь у **3** NPC — `20017` (Vuku Orc Fighter), `20093` (Orc Fighter), `21381` (Assassin Beetle), у всех `value="0"`. Все остальные агрессивные мобы используют случайный диапазон `-(Rnd.get(5) + 4)`.
- **Вердикт:** `ЗАФИКСИРОВАНО (РАСХОЖДЕНИЕ С ПЕРЕСКАЗОМ; ЭТАЛОН IL ПО ДЕФОЛТУ 7s НЕ ПОДТВЕРЖДЁН)`.

### `MT1-005` (P0) — Вес захвата по зрению (`0 -> 1`) против прогулки и существующей цели
- **Код:** `AttackableAI.java:619–669`, `Attackable.java:818–871` (`addDamageHate`).
- **Измерения (`Stage14MobAggroTest`):**
  - При пустом `_aggroList` вызов `addDamageHate(p1, 0, 0)` рекурсивно добавляет `1` (`hate = 1`), уведомляет `ON_ATTACKABLE_AGGRO_RANGE_ENTER` и вытесняет `ACTIVE`/прогулку в `ATTACK`.
  - При уже существующей цели `p1` (`hate = 500`) обнаружение `p2` (`0 -> 1`) не меняет лидера: `getMostHated() == p1`.
- **Вердикт:** `ЗАФИКСИРОВАНО (1 ВМЕСТО 200 ИЗ ПРИМЕРА; ГЛОБАЛЬНАЯ ЗАМЕНА ЗАПРЕЩЕНА ТЗ)`.

### `MT1-009` (P0) — Периодическое затухание угрозы на одной валидной цели (0…33 s)
- **Код:** `AggroInfo.java:168–194` (`checkHate`), `Attackable.java:952–978` (`getMostHated`), `AttackableAI.java:675–679` (idle forget `1/500`), `AttackableAI.java:991–1013` (`_attackTimeout`).
- **Измерения (`Stage14MobAggroTest`):**
  - Управляемые тики (12 отсчётов, шаг 3 s, 0…33 s): кривая `[60, 60, 60, 60, 60, 60, 60, 60, 60, 60, 60, 60]`.
  - Отдельный прогон с реальным временем (`Thread.sleep(3100)`, живая цель в том же регионе вне мили-убийства): `hate = 60` (0 спада).
  - Раздельно проверены причины обнуления в `AggroInfo.checkHate`: смерть (`isAlikeDead -> 0`), выход из соседнего региона (`!isInSurroundingRegion -> 0`), деспавн (`!isSpawned -> 0`).
- **Вердикт:** `ЗАФИКСИРОВАНО (ПЕРИОДИЧЕСКИЙ DECAY ОТСУТСТВУЕТ; ГЛОБАЛЬНЫЙ DECAY НЕ ВВОДИЛСЯ)`.

### `MT1-010` (P0) — Две живые цели с близкими и равными весами без нового притока
- **Код:** `Attackable.java:952–978`.
- **Измерения (`Stage14MobAggroTest`):** `1000 vs 950 -> pA` (без смены после `thinkAttack`), перестановка `950 vs 1000 -> pB`, равные веса `1000 vs 1000` стабильно удерживают первого по обходу `ConcurrentHashMap` (`strict >` в `getMostHated`) без осцилляций.
- **Вердикт:** `ПРОЙДЕНО (ПОДТВЕРЖДЕНО ПОВЕДЕНИЕ СБОРКИ)`.

### `MT1-011` (P0) — Погоня без попаданий (нет буста `+300` и нет спада; таймаут `MAX_ATTACK_TIMEOUT`)
- **Код:** `AttackableAI.java:89` (`MAX_ATTACK_TIMEOUT = 1200` тиков = 120 s), `AttackableAI.java:991–1013`.
- **Измерения (`Stage14MobAggroTest`):** при погоне за целью на дистанции 400 `hate` остаётся `1000` (без `+300` и без убывания); по истечении `_attackTimeout` список угрозы очищается (`clearAggroList`), намерение переходит в `ACTIVE`, моб возвращается на спавн.
- **Вердикт:** `ПРОЙДЕНО (ПОДТВЕРЖДЕНО ПОВЕДЕНИЕ СБОРКИ; МОДЕЛЬ ПОГОНИ IL ОТКРЫТА)`.

---

## 2. Результаты P1 (12 пунктов)

- **`MT1-001`:** Мирный моб (`aggroRange = 0`) остаётся в `ACTIVE` и проверяет случайную прогулку с `RANDOM_WALK_RATE = 30` (`AttackableAI.java:88, 777`, шанс 1/30 на тик 1 s); при поступлении цели/атаки прогулка немедленно вытесняется переходом в `ATTACK`.
- **`MT1-002`:** `AttackableAI.isAggressiveTowards` разделяет типы: `Player` в радиусе и LOS → `true`, обычный `Monster` → `false`, `Summon` проходит по ветке `isPlayable()` с проверкой `aggroRange`, `SilentMove` и `isInsideOwnTerritory`.
- **`MT1-004`:** При фиксированной дистанции до игрока `100`, перемещение только моба за пределы `MAX_DRIFT_RANGE = 300` (`+250`) меняет `isAggressiveTowards` с `true` на `false` независимо от LOS и возврата домой.
- **`MT1-006`:** В `Q00409_PathOfTheElvenOracle.java:77–84` спавнятся `27032` (Lizardman Warrior, ур. 13), `27033` (Lizardman Scout, ур. 12), `27034` (Lizardman, ур. 11), `27035` (Tamil, ур. 19) простым `addSpawn` без скриптового приказа атаки. В XML у них `aggroRange="1000"` (в runtime ограничивается `NpcConfig.MAX_AGGRO_RANGE = 450`) и отсутствует `SetAggressiveTime` (используется случайная задержка 3–7 s). Немедленные агрессоры (`SetAggressiveTime="0"`) в datapack — `20017`, `20093`, `21381`.
- **`MT1-007`:** `Attackable.addDamage` (`L756`) считает `(long)((((long)damage * 100) / (getLevel() + 7)) * getHateRatio(attacker))`; для саммона `attacker.isPlayer() == false`, поэтому `getHateRatio` возвращает `1.0`, а запись создаётся на самого саммона.
- **`MT1-008`:** Проверены реальные шаблоны `20006` (`SetHateRace=HUMAN, 10 -> 1.10`), `20256` (`SetHateGroup=FIGHTER_GROUP, 15 -> 1.15`), `20258` (`SetHateOccupation=0, 10 -> 1.10`) и комбинированный 3-параметровый шаблон (`1 + (20+15+10)/100 = 1.45`); урон 100 по мобу 43 ур. (`lvl+7=50`) дал ровно `291` (Human Fighter: `1 + 290`) против `201` (Elf Mage: `1 + 200`). В datapack всего 40 NPC с `SetHateGroup`, 4 с `SetHateOccupation`, 5 с `SetHateRace` (совмещённых в XML — 0).
- **`MT1-013`:** `Spoil 254/5` (`magicLevel 43, EP -408`), `254/6` (`magicLevel 49, EP -467`). Три применения `254/5` через `onMagicHitTimer` дают ровно `3 × 408 = 1224` (не равно ни `power = 1312`, ни `EP = 4374` умения `28/21`).
- **`MT1-014`:** Проверены скрипты трёх эпиков:
  - `Baium.java:880–975`: собственная 3-слотовая таблица `i_quest2..4`, все атаки по фазам HP (`>75%`, `>50%`, `>25%`, `<=25%`) идут через `doCast` (`SKILL_BAIUM_ATTACK` как базовый удар кулаком + `SKILL_ENERGY_WAVE`, `SKILL_EARTHQUAKE`, `SKILL_GROUP_HOLD`, `SKILL_THUNDERBOLT`).
  - `Antharas.java:1005–1160`: собственная 3-слотовая таблица `_primary/_secondary/_tertiaryAttackerHate`, `manageSkills` выбирает навыки по конусу и HP (`ANTHARAS_MOUTH_ATTACK`, `ANTHARAS_TAIL_ATTACK`, `ANTHARAS_JUMP`, базовый навык атаки).
  - `Zaken.java:278–962`: использует `AttackableAI` для мили-боя + `onAttack` добавляет `((damage/maxHp)/0.05)*20000` hate + таймерные навыки `4216–4221` (телепорты, hold, drain, dual attack).
- **`MT1-019`:** Из runtime `SkillData` считаны все танцы `271–277`: `271 Warrior (lvl 55, EP 523)`, `272 Inspiration (lvl 46, EP 438)`, `273 Mystic (lvl 49, EP 467)`, `274 Fire (lvl 40, EP 379)`, `275 Fury (lvl 58, EP 549)`, `276 Concentration (lvl 52, EP 495)`, `277 Light (lvl 43, EP 408)`. Значение `467` для `273/1` подтверждено точно.
- **`MT1-021`:** На дистанциях `100 / 500 / 900` внутри радиуса `1000` и обычный `Monster`, и `RaidBoss` дают плоскую дельту `[764, 764, 764]` без поправки на расстояние. Отдельных обработчиков RB type 3 vs type 4 в `AttackableAI` нет (частные `onSkillSee` в datapack есть только у `Orfen`, `QueenAnt`, `Chests`, `MonasteryOfSilence`, `FeedableBeasts`, `HotSprings`).
- **`MT1-024`:** По `SkillTreeData` все 4 класса танков (`Paladin`, `DarkAvenger`, `TempleKnight`, `ShillienKnight`) учат один и тот же `28/21 Aggression` на 46 ур. (`MP = 41`, `reuse = 3000 ms`) и дают идентичный прирост `+4374`.
- **`MT1-025`:** `onMagicHitTimer` использует только `-skill.getEffectPoint()` без оружия, M.Atk и сосок/спиритшотов; соседние ранги дают `28/20 -> 4276`, `28/21 -> 4374`, `28/22 -> 4471`.

---

## 3. Результаты P2 (5 пунктов — изоляция не-Interlude свидетельств и микрологика)

- **`MT1-015` (Ранние + GF):** Нулевой decay желания каста Baium из GF изолирован от IL; в нашей сборке `Baium.java` использует таймер `SELECT_TARGET_INTERVAL_MILLIS = 5000` и прямой `doCast` без очереди желаний.
- **`MT1-016` (C2):** Разделены смена цели по урону (`refreshAiParams`), сброс веса до 500 с вероятностью 70% в `Antharas.java:1104` и таймерный `_chaosTime > GRAND_CHAOS_TIME` в `AttackableAI.java:1104`.
- **`MT1-017` (GF):** Спад желания каста Zaken и `boost 100000` из GF изолированы от IL и не внесены в дефолт; в нашей сборке незавершённый каст у всех трёх эпиков контролируется проверкой `npc.isCastingNow()`.
- **`MT1-022` (C3 оценка строк):** Сравнены 3 шаблона одной семьи **Vuku Orc**: `20009 Vuku Orc` (passive, `SetHateRace=ELF`, `_globalAggro=-8..-4`), `20011 Vuku Orc Archer` (`AIType.ARCHER`, passive, `SetHateRace=DARK_ELF`), `20017 Vuku Orc Fighter` (aggressive, `SetHateRace=ORC`, `SetAggressiveTime=0 -> _globalAggro=0`). Всего в datapack 15 NPC с параметризованными слотами `Skill01_ID`–`Skill06_ID` (`findParameterizedSkillSlot`).
- **`MT1-023` (C1–C4–GF):** `Attackable.getHateRatio` проверяет только `SetHateGroup`, `SetHateOccupation`, `SetHateRace`; изменение уровня персонажа (20 → 75) не меняет множитель (`1.45 == 1.45`). Расширения по min/max уровню группы отсутствуют и не добавлялись без IL-эталона.

---

## 4. Команды воспроизведения и инварианты репозитория

```bash
# 1. Сборка на Java 27
export JAVA_HOME=/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4
export PATH="$JAVA_HOME/bin:$PATH"
(cd L2J_Mobius_CT_0_Interlude && ant jar)

# 2. Прогон харнеса Stage 14.1 (37/37 PASS)
CP="$PWD/build/dist/libs/*:$PWD/L2J_Mobius_CT_0_Interlude/dist/libs/*"
mkdir -p /tmp/s14_1_classes
javac -cp "$CP" -d /tmp/s14_1_classes \
  L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/handlers/skill/effects/TargetMe.java \
  L2J_Mobius_CT_0_Interlude/dist/game/data/scripts/handlers/skill/effects/GetAgro.java \
  tools/qa/stage14/Stage14MobAggroTest.java
(cd L2J_Mobius_CT_0_Interlude/dist/game && java -cp "/tmp/s14_1_classes:$CP" Stage14MobAggroTest)
```

- **Инварианты:** `Rates = x1`, `StartStage = D`, `Phantom Enabled = False`, `GrokApiKey` пустой, `gameservers.sql` чистый, `hexid.txt` и `.zip` отсутствуют.
- **Матрица CSV:** `docs/qa/stage14.1-mob-ai-and-aggro.csv` (все 25 строк `MT1-001`–`MT1-025`).
