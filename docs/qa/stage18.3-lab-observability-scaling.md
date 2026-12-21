# Этап 18.3 (PR 18.3): Лаборатория, наблюдаемость, масштабирование и сопровождение (`MT18-027`–`MT18-041`)

- **Опорный коммит `main`:** `83abc467` (`Merge pull request #193 from Sjkeeeee/codex/stage17-2-progression-events-stages`)
- **Ветка:** `codex/stage18-3-lab-observability-scaling`
- **Сборка:** `ant jar` на JDK 27 (`Eclipse Temurin 27.0.1.1+4`) — **BUILD SUCCESSFUL** (1 622 исходных файла, 7 с)
- **Автоматизированный харнес:** `tools/qa/stage18/Stage18LabObservabilityScalingTest.java --with-db --db-port 33183 --db-name l2stage183_qa` — **22/22 PASS (0 FAIL)** за 6.24 с
- **Изолированный запуск LoginServer + GameServer + штатная остановка `SIGTERM`** (`l2stage183_qa`, порты `33183 / 21183 / 9183 / 7883`, `env -u DISPLAY`):
  - **LoginServer:** `READY=1` (1 015 мс), **`0 WARNING / 0 SEVERE`**
  - **GameServer:** `READY=1` (14 102 мс), регистрация на LoginServer (`Server 1`), штатная остановка `SIGTERM` за **204 мс** (`Shutdown persistence outcome: no reported error`), **`0 WARNING / 0 SEVERE`**
- **Охват карточек:** **15/15 PASS** (P0: **6/6 PASS**, P1: **9/9 PASS**, P2: **0/0**; `MT18-034` честно разделена: серверный протокол/геодата PASS, визуальный 3D-клиент отмечен `LIVE CLIENT REQUIRED`).
- **Итог P0 Gate (PR 18.3):** **PASS** (релизный тег в этом PR НЕ создавался).

---

## Ключевые изменения в коде (наблюдаемость и раздельный онлайн)

1. **`World.OnlineBreakdown` + `World.getOnlineBreakdown()`** (`L2J_Mobius_CT_0_Interlude/java/org/l2jmobius/gameserver/entity/World.java`):
   - Взаимоисключающее разбиение `World.getPlayers()` с явной UTC-меткой времени (`capturedAtEpochMs`):
     `total == livePlayers + liveGmPlayers + offlineTraders + phantoms + detachedOther`.
   - Категории:
     - `livePlayers` — подключённые сетевые сессии (`client != null && !client.isDetached()`), не GM, не фантомы;
     - `liveGmPlayers` — подключённые сетевые сессии GM;
     - `offlineTraders` — отключённые персонажи с активной лавкой/крафтом (`isInStoreMode() || isOfflinePlay()`), не фантомы;
     - `phantoms` — серверные фантомы (`PhantomManager.isPhantom(player)` или аккаунт `#phantoms`);
     - `detachedOther` — прочие detached / headless QA-агенты без лавки;
     - `uniqueLiveIps` — уникальные непустые IP-адреса среди живых сессий (обратная совместимость для `%onlineReal%` без потери реального числа игроков за NAT).
2. **`World.AggregatedTelemetry` + `World.getAggregatedTelemetry(boolean includePhantoms)`** (`World.java`):
   - On-demand (нулевой overhead в простое) PII-free агрегированная телеметрия (без имён персонажей, аккаунтов и IP): `capturedAtEpochMs`, `serverStage` (`ServerStage.currentName()`), `source`, знаменатель `sampleSize`, распределение `byClass`, пространственная плотность `byRegion`, а также `hottestRegionKey` и `hottestRegionCount` (гарантия, что агрегация не маскирует горячий `WorldRegion`).
3. **Исправление смешивания в `AdminServerInfo.java` и `serverinfo.htm`**:
   - Ранее `AdminServerInfo` считал `OFF_TRADE` по условию `client == null || client.isDetached()`, ошибочно записывая фантомов и detached QA-агентов в офлайн-торговцев.
   - Теперь `AdminServerInfo` использует единый снимок `World.getOnlineBreakdown()` и выводит `%onlineAll%`, `%onlineLive%`, `%offlineTrade%`, `%onlinePhantoms%`, `%onlineDetached%`, `%onlineGM%`, `%onlineReal%` с сохранением всех прежних плейсхолдеров.

---

## Матрица карточек `MT18-027`–`MT18-041`

| ID | Приоритет | Тест ID | Статус | P0 Gate | Краткое доказательство |
|---|---|---|---|---|---|
| `MT18-027` | P0 | `MT18-027.*` (4/4) | **PASS** | **PASS** | `World.getOnlineBreakdown()` проверен на смешанной популяции (9 объектов: 3 live / 2 на одном NAT IP, 1 GM, 2 offline-trader, 2 phantom, 1 detached QA) — точное разбиение с `capturedAtEpochMs`, `uniqueLiveIps=3`, `AdminServerInfo` и `serverinfo.htm` обновлены. |
| `MT18-028` | P0 | `MT18-028.*` (2/2) | **PASS** | **PASS** | Ступенчатый бенчмарк в изолированном стенде: `N=50` (p99=0.108 мс), `N=150` (p99=0.152 мс), `N=300` (p99=0.330 мс), `ThreadPool(100)`=11.97 мс, 0 ошибок, stop-gate <50 мс выдержан. `MAXIMUM_ONLINE_USERS=2000`; 6000/8000 без живого измерения не заявляются. |
| `MT18-029` | P1 | `MT18-029.jvm_heap_gc_idle_steady_recovery` | **PASS** | N/A | Замер JVM `idle -> steady-state -> recovery`: `idleHeap=361MB`, `steadyHeap=366MB`, `recoveryHeap=362MB`, `gcCountDelta=1`, `gcTimeDelta=98ms`, `retainedPlayers=0`. |
| `MT18-030` | P1 | `MT18-030.spatial_density_hot_region_not_masked` | **PASS** | N/A | Два профиля равной популяции (`N=120`): распределённый (12 регионов, `hottestRegion=10`, p95=0.007 мс) vs концентрированный (1 регион Гирана `104,200,6`, `hottestRegion=120`, p95=0.029 мс). Горячий регион явно виден в телеметрии. |
| `MT18-031` | P0 | `MT18-031.*` (2/2) | **PASS** | **PASS** | Инвентаризация 11 QA CSV-матриц (Этапы 14–17, 178 строк, `openP0Fails=0`), проверен инвариант `README_RU.txt` (UTF-8 BOM + CRLF), сформирован реестр техдолга и release gates (см. ниже). |
| `MT18-032` | P0 | `MT18-032.*` (2/2) | **PASS** | **PASS** | В `game/log.cfg` 5/5 чувствительных логов (`audit`, `gmaudit`, `item`, `accounting`, `chat`) изолированы (`useParentHandlers=false`), `.level=CONFIG` не скрывает `WARNING/SEVERE`; описан workflow закрытого QA без автоблокировок по одному подозрению. |
| `MT18-033` | P0 | `MT18-033.*` (2/2) | **PASS** | **PASS** | Проверен `windows-package/backup_db.sh` (`bash -n`, `--single-transaction`, `flock`, `gzip -t`) и живой цикл backup+restore на изолированной MariaDB `l2stage183_qa` -> `l2stage183_qa_restore`: backup=**156.1 мс** (58 435 B, `sha256=d9b387b29467...`), restore RTO=**239.1 мс**, SHA-256 схемы совпал (`ca8c5ce56176...`), контрольные суммы синтетических данных совпали 100%. |
| `MT18-034` | P1 | `MT18-034.client_protocol_geodata_runtime_matrix` | **PASS** | N/A | Серверный контракт: `AllowedProtocolRevisions=746`, `GeoEngine.PATHFINDING=2`, `VERSIONS.txt` фиксирует JDK 27. Реальная 3D-проверка Windows-клиента явно помечена `LIVE CLIENT REQUIRED`. |
| `MT18-035` | P1 | `MT18-035.localization_inventory_and_xml_valid` | **PASS** | N/A | Инвентаризация: `MultiLangEnable=False`, `MultiLangDefault=en`, `MultiLangAllowed=en;el`, 6 файлов в `data/lang/`, 3/3 XML валидны, чужие переводы не импортировались. |
| `MT18-036` | P1 | `MT18-036.packaging_manifest_and_l2dex_invariants` | **PASS** | N/A | Проверены скрипты упаковки, вычислен SHA-256 manifest JAR-ов (`GameServer.jar=e68c23da9a1d`, `LoginServer.jar=1e966a6e4947`, `DatabaseInstaller.jar=8d6fa68d0a99`), подтверждены все инварианты L2Dex (`x1`, `StartStage=D`, `Phantom Enabled=False`, пустые `GrokApiKey`/`gameservers.sql`, нет `hexid.txt`). |
| `MT18-037` | P1 | `MT18-037.aggregated_telemetry_denominator_and_no_pii` | **PASS** | N/A | `World.getAggregatedTelemetry(false/true)`: точный знаменатель (`live=3`, `live+phantoms=4`), `stage=D`, `byClass={GLADIATOR=2, NECROMANCER=1}`, `hottest=104,200,6(2)`, 0 PII в выводе. |
| `MT18-038` | P1 | `MT18-038.profile_migration_design_only_no_main_transfer` | **PASS** | N/A | Только проектирование матрицы миграции профилей (см. раздел ниже); `StartStage=D`, в `main` не добавлено никакого кода переноса персонажей. |
| `MT18-039` | P0 | `MT18-039.release_risk_gate_harnesses_complete` | **PASS** | **PASS** | Все 9/9 автоматизированных харнесов Этапов 15–17 присутствуют и воспроизводимы; формализован change-based release risk gate. |
| `MT18-040` | P1 | `MT18-040.defensive_cancel_clamp_bounds_and_stage15_link` | **PASS** | N/A | Защитный статистический тест `Formulas.calcCancelSuccess` (`N=2000`): нижний clamp=24.7% (ожид. 25%), середина=51.3% (ожид. 50%), верхний clamp=74.9% (ожид. 75%). Связано с Stage 15.2 без изменения формулы и без публикации обходов. |
| `MT18-041` | P1 | `MT18-041.continuity_runbook_reproducible_no_secrets` | **PASS** | N/A | Подтверждён воспроизводимый runbook сборки (`ant jar` на JDK 27) и резервного копирования (`backup_db.sh`) без секретов в документации. |

---

## Операционные стандарты и проектные матрицы

### 1. Реестр технического долга и Release Risk Gate (`MT18-031`, `MT18-039`)
- **Категории изменений и обязательные проверки:**
  - *Новый Java-код ядра:* `ant jar` (JDK 27) + профильный Stage QA харнес + изолированный бут `0 WARNING / 0 SEVERE`.
  - *Изменения XML/SQL датапака:* XML/SQL валидация + Stage 17.1/17.3 целостность ссылок и схемы БД.
  - *Изменения профиля/конфигов:* проверка инвариантов L2Dex (`x1`, `StartStage=D`, `Phantom Enabled=False`, пустые секреты).
  - *Client-only / визуальные правки:* явный статус `LIVE CLIENT REQUIRED` до приёмки на живом Interlude-клиенте (протокол 746).
- **Отложенные операционные пункты (не скрытые, с явным владельцем):**
  1. Визуальная приёмка на живом 3D-клиенте Windows (протокол 746): двери, диалоги, Олимпиада, осады (`LIVE CLIENT REQUIRED`, владелец: Sjkeeeee).
  2. Многочасовой (4–12 ч) нагрузочный soak закрытой беты с живыми игроками на целевом железе для определения фактического комфортного предела онлайна (владелец: Sjkeeeee).

### 2. Workflow закрытого QA и сопровождения (`MT18-032`, `MT18-041`)
- **Цикл обращения:** `Intake -> Воспроизведение по штатному сценарию -> Классификация (P0/P1/P2, сервер vs клиент) -> Назначение -> Фикс + регресс-тест -> Короткий публичный changelog`.
- **Изоляция логов:** `audit`, `gmaudit`, `item`, `accounting`, `chat` пишутся отдельно (`useParentHandlers=false`) и не передаются в публичные треды.
- **Анти-абуз / модерация:** автоматическая блокировка аккаунта по одиночному подозрению запрещена; требуется подтверждение по логам.
- **Непрерывность (runbook):** любой агент восстанавливает сборку командами `ant jar` (JDK 27) + `mariadb` схема `dist/db_installer/sql/{login,game,game/custom}/*.sql` + `windows-package/backup_db.sh`.

### 3. Проектирование матрицы миграции профилей — Design-Only (`MT18-038`)
- **Статус:** только проектная документация, **0 строк кода переноса в `main`**.
- **Принцип совместимости:** версионирование схемы БД (SHA-256 каталога `information_schema.COLUMNS`), явное разделение допустимых сущностей (косметика/достижения vs экономически чувствительные активы: адена, заточка, эпик-бижутерия) и запрет переноса между мирами разных стадий (`ServerStage`) без отдельного решения владельца.
