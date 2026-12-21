# Этап 17.2 (PR 17.2): Прогрессия, классы, события, стадии и клиентская приёмка (`MT17-011`–`MT17-019`)

- **Опорный `main`:** `427df5b6` (сверено с базой аудита `271e53fc9ca15c4ab9e9e4027ccfc44face27a54`)
- **Ветка:** `codex/stage17-2-progression-events-stages`
- **Сборка:** `ant jar` на JDK 27 (`jdk-27.0.1.1+4`) — `BUILD SUCCESSFUL` (1621 исходный файл, 7 с)
- **Автоматизированный харнес:** `tools/qa/stage17/Stage17ProgressionEventsStagesTest.java` (`--with-db` против временной MariaDB `l2stage172_qa`, порт `33172`) — **22/22 PASS (0 FAIL)** за `6.18s`
- **Изолированный бут серверов:** LoginServer (`21172`/`9172`) + GameServer (`7872`) на чистой БД `l2stage172_qa` — **`READY=1`, `0 WARNING / 0 SEVERE`**, загрузка за 12 с, штатный `SIGTERM` shutdown
- **Изменения в продакшен-коде:** `0` (подтверждённых расхождений или регрессий в ядре/датапаке по карточкам `MT17-011`–`MT17-019` не выявлено; рабочая архитектура сохранена без искусственных патчей)
- **P0 Gate:** **PASS** (5/5 P0 карточек закрыты с артефактами проверки; 0 открытых блокеров)

## Сводка по приоритетам и статусам (9 карточек)

| Приоритет | Всего | PASS | LIVE CLIENT REQUIRED (частично) | FAIL |
|---|---:|---:|---:|---:|
| **P0** | 5 | 5 | 0 | 0 |
| **P1** | 4 | 3 | 1 (`MT17-018`: серверный пакетный контракт PASS, визуальный 3D-клиент = `LIVE CLIENT REQUIRED`) | 0 |
| **P2** | 0 | 0 | 0 | 0 |
| **Итого** | **9** | **8** | **1** | **0** |

## Матрица покрытия `MT17-011`–`MT17-019`

| ID | Приоритет | Кандидат | Тесты харнеса | Фактический результат | Статус | Связанные отчёты QA |
|---|---|---|---|---|---|---|
| `MT17-011` | **P0** | C09 | `MT17-011.1..3` (3/3) | Иерархия `PlayerClass` целостна: `9` базовых (0-я), `18` 1-х, `31` 2-я, `31` 3-я профессии (`89` классов, `0` сирот, `0` отсутствующих шаблонов). На диске `18/18` квестов 1-й, `23/23` марок 2-й, `31/31` Saga 3-й профессии; ветки BD (`34->107`), SWS (`21->100`), Gladiator (`2->88`) и персистентность `classid`/`base_class` в MariaDB `characters` подтверждены (`3/3`). | **PASS** | `stage10-final-etalon.md`, `stage12.3-professions-and-gatekeeper.md`, `stage12.4-remaining-second-class-quests.md` |
| `MT17-012` | **P0** | C09 | `MT17-012.1..3` (3/3) | `QuestState` переходы (`CREATED->STARTED`, `cond 1->2->3`, кастомная переменная), сохранность прогресса при смерти игрока и после очистки памяти + полного релоада из MariaDB `character_quests` (`Quest.playerEnter`), идемпотентность `exitQuest(false, true)` (`rewardsGranted=1`, повторная выдача исключена). | **PASS** | `stage10-final-etalon.md`, `stage12.3-professions-and-gatekeeper.md` |
| `MT17-013` | **P1** | C09 | `MT17-013.1..3` (3/3) | Полный аудит `SkillTreeData` по всем `89` классам: `35 934` записи `SkillLearn`, `0` битых ссылок `skillId:level` в `SkillData`, `0` некорректных `minLevel`, `0` пустых веток 2-й/3-й профы. Границы уровня/класса соблюдены (lvl 39 Warrior не видит навыки >39; lvl 76 Duelist открывает 3-профные навыки); персистентность `character_skills` в MariaDB подтверждена (`3/3`). | **PASS** | `stage8-skills-balance.md`, `stage12.3-professions-and-gatekeeper.md` |
| `MT17-014` | **P1** | C09 | `MT17-014.1..2` (2/2) | Подтверждено наличие всех `12/12` обязательных цепочек прогрессии (Subclass `Q00234/Q00235`, Noblesse `Q00241/Q00242/Q00246/Q00247`, Epic entry `Q00337/Q00618/Q00654/Q00641`, Clan `Q00501/Q00503`) и `8/8` ключевых квестовых предметов в `ItemData`. Совместимость со Stage D подтверждена: кап 39 и закрытые эпик-зоны (`5/5`) исключают преждевременное открытие позднего контента. | **PASS** | `stage10-final-etalon.md`, `stage12.1-world-mechanics.md`, `stage9-quests-x1.md` |
| `MT17-015` | **P0** | C10 | `MT17-015.1..3` (3/3) | Все `9/9` шаблонов GrandBoss (`grandboss_data`) + `Sailren (29065)` и `8/8` эпик-зон (`ZoneManager`) загружены. Цикл `GrandBossManager` (`Antharas 29019`: `0->1->2->3`, `respawn_time`, `storeMe()`, проверка SQL `grandboss_data`, чистый возврат в `0`) и загрузка `RaidBossSpawnManager` (`196/196` записей `raidboss_spawnlist`) подтверждены. | **PASS** | `final-block2-epic-coverage-RU.md`, `stage9-epics-ai-geodata.md`, `epics-respawn-and-linux-regress-RU.md` |
| `MT17-016` | **P1** | C10 | `MT17-016.1..2` (2/2) | Проведены аудит фазовых автоматов и таймеров всех `10/10` AI-скриптов эпик-боссов (`Antharas`, `Valakas`, `Baium`, `QueenAnt`, `Core`, `Orfen`, `Zaken`, `Frintezza`, `Sailren`, `DrChaos`) и проверка `20/20` шаблонов миньонов/фазовых NPC в `NpcData` (Queen Ant Nurse/Guard/Larva, Core/Orfen minions, Baium Archangel, Antharas/Valakas/Frintezza/Sailren adds). | **PASS** | `final-block2-epic-coverage-RU.md`, `stage9-directed-boss-and-ai-RU.md` |
| `MT17-017` | **P0** | C11 | `MT17-017.1..2` (2/2) | Олимпиада: отказ non-noble, отказ на сабклассе, регистрация валидного нобла, отказ дубля, снятие с регистрации, сохранение `olympiad_data` (1) и `olympiad_nobles` (1) в MariaDB подтверждены. Осады: `9/9` замков Interlude загружены с активными `Siege`, валидными зонами и датами, непересекающимися списками атакующих/защитников и `minClanLvl=4`. | **PASS** | `stage6-olympiad-arena-RU.md`, `stage6-castle-siege-registration-RU.md`, `olympiad-cycle.md` |
| `MT17-018` | **P1** | C11 | `MT17-018.1` (1/1 сервер) | Серверный пакетный контракт подтверждён (`ExOlympiadMode`, `ExOlympiadUserInfo`, `ExOlympiadSpelledInfo`, `ExOlympiadMatchEnd`, `SiegeInfo`, `SiegeAttackerList`, `SiegeDefenderList`, `SystemMessageId`). Визуальная клиентская приёмка (3D-рендер арены, HUD, таймеры, анимации, осадные флаги) в headless Linux QA недоступна — честно помечена `LIVE CLIENT REQUIRED`. | **LIVE CLIENT REQUIRED** (серверный контракт **PASS**) | `stage6-olympiad-arena-RU.md`, `stage8-skills-balance.md` |
| `MT17-019` | **P0** | C12 | `MT17-019.1..3` (3/3) | Дефолт `StartStage = D` (кап 39, грейд D), рейты `x1`, `Phantom Enabled = False`, пустой `GrokApiKey`, пустой `gameservers.sql` сохранены. Единообразный доступ Stage D подтверждён: `capExp` не меняет базовую арифметику ниже капа и режет на `exp(40)-1`; грейды C/B/A/S, свитки заточки, магазины/мультиселлы, дроп, 10 стадийных зон, 15 эпиков и рейды > lvl 42 (`cap + margin 3`) закрыты; переход `D->C->D` персистится в `global_variables.SERVER_STAGE`. | **PASS** | `AGENTS.md`, `stage12.1-world-mechanics.md` |

## Список элементов `LIVE CLIENT REQUIRED` (честное разделение приёмки)

В соответствии с контрактом Этапа 17 пакетная/серверная проверка не смешивается с визуальной приёмкой в 3D-клиенте Lineage 2 Interlude:
1. **`MT17-018` (P1) — визуальная клиентская видимость Олимпиады и осад:** отображение HUD арены, обратного отсчёта, полос HP/CP/MP соперника (`ExOlympiadUserInfo`), иконок бафов (`ExOlympiadSpelledInfo`), экрана окончания матча (`ExOlympiadMatchEnd`), системных сообщений и осадных флагов/окон в живом 3D-клиенте требует ручной/визуальной проверки с подключённым графическим клиентом (**`LIVE CLIENT REQUIRED`**).
2. Косвенно визуальная часть анимаций эпик-катсцен (`MT17-016`) и диалогов/UI квестов (`MT17-011`) также проверяется только в живом клиенте; все серверные состояния, скрипты, таблицы и пакеты проверены автоматически.

## Инварианты L2Dex (проверены перед коммитом)

- Рейты: retail `x1` (`Rates.ini`: `RateXp=1`, `RateSp=1`, `RatePartyXp=1`, `RatePartySp=1`, drop/spoil `1.0`).
- Стадийность: `ServerStage.ini` `Enabled = True`, `StartStage = D` (кап 39, грейд D).
- Фантомы: `Phantom.ini` `Enabled = False`, `GrokApiKey =` (пустой).
- `dist/db_installer/sql/login/gameservers.sql`: пустой (нет предзаполненных серверов).
- Секреты/артефакты: отсутствуют `hexid.txt`, `.zip`, ключи и временные дампы в репозитории.

## Команды воспроизведения

```bash
# 1. Сборка на JDK 27
JAVA_HOME=/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4 PATH=$JAVA_HOME/bin:$PATH \
  ant -f L2J_Mobius_CT_0_Interlude/build.xml jar

# 2. Компиляция и прогон харнеса Stage 17.2 против MariaDB (l2stage172_qa, порт 33172)
CP="build/dist/libs/GameServer.jar:L2J_Mobius_CT_0_Interlude/dist/libs/*"
javac -cp "$CP" -d /tmp/l2dex-stage172/qa-classes tools/qa/stage17/Stage17ProgressionEventsStagesTest.java
cd /tmp/l2dex-stage172/game
java -cp "/tmp/l2dex-stage172/qa-classes:$CP" Stage17ProgressionEventsStagesTest --with-db
```
