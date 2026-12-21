# Индекс QA-отчётов, матриц, реестров и харнесов

Сводная навигация по проверкам сервера **L2J_Mobius CT_0_Interlude** (`Sjkeeeee/l2-interlude-server`), актуально для релиза [`v-final-etalon-r5`](https://github.com/Sjkeeeee/l2-interlude-server/releases/tag/v-final-etalon-r5).

## Границы проверок: SERVER-VERIFIED vs LIVE CLIENT REQUIRED

- **SERVER-VERIFIED:** серверная логика Java, датапак XML/SQL, 163 тайла геодаты, изолированные запуски LoginServer + GameServer с MariaDB, чистый shutdown (`0 WARNING / 0 SEVERE`), автотесты и харнесы в `tools/qa/`.
- **LIVE CLIENT REQUIRED:** визуальные и 3D-аспекты, которые физически проверяются только в живом клиенте Interlude (анимации, клиентские `.dat`-описания рецептов/скиллов, UI-окна, визуальный осмотр NPC в мире — сейчас `0` визуально проверенных в клиенте, а также длительный живой ЗБТ 4–12 часов).

## Ключевые реестры и графы

| Файл | Назначение |
| --- | --- |
| [mechanic-decision-ledger.md](mechanic-decision-ledger.md) | Реестр решений по игровым механикам и 7-польная схема версионной доказательности |
| [evidence-version-registry.csv](evidence-version-registry.csv) | Машиночитаемый реестр источников и доказательности (`CL-11`, фильтр против неподтверждённых C1/C2 и нарезок без IL-доказательства) |
| [npc-behavior-fingerprints.csv](npc-behavior-fingerprints.csv) | Разложение 6 541 runtime NPC по 7 осям в 622 уникальных поведенческих fingerprint (`CL-12`) |
| [stage18.1-dependency-graph.json](stage18.1-dependency-graph.json) | Граф взаимозависимостей игровых механик (`MT18`) |

## Этапы Master Toma и Research Closure

### Закрывающее дополнение — Research Closure (`CL-01`–`CL-12`)

- **Отчёты и матрицы:**
  - [closure-subsystems-cl01-cl10.md](closure-subsystems-cl01-cl10.md) | [closure-subsystems-cl01-cl10.csv](closure-subsystems-cl01-cl10.csv) — кубики (исправлен баг перезаписи/таймеров `Player.removeCubic`), Soul Crystal / SA, ветки квестов, рецепты, водная зона, спавны × геодата, пакетный контракт расходников, исключения эпиков, опыт `Servitor`/`Pet` (25/25 PASS; `X05` без субтитров отмечен `SOURCE_BLOCKED`).
  - [closure-npc-coverage-cl11-cl12.md](closure-npc-coverage-cl11-cl12.md) | [closure-npc-coverage-cl11-cl12.csv](closure-npc-coverage-cl11-cl12.csv) — версионная доказательность (`CL-11`, P0 PASS) и расширение покрытия NPC (`CL-12`: `18 → 165` симулированных, `12 → 143` естественно наблюдённых в цикле AI; визуально в клиенте `0` — `LIVE CLIENT REQUIRED`).
- **Харнесы:** `tools/qa/closure/ClosureSubsystemsTest.java`, `tools/qa/closure/ClosureNpcCoverageAndEvidenceTest.java`.

### Этап 18 — Финальное дополнение Master Toma (41 карточка, `MT18-001`–`MT18-041`)

| Блок | Отчёт и матрица | Харнес | Статус / заметки |
| --- | --- | --- | --- |
| 18.1 NPC-группы, зависимости и совместимость | [stage18.1-npc-groups-dependencies-compat.md](stage18.1-npc-groups-dependencies-compat.md) / [CSV](stage18.1-npc-groups-dependencies-compat.csv) | `tools/qa/stage18/Stage18NpcGroupsDependenciesTest.java` | 13/13 PASS (P0 6/6); `NpcGroupFormation` (5×8=40 слотов); 3D/UI в `MT18-012`/`MT18-013` — `LIVE CLIENT REQUIRED` |
| 18.2 Экономика, инфляция и активы | [stage18.2-economy-integrity-hypotheses.md](stage18.2-economy-integrity-hypotheses.md) / [CSV](stage18.2-economy-integrity-hypotheses.csv) | `tools/qa/stage18/Stage18EconomyAndIntegrityTest.java` | 13/13 PASS (P0 4/4); production-OFF `EconomyMonitor`, 19/19 checks |
| 18.3 Лаборатория, наблюдаемость и онлайн | [stage18.3-lab-observability-scaling.md](stage18.3-lab-observability-scaling.md) / [CSV](stage18.3-lab-observability-scaling.csv) | `tools/qa/stage18/Stage18LabObservabilityScalingTest.java` | 15/15 PASS (P0 6/6); раздельный учёт `World.OnlineBreakdown`, RTO бэкапа БД; 3D-клиент в `MT18-034` — `LIVE CLIENT REQUIRED` |

### Этап 17 — Инвентаризация NPC, AI QA, прогрессия и стабильность

| Блок | Отчёт и матрица | Харнес |
| --- | --- | --- |
| 17.1 Инвентаризация NPC и AI QA | [stage17.1-npc-inventory-and-ai-qa.md](stage17.1-npc-inventory-and-ai-qa.md) / [CSV](stage17.1-npc-inventory-and-ai-qa.csv) | `tools/qa/stage17/Stage17NpcInventoryAndAiQaTest.java` |
| 17.2 Прогрессия, ивенты и стадии | [stage17.2-progression-events-stages.md](stage17.2-progression-events-stages.md) / [CSV](stage17.2-progression-events-stages.csv) | `tools/qa/stage17/Stage17ProgressionEventsStagesTest.java` |
| 17.3 Стабильность, целостность и релиз | [stage17.3-stability-integrity-release.md](stage17.3-stability-integrity-release.md) / [CSV](stage17.3-stability-integrity-release.csv) | `tools/qa/stage17/Stage17StabilityAndIntegrityTest.java` |

### Этап 16 — Дроп, спойл, Манор, Семь Печатей и ивенты

| Блок | Отчёт и матрица | Харнес |
| --- | --- | --- |
| 16.1 Дроп и спойл | [stage16.1-drops-and-spoil.md](stage16.1-drops-and-spoil.md) / [CSV](stage16.1-drops-and-spoil.csv) | `tools/qa/stage16/Stage16DropsAndSpoilTest.java` |
| 16.2 Жизненный цикл Манора | [stage16.2-manor-lifecycle.md](stage16.2-manor-lifecycle.md) / [CSV](stage16.2-manor-lifecycle.csv) | `tools/qa/stage16/Stage16ManorLifecycleTest.java` |
| 16.3 Семь Печатей, Фестиваль и ивенты | [stage16.3-sevensigns-festival-events.md](stage16.3-sevensigns-festival-events.md) / [CSV](stage16.3-sevensigns-festival-events.csv) | `tools/qa/stage16/Stage16SevenSignsFestivalEventsTest.java` |

### Этап 15 — Статы, боевые формулы, заточка и целостность предметов

| Блок | Отчёт и матрица | Харнес |
| --- | --- | --- |
| 15.1 Статы и эффекты | [stage15.1-stats-and-effects.md](stage15.1-stats-and-effects.md) / [CSV](stage15.1-stats-and-effects.csv) | `tools/qa/stage15/Stage15StatsAndEffectsTest.java` |
| 15.2 Бой, криты, blow и cancel | [stage15.2-combat-crits-blow-cancel.md](stage15.2-combat-crits-blow-cancel.md) / [CSV](stage15.2-combat-crits-blow-cancel.csv) | `tools/qa/stage15/Stage15CombatCritsCancelTest.java` |
| 15.3 Заточка и целостность предметов | [stage15.3-enchant-and-item-integrity.md](stage15.3-enchant-and-item-integrity.md) / [CSV](stage15.3-enchant-and-item-integrity.csv) | `tools/qa/stage15/Stage15EnchantAndIntegrityTest.java` |

### Этап 14 — AI мобов, жизненный цикл NPC, геодата и pathfinding

| Блок | Отчёт и матрица | Харнес |
| --- | --- | --- |
| 14.1 AI мобов и агро | [stage14.1-mob-ai-and-aggro.md](stage14.1-mob-ai-and-aggro.md) / [CSV](stage14.1-mob-ai-and-aggro.csv) | `tools/qa/stage14/Stage14MobAggroTest.java` |
| 14.2 Жизненный цикл NPC | [stage14-2-npc-lifecycle.md](stage14-2-npc-lifecycle.md) | `tools/qa/stage14/Stage14NpcLifecycleTest.java` |
| 14.3 Геодата и pathfinding | [stage14.3-geodata-and-pathfinding.md](stage14.3-geodata-and-pathfinding.md) / [CSV](stage14.3-geodata-and-pathfinding.csv) | `tools/qa/stage14/Stage14GeodataAndPathfindingTest.java` |

### Этап 12 — Мировые механики, сундуки, аугментация и профессии

- **Отчёты:** [stage12.1-treasure-chests.md](stage12.1-treasure-chests.md), [stage12.1-world-mechanics.md](stage12.1-world-mechanics.md), [stage12.2-town-and-augmentation.md](stage12.2-town-and-augmentation.md), [stage12.3-professions-and-gatekeeper.md](stage12.3-professions-and-gatekeeper.md), [stage12.4-remaining-second-class-quests.md](stage12.4-remaining-second-class-quests.md).
- **Харнесы:** `tools/qa/stage12/` (`augment/`, `chests/`, `hot-springs/`, `loot/`, `offtrade/`, `ops/`, `profession-runtime/`).

## Ранние этапы (2–10), soak-тесты и инфраструктурные проверки

- **Этапы 2–10:** отчёты `stage3-*.md` .. `stage9-*.md` и сводный [stage10-final-etalon.md](stage10-final-etalon.md) (экономика, транзакции, осады, Олимпиада, клан-холлы, Манор, PvP/PK, эпики и квесты x1).
- **Длительный прогон и Linux/Windows приёмка:** [exact-candidate-four-hour-soak-pass.md](exact-candidate-four-hour-soak-pass.md), каталог [dot-linux-qa/README.md](dot-linux-qa/README.md) (включая [HUMAN-BETA-PROTOCOL.md](dot-linux-qa/HUMAN-BETA-PROTOCOL.md), [PLAN-RESULTS.md](dot-linux-qa/PLAN-RESULTS.md), [ROLLBACK.md](dot-linux-qa/ROLLBACK.md)).
- **Retail-fidelity и аудиты aCis 409:** [retail-fidelity-dashboard.md](retail-fidelity-dashboard.md), [spawn-audit-acis409-RU.md](spawn-audit-acis409-RU.md), [formulas-skills-audit-acis409.md](formulas-skills-audit-acis409.md), [residence-audit-acis409-RU.md](residence-audit-acis409-RU.md).
- **Инфраструктурные утилиты (`tools/qa/`):** `verify_windows_install.ps1`, `verify_linux_package.sh`, `check_db_restore.py`, `check_game_logs.py`, `x1_economy_baseline.py`, `test_backup_publication.py`, `test_linux_backup_publication.py`, а также smoke-классы ядра (`CoreLifecycleSmoke.java`, `CoreSchedulerStress.java`, `ShutdownPersistenceSmoke.java`, `PacketTransactionSmoke.java`).
