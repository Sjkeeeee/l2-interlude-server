# Этап 17.1 — Инвентаризация всех NPC и архитектура системного QA (MT17-001 .. MT17-010)

- **Базовый коммит `main`:** `427df5b6a60a9223651a2d275c6fa4806db49936` (актуализация относительно опорного аудита `271e53fc9ca15c4ab9e9e4027ccfc44face27a54`)
- **Ветка:** `codex/stage17-1-npc-inventory-and-ai-qa`
- **Сборка:** JDK 27 (`27.0.1.1+4`), `ant jar` = `BUILD SUCCESSFUL` (1 622 исходных файла, 7 с)
- **Автоматизированный харнес:** `tools/qa/stage17/Stage17NpcInventoryAndAiQaTest.java` — **10/10 PASS (0 FAIL)**
- **Покрытие карточек:** **10/10 PASS** (P0: **5/5**, P1: **5/5**, P2: **0/0**; `MT17-003` явно помечена как `NOT_INTERLUDE_HISTORICAL (C4)` без переноса не-Interlude данных)
- **Изменения в прод-коде:** добавлен опциональный диагностический трассировщик `org.l2jmobius.gameserver.ai.NpcAiDiagnostics` (**выключен в production по умолчанию**, `_enabled = false`, нулевое влияние на поведение мира) + минимальные guard-хуки в `CreatureAI`, `AttackableAI` и `Npc` (`MT17-009`). Подтверждённых дефектов боевого ядра или целостности данных не выявлено.
- **Изолированный бут (`l2stage171_qa`, порты `33171/21171/9171/7871`):** `READY=1` (`LoginServer` + `GameServer` зарегистрирован как `Server 1: Bartz` за 14 с, `NpcData: Loaded 6519 NPCs + 22 custom NPCs = 6541`, `SpawnData: 186 files / 34121 spawns`, `ZoneManager: 2414 zones`), **`0 WARNING / 0 SEVERE`**
- **Инварианты L2Dex:** сохранены (`x1`, `StartStage = D`, `FakePlayers = False`, пустой `GrokApiKey`, пустой `gameservers.sql`, без `hexid.txt`/`.zip`/секретов)
- **Итог P0-гейта:** **PASS**

---

## 1. Раздельные знаменатели инвентаризации (MT17-001, не суммируются)

| Метрика (знаменатель) | Значение | Сверка с базой 11.1 и пояснение |
|---|---:|---|
| XML-декларации NPC (`stats/npcs/**/*.xml`) | **6 543** (97 файлов, 0 дублей) | Полное совпадение с 11.1 (`6 543`) |
| Загружено в runtime (`NpcData`) | **6 541** (6 519 обычных + 22 custom) | Разница ровно **−2**: FakePlayer `80000` (`Evi`) и `81001` (`Gladus`) штатно пропускаются при `FAKE_PLAYERS_ENABLED = false` |
| Шаблоны типа `Monster` в runtime | **2 536** | (в XML 2 537, минус FakePlayer `81001`) |
| Уникальные NPC ID со спавнами | **3 064** (21 749 записей в 186 XML; 34 121 инстансов при буте) | Полное совпадение с 11.1 (`3 064 / 21 749`) |
| Уникальные Skill ID / Item ID | **2 700** (37 XML) / **9 211** | Полное совпадение с 11.1 |
| Зоны (`ZoneManager` runtime / XML) | **2 414** runtime (31 класс) / **2 536** в 38 XML | Полная загрузка без ошибок |
| Симулировано в харнесе (`simulated`) | **18** уникальных NPC ID | Репрезентативные ID всех 12 семейств + Hardin's Academy + негативные сценарии |
| Естественно пронаблюдано (`naturally_observed`) | **12** уникальных NPC ID | Реальный цикл `AttackableAI.thinkAttack` / `cast` без GM-форсирования |
| Клиентская визуализация (`client_observed`) | **0** | Headless-стенд без графического клиента (явно отмечено) |
| Неклассифицированные аномалии (`unknown`) | **0** | Все 29 аномалий разобраны и версионированы |

---

## 2. Классификация 12 непересекающихся первичных семейств AI (MT17-001, MT17-005)

Сумма всех 12 первичных семейств строго равна числу загруженных в runtime шаблонов (**6 541 / 6 541 = 100.0%**). Покрытие семейств живой проверкой в харнесе: **12/12 (100.0%)** + **3 негативных сценария** (неагрессивный моб `aggroRange=0`, отказ каста при `LOW_MP`, отказ при `SKILL_DISABLED`).

| # | Первичное семейство | Шаблонов | Доля | Репрезентативный ID в харнесе | Статус |
|---|---|---:|---:|---:|---|
| 1 | `MONSTER_MELEE` | 1 590 | 24.3% | `18001` | PASS |
| 2 | `MONSTER_BALANCED` | 303 | 4.6% | `16019` | PASS |
| 3 | `MONSTER_ARCHER` | 131 | 2.0% | `20006`, `18337` | PASS |
| 4 | `MONSTER_MAGE` | 65 | 1.0% | `20658`, `21176` | PASS |
| 5 | `MONSTER_HEALER_SUPPORT` | 106 | 1.6% | `20292` | PASS |
| 6 | `MONSTER_CONDITIONAL_SELFBUFF` | 338 | 5.2% | `20066`, `20554` | PASS |
| 7 | `RAID_AND_GRANDBOSS` | 225 | 3.4% | `29030`, `29019` | PASS |
| 8 | `GUARD_AND_DEFENDER` | 575 | 8.8% | `30039` | PASS |
| 9 | `TOWN_STATIC_SERVICE` | 1 854 | 28.3% | `13001`, `30832` | PASS |
| 10 | `EVENT_RIFT_FESTIVAL_CHEST` | 408 | 6.2% | `18265` | PASS |
| 11 | `PET_AND_SERVITOR` | 882 | 13.5% | `12077` | PASS |
| 12 | `CORPSE_AND_SPECIAL` | 64 | 1.0% | `30115` | PASS |
| **Итого** | **12 непересекающихся семейств** | **6 541** | **100.0%** | **12/12 семейств** | **PASS** |

---

## 3. Hardin's Academy и исторический маркер Grandis C4 (MT17-002, MT17-003)

- **MT17-002 (Hardin's Academy):** из `dist/game/data/spawns/Giran/HardinsAcademy.xml` извлечены реальные ID локации: `20552` (*Fettered Soul*, lv 38, 6 скиллов), `20553` (*Windsus*, lv 39, 1 скилл), `20554` (*Grandis*, lv 40, 5 скиллов), а также `30832` (*Hardin*, `Folk`). Для всех трёх боевых NPC снята полная трасса `SPAWN_LIFECYCLE -> AI_TRANSITION -> SKILL_OUTCOME` с разделением слоёв: выбор AI, условия срабатывания, серверный эффект и пометка `clientVisual = NOT_TESTED_HEADLESS`.
- **MT17-003 (Grandis C4):** явно зафиксирована пометка **`C4_NOT_INTERLUDE_HISTORICAL`** и связь с отчётом этапа 11.2 (`docs/qa/retail-fidelity-grow-selfbuff.md`). Не-Interlude данные не импортировались; проверено только заявленное Interlude-поведение шаблона `20554` (тотемы `4089..4092`, обработчик `4091 Grow`: `baseR=17.0 -> grownR=20.0`, `AbnormalVisualEffect.BIG_BODY = true`).

---

## 4. Архитектурная карта зависимостей (MT17-004)

| Подсистема | Владелец (классы) | Точка измерения / контракт | Дублирование |
|---|---|---|---|
| Шаблоны NPC | `NpcData`, `NpcTemplate` | `getTemplates`, `getAISkills(AISkillScope)`, параметры XML | Нет |
| Боевой AI | `AttackableAI`, `CreatureAI`, `SiegeGuardAI`, `DistrustAI` | `thinkAttack`, `cast`, `tryCast`, `NpcAiDiagnostics` | Единый владелец монстров (`AttackableAI`) |
| Резолвер скиллов | `SkillData`, `EffectHandler`, `AISkillScope` | `getSkill(id, lv)`, классификация в `NpcData` | Нет |
| Жизненный цикл спавнов | `SpawnData`, `Spawn`, `DayNightSpawnManager` | 186 XML / 34 121 спавнов, `periodOfDay` | Нет |
| Планировщик | `ThreadPool`, `GameTimeTaskManager` | `getGameTicks()`, отложенные задачи | Нет |
| Геодата и зоны | `GeoEngine`, `ZoneManager` | `canSeeTarget`, `getZones(x, y, z)` (2 414 зон) | Нет |

---

## 5. Системный аудит данных мира и классификация аномалий (MT17-007, MT17-008)

- **Битые ссылки:** `brokenSkills = 0`, `brokenItems = 0`, `brokenMinions = 0`, `unknownDefects = 0`.
- **Версионированные допустимые исключения (`ACCEPTABLE_EXCEPTION`):**
  1. **1 ссылка спавна на отключённого FakePlayer (`80000`):** `spawns/Others/FakePlayers.xml` ссылается на `80000` (*Evi*), который намеренно не загружается при `FAKE_PLAYERS_ENABLED = false` (инвариант L2Dex).
  2. **3 отключённых custom Folk-шаблона с `hp = 0`:** `50007` (*Andromeda*), `900103` (*Start*), `900104` (*Finish*) в `custom/custom.xml` (небоевые, не заспавнены).
  3. **25 невидимых/ивентовых пропов с `collision = 0`:** `13006`, `13007` (Christmas Tree), `13014`, `29059`, `29077..29094` (кинематографические/триггерные дамми боссов), `31170`, `31171` (Crest of Dawn/Dusk), `32110`.
- **Контекст 5 типов локаций и снимок объектов (`MT17-008`):** подтверждены город (`Giran PeaceZone`), открытая охотничья зона (`HardinsAcademy.xml`), подземелье (`Cruma Tower 20213`), рейд-зона (`29019`), день/ночь (`DayNightSpawnManager`). Снимок `World.getVisibleObjectsCount()`: `before = 548 -> during = 550 -> after = 548` (**0 сиротских объектов**).

---

## 6. Опциональная диагностика микробагов (`NpcAiDiagnostics`, MT17-009)

Добавлен класс `org.l2jmobius.gameserver.ai.NpcAiDiagnostics`:
- В production выключен по умолчанию (`isEnabled() == false`); все хуки в `CreatureAI`, `AttackableAI` и `Npc` отсекаются одним чтением `volatile boolean` без аллокаций.
- Доказана нулевая разница поведения при OFF vs ON (`cast = true/true`, `intention = ATTACK/ATTACK`, `offEntries = 0`).
- При включении на тестовый `npcId` фиксирует `SPAWN_LIFECYCLE`, `AI_TRANSITION`, `SKILL_REFUSAL` (`LOW_MP`, `SKILL_DISABLED`, `PARAM_GATE`), `SKILL_OUTCOME` (`CAST_DISPATCHED`), координаты и слой (`XML / AI / EFFECT / SCHEDULER / SPAWN / VISUAL_HEADLESS`).

---

## 7. Сводная таблица карточек (MT17-001 .. MT17-010)

| ID | Приоритет | Ключ 13/14 | Test ID | Статус | P0 Gate |
|---|---|---|---|---|---|
| `MT17-001` | P0 | A01 | `MT17-001.inventory_counts_and_disjoint_families` | PASS | PASS |
| `MT17-002` | P0 | A01 | `MT17-002.hardin_academy_baseline_and_trace` | PASS | PASS |
| `MT17-003` | P0 | A01 | `MT17-003.grandis_c4_historical_and_interlude_only` | PASS (`C4_NOT_INTERLUDE_HISTORICAL`) | PASS |
| `MT17-004` | P1 | A01 | `MT17-004.subsystem_dependency_contracts` | PASS | PASS |
| `MT17-005` | P0 | A02 | `MT17-005.all_12_families_and_negative_cases` | PASS | PASS |
| `MT17-006` | P1 | A03 | `MT17-006.three_stage_natural_traces_5_archetypes` | PASS | PASS |
| `MT17-007` | P1 | A01 | `MT17-007.world_data_consistency_audit` | PASS | PASS |
| `MT17-008` | P1 | A01 | `MT17-008.location_types_and_zero_orphan_snapshot` | PASS | PASS |
| `MT17-009` | P1 | A05 | `MT17-009.optional_diagnostics_off_by_default_and_full_trace` | PASS | PASS |
| `MT17-010` | P0 | A01 | `MT17-010.systemic_gate_and_separate_denominators` | PASS | PASS |

---

## 8. Воспроизведение

```bash
# 1. Сборка на JDK 27
cd L2J_Mobius_CT_0_Interlude && ant jar

# 2. Запуск системного харнеса и экспорт реестра NPC (6 541 строка)
cd dist/game
CP="../../../build/dist/libs/*:../libs/*"
javac -cp "$CP" -d /tmp/stage171-classes ../../../tools/qa/stage17/Stage17NpcInventoryAndAiQaTest.java
java -cp "/tmp/stage171-classes:$CP" qa.stage17.Stage17NpcInventoryAndAiQaTest --export-inventory /tmp/npc-inventory-6541.csv
```
